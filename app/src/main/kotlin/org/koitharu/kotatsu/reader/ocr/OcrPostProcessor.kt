package org.koitharu.kotatsu.reader.ocr

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-JVM OCR pre/post-processing utilities for PP-OCRv4 (DBNet detection + CTC recognition)
 * and manga speech-bubble text cleanup. Kept free of Android framework types for fast JVM tests.
 */
object OcrPostProcessor {

    data class TextBox(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
        val score: Float,
        val centerX: Float = (left + right) * 0.5f,
        val centerY: Float = (top + bottom) * 0.5f,
        val rotWidth: Float = (right - left).toFloat(),
        val rotHeight: Float = (bottom - top).toFloat(),
        val angleDeg: Float = 0f,
    ) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    data class DecodedLine(
        val text: String,
        val confidence: Float,
    )

    data class TextToken(
        val text: String,
        val start: Int,
        val end: Int,
        val isWord: Boolean,
    )

    const val REC_IMAGE_HEIGHT = 48
    const val REC_MIN_WIDTH = 48
    const val REC_MAX_WIDTH = 1024
    const val DET_DEFAULT_MAX_SIDE = 640

    /**
     * Computes detection input dimensions as multiples of 32 while preserving aspect ratio.
     */
    fun computeDetSize(origW: Int, origH: Int, maxSide: Int = DET_DEFAULT_MAX_SIDE): Pair<Int, Int> {
        require(origW > 0 && origH > 0) { "Invalid image dimensions: ${origW}x${origH}" }
        val longest = max(origW, origH)
        val ratio = if (longest > maxSide) maxSide.toFloat() / longest else 1f
        val rawW = (origW * ratio).roundToInt().coerceAtLeast(32)
        val rawH = (origH * ratio).roundToInt().coerceAtLeast(32)
        val detW = (((rawW + 15) / 32) * 32).coerceAtLeast(32)
        val detH = (((rawH + 15) / 32) * 32).coerceAtLeast(32)
        return detW to detH
    }

    /**
     * Computes recognition input width for fixed height [REC_IMAGE_HEIGHT] while preserving aspect ratio.
     */
    fun computeRecWidth(boxW: Int, boxH: Int): Int {
        if (boxW <= 0 || boxH <= 0) return REC_MIN_WIDTH
        val scaled = ceil(REC_IMAGE_HEIGHT.toDouble() * boxW.toDouble() / boxH.toDouble()).toInt()
        return scaled.coerceIn(REC_MIN_WIDTH, REC_MAX_WIDTH)
    }

