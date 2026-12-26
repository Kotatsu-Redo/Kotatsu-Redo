package org.koitharu.kotatsu.reader.ocr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-JVM speech-bubble grouping for full-page manga OCR.
 *
 * PP-OCRv4 detection returns individual text lines (axis-aligned or rotated for tilted signs/panels).
 * This grouper clusters adjacent lines that belong to the same speech bubble or tilted sign via
 * Union-Find, joins them with [OcrPostProcessor.joinBubbleLines], and computes the union box
 * (preserving orientation for tilted text).
 */
object OcrBubbleGrouper {

    data class RecognizedLineBox(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val text: String,
        val confidence: Float,
        val centerX: Float = (left + right) * 0.5f,
        val centerY: Float = (top + bottom) * 0.5f,
        val rotWidth: Float = (right - left).toFloat(),
        val rotHeight: Float = (bottom - top).toFloat(),
        val angleDeg: Float = 0f,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(1)
        val height: Int get() = (bottom - top).coerceAtLeast(1)
        val effectiveHeight: Float get() = if (abs(angleDeg) > 4f) rotHeight.coerceAtLeast(1f) else height.toFloat()
        val effectiveWidth: Float get() = if (abs(angleDeg) > 4f) rotWidth.coerceAtLeast(1f) else width.toFloat()
    }

    data class SpeechBubble(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val text: String,
        val rawText: String,
        val lineCount: Int,
        val confidence: Float,
        val centerX: Float = (left + right) * 0.5f,
        val centerY: Float = (top + bottom) * 0.5f,
        val rotWidth: Float = (right - left).toFloat(),
        val rotHeight: Float = (bottom - top).toFloat(),
        val angleDeg: Float = 0f,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(1)
        val height: Int get() = (bottom - top).coerceAtLeast(1)
    }

    private const val MIN_BUBBLE_CONFIDENCE = 0.35f
    private const val MAX_VERTICAL_GAP_RATIO = 1.25f
    private const val MAX_TILTED_PERP_GAP_RATIO = 1.1f
    private const val MAX_HEIGHT_RATIO = 2.2f
    private const val MAX_ANGLE_DIFF_DEG = 14f
    private const val MIN_HORIZONTAL_OVERLAP_OR_MARGIN_RATIO = 0.75f