    /**
     * Extracts text bounding boxes from a DBNet sigmoid probability map using 4-connected BFS
     * components + DBNet unclip expansion, then returns them in natural reading order.
     */
    fun extractTextBoxes(
        probMap: FloatArray,
        mapW: Int,
        mapH: Int,
        origW: Int,
        origH: Int,
        binaryThreshold: Float = 0.3f,
        boxThreshold: Float = 0.5f,
        unclipRatio: Float = 1.6f,
    ): List<TextBox> {
        val total = mapW * mapH
        if (mapW <= 0 || mapH <= 0 || origW <= 0 || origH <= 0 || probMap.size < total) {
            return emptyList()
        }
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val rawBoxes = ArrayList<TextBox>()
        val scaleX = origW.toFloat() / mapW.toFloat()
        val scaleY = origH.toFloat() / mapH.toFloat()

        for (startIdx in 0 until total) {
            if (visited[startIdx] || probMap[startIdx] <= binaryThreshold) continue
            visited[startIdx] = true

            var head = 0
            var tail = 0
            queue[tail++] = startIdx

            var minX = startIdx % mapW
            var maxX = minX
            var minY = startIdx / mapW
            var maxY = minY
            var sumX = 0.0
            var sumY = 0.0
            var sumXX = 0.0
            var sumYY = 0.0
            var sumXY = 0.0
            var probSum = 0.0
            var pixelCount = 0

            while (head < tail) {
                val idx = queue[head++]
                val x = idx % mapW
                val y = idx / mapW
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                val xd = x.toDouble()
                val yd = y.toDouble()
                sumX += xd
                sumY += yd
                sumXX += xd * xd
                sumYY += yd * yd
                sumXY += xd * yd
                probSum += probMap[idx].toDouble()
                pixelCount++

                // 4-connected neighbours
                if (x > 0) {
                    val leftIdx = idx - 1
                    if (!visited[leftIdx] && probMap[leftIdx] > binaryThreshold) {
                        visited[leftIdx] = true
                        queue[tail++] = leftIdx
                    }
                }
                if (x + 1 < mapW) {
                    val rightIdx = idx + 1
                    if (!visited[rightIdx] && probMap[rightIdx] > binaryThreshold) {
                        visited[rightIdx] = true
                        queue[tail++] = rightIdx
                    }
                }
                if (y > 0) {
                    val upIdx = idx - mapW
                    if (!visited[upIdx] && probMap[upIdx] > binaryThreshold) {
                        visited[upIdx] = true
                        queue[tail++] = upIdx
                    }
                }
                if (y + 1 < mapH) {
                    val downIdx = idx + mapW
                    if (!visited[downIdx] && probMap[downIdx] > binaryThreshold) {
                        visited[downIdx] = true
                        queue[tail++] = downIdx
                    }
                }
            }

            val compW = maxX - minX + 1
            val compH = maxY - minY + 1
            if (compW < 3 || compH < 2 || pixelCount < 4) continue

            val meanScore = (probSum / pixelCount.toDouble()).toFloat()
            if (meanScore < boxThreshold) continue

            // Estimate text-line orientation via 2D PCA over the component pixels already stored in queue[0..tail)
            val invN = 1.0 / pixelCount.toDouble()
            val meanX = sumX * invN
            val meanY = sumY * invN
            val covXX = sumXX * invN - meanX * meanX
            val covYY = sumYY * invN - meanY * meanY
            val covXY = sumXY * invN - meanX * meanY
            var angleRad = 0.5 * atan2(2.0 * covXY, covXX - covYY)
            // Keep major axis pointing rightwards so angle stays in [-90, 90] deg
            if (angleRad > PI * 0.5) angleRad -= PI
            if (angleRad < -PI * 0.5) angleRad += PI
            val cosA = cos(angleRad)
            val sinA = sin(angleRad)

            var minU = Double.POSITIVE_INFINITY
            var maxU = Double.NEGATIVE_INFINITY
            var minV = Double.POSITIVE_INFINITY
            var maxV = Double.NEGATIVE_INFINITY
            for (k in 0 until tail) {
                val pIdx = queue[k]
                val dx = (pIdx % mapW).toDouble() - meanX
                val dy = (pIdx / mapW).toDouble() - meanY
                val u = dx * cosA + dy * sinA
                val v = -dx * sinA + dy * cosA
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val rawRotW = (maxU - minU + 1.0).toFloat()
            val rawRotH = (maxV - minV + 1.0).toFloat()
            val aspect = rawRotW / rawRotH.coerceAtLeast(1f)
            val rawAngleDeg = (angleRad * 180.0 / PI).toFloat()

            // Only treat as tilted text when component is clearly elongated and angle is in (4°, 55°]
            val useRotated = aspect >= 1.6f && abs(rawAngleDeg) in 4.0f..55.0f

            // DBNet unclip expansion: distance = area * unclipRatio / perimeter
            val effectiveW = if (useRotated) rawRotW else compW.toFloat()
            val effectiveH = if (useRotated) rawRotH else compH.toFloat()
            val area = effectiveW * effectiveH
            val perimeter = 2f * (effectiveW + effectiveH)
            val expand = (area * unclipRatio / perimeter).coerceAtLeast(1f)
            val expandX = expand * 1.15f
            val expandY = expand * 0.9f

            if (useRotated) {
                val centerU = (minU + maxU) * 0.5
                val centerV = (minV + maxV) * 0.5
                val boxCxMap = (meanX + centerU * cosA - centerV * sinA).toFloat()
                val boxCyMap = (meanY + centerU * sinA + centerV * cosA).toFloat()
                val expWMap = rawRotW + expandX * 2f
                val expHMap = rawRotH + expandY * 2f

                // Map rotated center, angle and dimensions from probMap space to original bitmap space
                val origCx = (boxCxMap * scaleX).coerceIn(0f, origW.toFloat())
                val origCy = (boxCyMap * scaleY).coerceIn(0f, origH.toFloat())
                val ux = cosA * scaleX
                val uy = sinA * scaleY
                val vx = -sinA * scaleX
                val vy = cosA * scaleY
                val uScale = sqrt(ux * ux + uy * uy).toFloat()
                val vScale = sqrt(vx * vx + vy * vy).toFloat()
                val origRotW = (expWMap * uScale).coerceAtLeast(4f)
                val origRotH = (expHMap * vScale).coerceAtLeast(4f)
                val origAngleRad = atan2(uy, ux)
                val origAngleDeg = (origAngleRad * 180.0 / PI).toFloat()

                // Compute tight axis-aligned envelope for sorting and fallback bounds
                val absCos = abs(cos(origAngleRad)).toFloat()
                val absSin = abs(sin(origAngleRad)).toFloat()
                val halfEnvW = (origRotW * absCos + origRotH * absSin) * 0.5f
                val halfEnvH = (origRotW * absSin + origRotH * absCos) * 0.5f
                val x0 = (origCx - halfEnvW).roundToInt().coerceIn(0, origW - 1)
                val y0 = (origCy - halfEnvH).roundToInt().coerceIn(0, origH - 1)
                val x1 = (origCx + halfEnvW).roundToInt().coerceIn(x0 + 1, origW)
                val y1 = (origCy + halfEnvH).roundToInt().coerceIn(y0 + 1, origH)
                if (x1 - x0 < 4 || y1 - y0 < 4) continue

                rawBoxes.add(
                    TextBox(
                        left = x0,
                        top = y0,
                        right = x1,
                        bottom = y1,
                        score = meanScore,
                        centerX = origCx,
                        centerY = origCy,
                        rotWidth = origRotW,
                        rotHeight = origRotH,
                        angleDeg = origAngleDeg,
                    ),
                )
            } else {
                val x0 = ((minX - expandX) * scaleX).roundToInt().coerceIn(0, origW - 1)
                val y0 = ((minY - expandY) * scaleY).roundToInt().coerceIn(0, origH - 1)
                val x1 = ((maxX + 1 + expandX) * scaleX).roundToInt().coerceIn(x0 + 1, origW)
                val y1 = ((maxY + 1 + expandY) * scaleY).roundToInt().coerceIn(y0 + 1, origH)
                if (x1 - x0 < 4 || y1 - y0 < 4) continue

                rawBoxes.add(TextBox(x0, y0, x1, y1, meanScore))
            }
        }

        return sortReadingOrder(deduplicateBoxes(rawBoxes))
    }

    /**
     * Sorts text boxes into top-to-bottom lines, and left-to-right within each line.
     */
    fun sortReadingOrder(boxes: List<TextBox>): List<TextBox> {
        if (boxes.size <= 1) return boxes
        val sortedByTop = boxes.sortedWith(compareBy<TextBox> { it.top }.thenBy { it.left })
        val lines = ArrayList<MutableList<TextBox>>()

        for (box in sortedByTop) {
            var placed = false
            for (line in lines) {
                val lineTop = line.minOf { it.top }
                val lineBottom = line.maxOf { it.bottom }
                val overlap = min(lineBottom, box.bottom) - max(lineTop, box.top)
                val minHeight = min(lineBottom - lineTop, box.height).coerceAtLeast(1)
                if (overlap >= minHeight * 0.45f) {
                    line.add(box)
                    placed = true
                    break
                }
            }
            if (!placed) {
                lines.add(mutableListOf(box))
            }
        }

        lines.sortBy { line -> line.minOf { it.top } }
        val result = ArrayList<TextBox>(boxes.size)
        for (line in lines) {
            line.sortBy { it.left }
            result.addAll(line)
        }
        return result
    }

    /**
     * Builds the PaddleOCR CTC alphabet: index 0 is CTC blank, followed by dictionary lines,
     * followed by trailing space (`use_space_char = true`).
     */
    fun buildAlphabet(dictLines: List<String>): List<String> {
        val list = ArrayList<String>(dictLines.size + 2)
        list.add("") // index 0 = CTC blank
        for (line in dictLines) {
            list.add(line)
        }
        list.add(" ") // trailing space token for use_space_char=True
        return list
    }

    /**
     * Greedy CTC decoder over a flattened `[timeSteps, numClasses]` probability matrix.
     */
    fun decodeCtc(
        probs: FloatArray,
        timeSteps: Int,
        numClasses: Int,
        alphabet: List<String>,
    ): DecodedLine {
        if (timeSteps <= 0 || numClasses <= 0 || probs.size < timeSteps * numClasses) {
            return DecodedLine("", 0f)
        }
        val sb = StringBuilder()
        var prevIdx = 0
        var confSum = 0.0
        var confCount = 0

        for (t in 0 until timeSteps) {
            val offset = t * numClasses
            var bestIdx = 0
            var bestVal = probs[offset]
            for (c in 1 until numClasses) {
                val v = probs[offset + c]
                if (v > bestVal) {
                    bestVal = v
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx) {
                val ch = alphabet.getOrNull(bestIdx)
                if (!ch.isNullOrEmpty()) {
                    sb.append(ch)
                    confSum += bestVal.toDouble()
                    confCount++
                }
            }
            prevIdx = bestIdx
        }

        val text = sb.toString().trim()
        val avgConf = if (confCount > 0) (confSum / confCount.toDouble()).toFloat() else 0f
        return DecodedLine(text, avgConf)
    }

    /**
     * Joins multiple OCR lines from a manga speech bubble into a clean single string,
     * re-joining hyphenated line breaks (e.g. `IMPOS-` + `SIBLE` -> `IMPOSSIBLE`) without
     * breaking double-dash manga interruptions (`--`).
     */
    fun joinBubbleLines(lines: List<String>): String {
        val cleaned = lines.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return ""
        val sb = StringBuilder()
        for (i in cleaned.indices) {
            val part = cleaned[i]
            if (sb.isEmpty()) {
                sb.append(part)
                continue
            }
            val endsWithSoftHyphen = sb.length >= 2 &&
                sb[sb.length - 1] == '-' &&
                sb[sb.length - 2].isLetter() &&
                part.firstOrNull()?.isLetter() == true
            if (endsWithSoftHyphen) {
                sb.deleteCharAt(sb.length - 1)
                sb.append(part)
            } else {
                sb.append(' ').append(part)
            }
        }
        return sb.toString()
            .replace(MULTI_SPACE_REGEX, " ")
            .replace(SPACE_BEFORE_PUNCT_REGEX, "$1")
            .trim()
    }

    /**
     * Converts ALL-CAPS manga lettering (e.g. `WHAT ARE YOU DOING?!`) into readable sentence case
     * so machine translators and dictionary lookups handle it naturally, while preserving mixed-case text.
     */
    fun normalizeMangaCase(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        var letters = 0
        var uppercase = 0
        for (ch in trimmed) {
            if (ch.isLetter()) {
                letters++
                if (ch.isUpperCase()) uppercase++
            }
        }
        if (letters < 4 || uppercase.toFloat() / letters.toFloat() < 0.70f) {
            return trimmed
        }
        val lower = trimmed.lowercase(Locale.ENGLISH)
        val chars = lower.toCharArray()
        var capitalizeNext = true
        for (i in chars.indices) {
            val ch = chars[i]
            if (capitalizeNext && ch.isLetter()) {
                chars[i] = ch.uppercaseChar()
                capitalizeNext = false
            } else if (ch == '.' || ch == '!' || ch == '?' || ch == '\n') {
                capitalizeNext = true
            }
        }
        val sentence = String(chars)
        return STANDALONE_I_REGEX.replace(sentence) { match ->
            "I" + match.groupValues[1]
        }
    }

    /**
     * Splits a sentence into tokens so individual English words (including contractions like `don't`
     * and hyphenated compounds like `well-known`) can be tapped for instant dictionary lookup.
     */
    fun tokenizeWords(text: String): List<TextToken> {
        if (text.isEmpty()) return emptyList()
        val tokens = ArrayList<TextToken>()
        var cursor = 0
        for (match in WORD_TOKEN_REGEX.findAll(text)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (start > cursor) {
                tokens.add(TextToken(text.substring(cursor, start), cursor, start, isWord = false))
            }
            tokens.add(TextToken(match.value, start, end, isWord = true))
            cursor = end
        }
        if (cursor < text.length) {
            tokens.add(TextToken(text.substring(cursor), cursor, text.length, isWord = false))
        }
        return tokens
    }

    private fun deduplicateBoxes(boxes: List<TextBox>): List<TextBox> {
        if (boxes.size <= 1) return boxes
        val sorted = boxes.sortedByDescending { it.width * it.height }
        val kept = ArrayList<TextBox>(sorted.size)
        for (candidate in sorted) {
            val isDuplicate = kept.any { existing -> iou(existing, candidate) > 0.75f }
            if (!isDuplicate) {
                kept.add(candidate)
            }
        }
        return kept
    }

    private fun iou(a: TextBox, b: TextBox): Float {
        val ix0 = max(a.left, b.left)
        val iy0 = max(a.top, b.top)
        val ix1 = min(a.right, b.right)
        val iy1 = min(a.bottom, b.bottom)
        if (ix1 <= ix0 || iy1 <= iy0) return 0f
        val inter = (ix1 - ix0).toFloat() * (iy1 - iy0).toFloat()
        val areaA = a.width.toFloat() * a.height.toFloat()
        val areaB = b.width.toFloat() * b.height.toFloat()
        val union = areaA + areaB - inter
        return if (union > 0f) inter / union else 0f
    }

    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.!?;:])")
    private val STANDALONE_I_REGEX = Regex("\\bi('(?:m|ve|ll|d))?\\b")
    private val WORD_TOKEN_REGEX = Regex("[\\p{L}]+(?:['’\\-][\\p{L}]+)*")
}