    /**
     * Groups recognized text lines into coherent speech bubbles sorted in reading order.
     */
    fun groupIntoBubbles(lines: List<RecognizedLineBox>): List<SpeechBubble> {
        val valid = lines.filter { line ->
            val trimmed = line.text.trim()
            trimmed.isNotEmpty() &&
                line.confidence >= MIN_BUBBLE_CONFIDENCE &&
                !isLikelyNoise(trimmed)
        }
        if (valid.isEmpty()) return emptyList()

        val n = valid.size
        val parent = IntArray(n) { it }

        fun find(x: Int): Int {
            var r = x
            while (parent[r] != r) {
                parent[r] = parent[parent[r]]
                r = parent[r]
            }
            return r
        }

        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (belongsToSameBubble(valid[i], valid[j])) {
                    union(i, j)
                }
            }
        }

        val clusters = LinkedHashMap<Int, MutableList<RecognizedLineBox>>()
        for (i in 0 until n) {
            clusters.getOrPut(find(i)) { ArrayList() }.add(valid[i])
        }

        val bubbles = ArrayList<SpeechBubble>(clusters.size)
        for (cluster in clusters.values) {
            val avgAngle = weightedAngle(cluster)
            val ordered = sortClusterLines(cluster, avgAngle)
            val rawText = OcrPostProcessor.joinBubbleLines(ordered.map { it.text })
            if (rawText.isBlank() || isLikelyNoise(rawText)) continue
            val normalized = OcrPostProcessor.normalizeMangaCase(rawText)
            val left = ordered.minOf { it.left }
            val top = ordered.minOf { it.top }
            val right = ordered.maxOf { it.right }
            val bottom = ordered.maxOf { it.bottom }
            val avgConf = ordered.map { it.confidence }.average().toFloat()

            if (abs(avgAngle) > 4f) {
                val (cx, cy, rw, rh) = computeRotatedUnion(ordered, avgAngle)
                bubbles.add(
                    SpeechBubble(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        text = normalized,
                        rawText = rawText,
                        lineCount = ordered.size,
                        confidence = avgConf,
                        centerX = cx,
                        centerY = cy,
                        rotWidth = rw,
                        rotHeight = rh,
                        angleDeg = avgAngle,
                    ),
                )
            } else {
                bubbles.add(
                    SpeechBubble(
                        left = left,
                        top = top,
                        right = right,
                        bottom = bottom,
                        text = normalized,
                        rawText = rawText,
                        lineCount = ordered.size,
                        confidence = avgConf,
                    ),
                )
            }
        }

        return bubbles.sortedWith(compareBy<SpeechBubble> { it.top / 40 }.thenBy { it.left })
    }

    internal fun belongsToSameBubble(a: RecognizedLineBox, b: RecognizedLineBox): Boolean {
        if (abs(a.angleDeg - b.angleDeg) > MAX_ANGLE_DIFF_DEG) return false

        val h1 = a.effectiveHeight
        val h2 = b.effectiveHeight
        val maxH = max(h1, h2)
        val minH = min(h1, h2).coerceAtLeast(1f)

        // Avoid merging giant SFX lettering with normal dialogue
        if (maxH / minH > MAX_HEIGHT_RATIO) return false

        val avgAngle = (a.angleDeg + b.angleDeg) * 0.5f
        if (abs(avgAngle) > 5f) {
            // Evaluate proximity in the tilted coordinate frame so parallel angled sign lines cluster cleanly
            val rad = avgAngle * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val dx = b.centerX - a.centerX
            val dy = b.centerY - a.centerY
            val along = abs(dx * cosA + dy * sinA)
            val perp = abs(-dx * sinA + dy * cosA)
            val perpGap = perp - (h1 + h2) * 0.5f
            val alongGap = along - (a.effectiveWidth + b.effectiveWidth) * 0.5f

            // Stacked lines in the same tilted paragraph/sign
            if (perpGap <= maxH * MAX_TILTED_PERP_GAP_RATIO && alongGap <= maxH * 0.8f) {
                return true
            }
            // Same tilted line split into two fragments
            if (perp <= minH * 0.6f && alongGap <= maxH * 1.4f) {
                return true
            }
            return false
        }

        val vGap = max(0, max(a.top, b.top) - min(a.bottom, b.bottom)).toFloat()
        val hGap = max(0, max(a.left, b.left) - min(a.right, b.right)).toFloat()
        val hOverlap = (min(a.right, b.right) - max(a.left, b.left)).toFloat()
        val vOverlap = (min(a.bottom, b.bottom) - max(a.top, b.top)).toFloat()

        // Case 1: Stacked lines inside the same speech bubble
        if (vGap <= maxH * MAX_VERTICAL_GAP_RATIO) {
            val minW = min(a.width, b.width).toFloat().coerceAtLeast(1f)
            val margin = maxH * MIN_HORIZONTAL_OVERLAP_OR_MARGIN_RATIO
            val centered = abs(a.centerX - b.centerX) <= max(a.width, b.width) * 0.65f
            if (hOverlap >= minW * 0.15f || (hGap <= margin && centered)) {
                return true
            }
        }

        // Case 2: Split fragments on the exact same text line
        if (vOverlap >= minH * 0.5f && hGap <= maxH * 1.4f) {
            return true
        }

        return false
    }

    private fun weightedAngle(cluster: List<RecognizedLineBox>): Float {
        var sumW = 0f
        var sumAngle = 0f
        for (line in cluster) {
            val w = line.effectiveWidth
            sumW += w
            sumAngle += line.angleDeg * w
        }
        return if (sumW > 0f) sumAngle / sumW else 0f
    }

    private fun sortClusterLines(cluster: List<RecognizedLineBox>, angleDeg: Float): List<RecognizedLineBox> {
        if (cluster.size <= 1) return cluster
        if (abs(angleDeg) > 5f) {
            val rad = angleDeg * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val avgH = cluster.map { it.effectiveHeight }.average().toFloat().coerceAtLeast(8f)
            return cluster.sortedWith(
                compareBy<RecognizedLineBox> {
                    val v = -it.centerX * sinA + it.centerY * cosA
                    (v / (avgH * 0.7f)).toInt()
                }.thenBy {
                    it.centerX * cosA + it.centerY * sinA
                },
            )
        }
        val boxes = cluster.mapIndexed { idx, line ->
            OcrPostProcessor.TextBox(line.left, line.top, line.right, line.bottom, idx.toFloat())
        }
        val sortedBoxes = OcrPostProcessor.sortReadingOrder(boxes)
        return sortedBoxes.map { cluster[it.score.toInt()] }
    }

    private fun computeRotatedUnion(
        cluster: List<RecognizedLineBox>,
        angleDeg: Float,
    ): FloatArray {
        val rad = angleDeg * PI / 180.0
        val cosA = cos(rad).toFloat()
        val sinA = sin(rad).toFloat()
        var minU = Float.POSITIVE_INFINITY
        var maxU = Float.NEGATIVE_INFINITY
        var minV = Float.POSITIVE_INFINITY
        var maxV = Float.NEGATIVE_INFINITY

        for (line in cluster) {
            val uCenter = line.centerX * cosA + line.centerY * sinA
            val vCenter = -line.centerX * sinA + line.centerY * cosA
            val hw = line.effectiveWidth * 0.5f
            val hh = line.effectiveHeight * 0.5f
            if (uCenter - hw < minU) minU = uCenter - hw
            if (uCenter + hw > maxU) maxU = uCenter + hw
            if (vCenter - hh < minV) minV = vCenter - hh
            if (vCenter + hh > maxV) maxV = vCenter + hh
        }
        val midU = (minU + maxU) * 0.5f
        val midV = (minV + maxV) * 0.5f
        val cx = midU * cosA - midV * sinA
        val cy = midU * sinA + midV * cosA
        return floatArrayOf(cx, cy, (maxU - minU).coerceAtLeast(4f), (maxV - minV).coerceAtLeast(4f))
    }

    private fun isLikelyNoise(text: String): Boolean {
        var letters = 0
        for (ch in text) {
            if (ch.isLetter()) letters++
        }
        // Skip purely numeric counters (e.g. "0/100"), stray punctuation, or lone art artifacts
        return letters == 0 || (text.length == 1 && !text[0].equals('I', ignoreCase = true))
    }
}
