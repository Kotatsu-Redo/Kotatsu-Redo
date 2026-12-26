package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.graphics.withClip
import androidx.core.graphics.withRotation
import androidx.core.graphics.withTranslation
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.reader.ocr.PageTranslationCache
import org.koitharu.kotatsu.reader.ui.erase.ErasePageTarget
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Non-blocking fullscreen overlay that renders translated speech bubbles directly over manga pages
 * using [ErasePageTarget.sourceToScreen] coordinates, clipped to each page's live visible bounds
 * so bubbles scroll and zoom locked to their page and never float over recycled or adjacent pages.
 *
 * Includes a compact top-right floating pill to toggle Original / Translated in one tap, re-translate
 * the current viewport, jump to single-bubble dictionary lookup, or close.
 */
class PageTranslationOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onRetranslateViewport()
        fun onViewportScrolledIdle()
        fun onBubbleTapped(bubble: PageTranslationCache.TranslatedBubble)
        fun onSingleBubbleLookup()
        fun onOverlayClosed()
    }

    data class PageEntry(
        val target: ErasePageTarget,
        val bubbles: List<PageTranslationCache.TranslatedBubble>,
    )

    private data class LayoutCacheKey(
        val text: String,
        val widthPx: Int,
        val heightPx: Int,
        val color: Int,
    )

    var listener: Listener? = null
    var onActiveChanged: ((Boolean) -> Unit)? = null

    var isOverlayActive: Boolean = false
        private set(value) {
            if (field != value) {
                field = value
                onActiveChanged?.invoke(value)
            }
        }

    var isShowingOriginal: Boolean = false
        private set

    private val density = resources.displayMetrics.density
    private val surfaceBg = context.getThemeColor(
        com.google.android.material.R.attr.colorSurfaceContainerHigh,
        Color.DKGRAY,
    )

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    private val drawRect = RectF()
    private val visibleBounds = Rect()
    private val clipRect = RectF()
    private val screenOffset = IntArray(2)
    private val layoutCache = HashMap<LayoutCacheKey, StaticLayout>()

    private var entries: List<PageEntry> = emptyList()
    private var lastAnchorHash = 0L

    private val controlPill: LinearLayout
    private val progressIndicator: CircularProgressIndicator
    private val buttonToggleOriginal: MaterialButton
    private val buttonRetranslate: MaterialButton
    private val buttonSingleBubble: MaterialButton
    private val buttonClose: MaterialButton

    private val scrollIdleRunnable = Runnable {
        if (isOverlayActive && !isShowingOriginal) {
            listener?.onViewportScrolledIdle()
        }
    }

    private val scrollChangedListener = ViewTreeObserver.OnScrollChangedListener {
        if (!isOverlayActive) return@OnScrollChangedListener
        if (!isShowingOriginal) {
            invalidate()
            removeCallbacks(scrollIdleRunnable)
            postDelayed(scrollIdleRunnable, SCROLL_IDLE_DEBOUNCE_MS)
        }
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (isOverlayActive && !isShowingOriginal && entries.isNotEmpty()) {
            val hash = computeEntriesPositionHash()
            if (hash != lastAnchorHash) {
                lastAnchorHash = hash
                invalidate()
                removeCallbacks(scrollIdleRunnable)
                postDelayed(scrollIdleRunnable, SCROLL_IDLE_DEBOUNCE_MS)
            }
        }
        true
    }

    init {
        setWillNotDraw(false)
        // Do NOT intercept touches on the background so scrolling, zooming and page turns work freely
        isClickable = false
        isFocusable = false

        val padH = (6 * density).roundToInt()
        val padV = (4 * density).roundToInt()
        controlPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setBackgroundResource(R.drawable.bg_card)
            background?.setTint(surfaceBg)
            elevation = 6f * density
            setPadding(padH, padV, padH, padV)
        }

        progressIndicator = CircularProgressIndicator(context).apply {
            isIndeterminate = true
            indicatorSize = (18 * density).roundToInt()
            trackThickness = (2.5f * density).roundToInt()
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = (6 * density).roundToInt()
                marginEnd = (6 * density).roundToInt()
            }
        }

        buttonToggleOriginal = createPillIconButton(
            iconRes = R.drawable.ic_eye,
            descRes = R.string.ocr_toggle_original,
        ) {
            toggleOriginal()
        }

        buttonRetranslate = createPillIconButton(
            iconRes = R.drawable.ic_text_translate,
            descRes = R.string.ocr_translate_page,
        ) {
            listener?.onRetranslateViewport()
        }

        buttonSingleBubble = createPillIconButton(
            iconRes = R.drawable.ic_text_define,
            descRes = R.string.ocr_translate,
        ) {
            listener?.onSingleBubbleLookup()
        }

        buttonClose = createPillIconButton(
            iconRes = R.drawable.ic_text_close,
            descRes = android.R.string.cancel,
        ) {
            closeOverlay()
        }

        controlPill.addView(progressIndicator)
        controlPill.addView(buttonToggleOriginal)
        controlPill.addView(buttonRetranslate)
        controlPill.addView(buttonSingleBubble)
        controlPill.addView(buttonClose)

        addView(
            controlPill,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.END
                topMargin = (14 * density).roundToInt()
                marginEnd = (12 * density).roundToInt()
            },
        )

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            controlPill.updateLayoutParams<LayoutParams> {
                topMargin = topInset + (34 * density).roundToInt()
            }
            insets
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollChangedListener)
        viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw || h != oldh) {
            layoutCache.clear()
            if (isOverlayActive) {
                invalidate()
            }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(scrollIdleRunnable)
        viewTreeObserver.removeOnScrollChangedListener(scrollChangedListener)
        viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        super.onDetachedFromWindow()
    }

    fun showLoading() {
        isOverlayActive = true
        isVisible = true
        progressIndicator.isVisible = true
        buttonToggleOriginal.isEnabled = entries.isNotEmpty()
        buttonRetranslate.isEnabled = false
        invalidate()
    }

    fun showTranslations(pageEntries: List<PageEntry>) {
        layoutCache.clear()
        entries = pageEntries
        lastAnchorHash = computeEntriesPositionHash()
        isShowingOriginal = false
        isOverlayActive = true
        isVisible = true
        progressIndicator.isVisible = false
        buttonToggleOriginal.isEnabled = entries.isNotEmpty()
        buttonRetranslate.isEnabled = true
        updateOriginalButtonIcon()
        invalidate()
    }

    private fun computeEntriesPositionHash(): Long {
        var h = 17L
        for (entry in entries) {
            val target = entry.target
            if (!target.getVisibleScreenBounds(visibleBounds)) {
                h = h * 31L + 1L
                continue
            }
            h = h * 31L + visibleBounds.left
            h = h * 31L + visibleBounds.top
            h = h * 31L + visibleBounds.right
            h = h * 31L + visibleBounds.bottom
            val b = entry.bubbles.firstOrNull()
            if (b != null) {
                val p = target.sourceToScreen(b.sourceLeft, b.sourceTop)
                if (p != null) {
                    h = h * 31L + p.x.roundToInt()
                    h = h * 31L + p.y.roundToInt()
                }
            }
        }
        return h
    }

    fun stopLoadingKeepExisting(dismissIfEmpty: Boolean = true) {
        progressIndicator.isVisible = false
        buttonToggleOriginal.isEnabled = entries.isNotEmpty()
        buttonRetranslate.isEnabled = true
        if (entries.isEmpty() && dismissIfEmpty) {
            dismiss()
        } else {
            invalidate()
        }
    }

    fun toggleOriginal() {
        if (!isOverlayActive) return
        isShowingOriginal = !isShowingOriginal
        updateOriginalButtonIcon()
        invalidate()
    }

    fun closeOverlay() {
        if (!isOverlayActive) return
        dismiss()
        listener?.onOverlayClosed()
    }

    fun dismiss() {
        removeCallbacks(scrollIdleRunnable)
        entries = emptyList()
        layoutCache.clear()
        isShowingOriginal = false
        isOverlayActive = false
        progressIndicator.isVisible = false
        isVisible = false
    }

    fun isPointInControlPill(rawX: Float, rawY: Float): Boolean {
        if (!isOverlayActive || !controlPill.isVisible) return false
        controlPill.getLocationOnScreen(screenOffset)
        val l = screenOffset[0].toFloat()
        val t = screenOffset[1].toFloat()
        return rawX >= l && rawX <= l + controlPill.width &&
            rawY >= t && rawY <= t + controlPill.height
    }

    /**
     * Hit-tests a raw screen coordinate against the currently visible translated speech bubbles.
     * Returns the tapped bubble so the reader can open word-by-word dictionary & phrase lookup.
     */
    fun findBubbleAt(rawX: Float, rawY: Float): PageTranslationCache.TranslatedBubble? {
        if (!isOverlayActive || isShowingOriginal || entries.isEmpty()) return null
        getLocationOnScreen(screenOffset)
        val localX = rawX - screenOffset[0]
        val localY = rawY - screenOffset[1]
        val offX = screenOffset[0].toFloat()
        val offY = screenOffset[1].toFloat()
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val pad = BUBBLE_PAD_DP * density
        val minW = MIN_BUBBLE_WIDTH_DP * density
        val minH = MIN_BUBBLE_HEIGHT_DP * density

        for (entry in entries) {
            val target = entry.target
            if (!target.getVisibleScreenBounds(visibleBounds)) continue
            val clipL = (visibleBounds.left - offX).coerceIn(0f, viewW)
            val clipT = (visibleBounds.top - offY).coerceIn(0f, viewH)
            val clipR = (visibleBounds.right - offX).coerceIn(0f, viewW)
            val clipB = (visibleBounds.bottom - offY).coerceIn(0f, viewH)
            if (localX < clipL || localX > clipR || localY < clipT || localY > clipB) continue

            for (bubble in entry.bubbles) {
                val geom = computeScreenGeometry(target, bubble, offX, offY, viewW, pad, minW, minH) ?: continue
                if (abs(geom.angleDeg) > 4f) {
                    val rad = -geom.angleDeg * PI / 180.0
                    val dx = localX - geom.cx
                    val dy = localY - geom.cy
                    val rx = (dx * cos(rad) - dy * sin(rad)).toFloat()
                    val ry = (dx * sin(rad) + dy * cos(rad)).toFloat()
                    if (abs(rx) <= geom.w * 0.5f && abs(ry) <= geom.h * 0.5f) {
                        return bubble
                    }
                } else {
                    val left = geom.cx - geom.w * 0.5f
                    val top = geom.cy - geom.h * 0.5f
                    if (localX in left..(left + geom.w) && localY in top..(top + geom.h)) {
                        return bubble
                    }
                }
            }
        }
        return null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isOverlayActive || isShowingOriginal || entries.isEmpty()) return

        getLocationOnScreen(screenOffset)
        val offX = screenOffset[0].toFloat()
        val offY = screenOffset[1].toFloat()
        val viewW = width.toFloat()
        val viewH = height.toFloat()
        val pad = BUBBLE_PAD_DP * density
        val minW = MIN_BUBBLE_WIDTH_DP * density
        val minH = MIN_BUBBLE_HEIGHT_DP * density
        val cornerRadius = CORNER_RADIUS_DP * density

        for (entry in entries) {
            val target = entry.target
            // Guard against recycled or scrolled-off ViewHolders so old bubbles never float over new pages
            if (!target.getVisibleScreenBounds(visibleBounds)) continue

            clipRect.set(
                (visibleBounds.left - offX).coerceIn(0f, viewW),
                (visibleBounds.top - offY).coerceIn(0f, viewH),
                (visibleBounds.right - offX).coerceIn(0f, viewW),
                (visibleBounds.bottom - offY).coerceIn(0f, viewH),
            )
            if (clipRect.width() < 4f || clipRect.height() < 4f) continue

            canvas.withClip(clipRect) {
                for (bubble in entry.bubbles) {
                    val geom = computeScreenGeometry(target, bubble, offX, offY, viewW, pad, minW, minH) ?: continue
                    val halfSpan = hypot(geom.w, geom.h) * 0.5f
                    if (geom.cx + halfSpan < clipRect.left || geom.cx - halfSpan > clipRect.right ||
                        geom.cy + halfSpan < clipRect.top || geom.cy - halfSpan > clipRect.bottom
                    ) {
                        continue
                    }

                    val innerPad = INNER_TEXT_PAD_DP * density
                    val availW = (geom.w - innerPad * 2f).roundToInt().coerceAtLeast(16)
                    val availH = (geom.h - innerPad * 2f).roundToInt().coerceAtLeast(16)
                    val layout = obtainFittedLayout(
                        text = bubble.translatedText,
                        availW = availW,
                        availH = availH,
                        color = bubble.textColor,
                    )

                    val drawBlock: Canvas.() -> Unit = {
                        val actualH = max(
                            geom.h,
                            (layout.height + innerPad * 2f).coerceAtMost(geom.h * 1.65f),
                        )
                        drawRect.set(
                            geom.cx - geom.w * 0.5f,
                            geom.cy - actualH * 0.5f,
                            geom.cx + geom.w * 0.5f,
                            geom.cy + actualH * 0.5f,
                        )
                        bgPaint.color = bubble.backgroundColor
                        drawRoundRect(drawRect, cornerRadius, cornerRadius, bgPaint)
                        if (bubble.borderColor != Color.TRANSPARENT) {
                            borderPaint.color = bubble.borderColor
                            drawRoundRect(drawRect, cornerRadius, cornerRadius, borderPaint)
                        }
                        withClip(drawRect) {
                            val textY = drawRect.top + (drawRect.height() - layout.height) * 0.5f
                            withTranslation(
                                drawRect.left + innerPad,
                                textY.coerceAtLeast(drawRect.top + innerPad * 0.5f),
                            ) {
                                layout.draw(this)
                            }
                        }
                    }

                    if (abs(geom.angleDeg) > 4f) {
                        withRotation(geom.angleDeg, geom.cx, geom.cy) {
                            drawBlock()
                        }
                    } else {
                        drawBlock()
                    }
                }
            }
        }
    }

    private data class ScreenBubbleGeom(
        val cx: Float,
        val cy: Float,
        val w: Float,
        val h: Float,
        val angleDeg: Float,
    )

    private fun computeScreenGeometry(
        target: ErasePageTarget,
        bubble: PageTranslationCache.TranslatedBubble,
        offX: Float,
        offY: Float,
        viewW: Float,
        pad: Float,
        minW: Float,
        minH: Float,
    ): ScreenBubbleGeom? {
        if (abs(bubble.angleDeg) > 4f && bubble.sourceRotWidth > 4f && bubble.sourceRotHeight > 4f) {
            val rad = bubble.angleDeg * PI / 180.0
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            val center = target.sourceToScreen(bubble.sourceCenterX, bubble.sourceCenterY) ?: return null
            val rightEdge = target.sourceToScreen(
                bubble.sourceCenterX + cosA * bubble.sourceRotWidth * 0.5f,
                bubble.sourceCenterY + sinA * bubble.sourceRotWidth * 0.5f,
            ) ?: return null
            val bottomEdge = target.sourceToScreen(
                bubble.sourceCenterX - sinA * bubble.sourceRotHeight * 0.5f,
                bubble.sourceCenterY + cosA * bubble.sourceRotHeight * 0.5f,
            ) ?: return null

            val cx = center.x - offX
            val cy = center.y - offY
            val w = (hypot(rightEdge.x - center.x, rightEdge.y - center.y) * 2f + pad * 2f).coerceAtLeast(minW)
            val h = (hypot(bottomEdge.x - center.x, bottomEdge.y - center.y) * 2f + pad * 2f).coerceAtLeast(minH)
            val screenAngle = (kotlin.math.atan2(rightEdge.y - center.y, rightEdge.x - center.x) * 180.0 / PI).toFloat()
            return ScreenBubbleGeom(cx, cy, w, h, screenAngle)
        }

        val p0 = target.sourceToScreen(bubble.sourceLeft, bubble.sourceTop) ?: return null
        val p1 = target.sourceToScreen(bubble.sourceRight, bubble.sourceBottom) ?: return null
        var left = min(p0.x, p1.x) - offX - pad
        var top = min(p0.y, p1.y) - offY - pad
        var right = max(p0.x, p1.x) - offX + pad
        var bottom = max(p0.y, p1.y) - offY + pad

        val w0 = right - left
        if (w0 < minW) {
            val grow = (minW - w0) * 0.5f
            left -= grow
            right += grow
        }
        val h0 = bottom - top
        if (h0 < minH) {
            val grow = (minH - h0) * 0.5f
            top -= grow
            bottom += grow
        }
        left = left.coerceIn(2f * density, (viewW - minW).coerceAtLeast(2f * density))
        right = right.coerceIn(left + 12f * density, viewW - 2f * density)
        return ScreenBubbleGeom(
            cx = (left + right) * 0.5f,
            cy = (top + bottom) * 0.5f,
            w = right - left,
            h = bottom - top,
            angleDeg = 0f,
        )
    }

    private fun obtainFittedLayout(
        text: String,
        availW: Int,
        availH: Int,
        color: Int,
    ): StaticLayout {
        val bucketW = (availW / 4) * 4
        val bucketH = (availH / 4) * 4
        val key = LayoutCacheKey(text, bucketW, bucketH, color)
        layoutCache[key]?.let { return it }

        val minPx = spToPx(MIN_TEXT_SP)
        val maxPx = spToPx(MAX_TEXT_SP)
        var lo = minPx
        var hi = maxPx
        var bestLayout: StaticLayout? = null

        repeat(7) {
            val mid = (lo + hi) * 0.5f
            val candidate = buildLayout(text, availW, mid, color)
            if (candidate.height <= availH) {
                bestLayout = candidate
                lo = mid
            } else {
                hi = mid
            }
        }
        val finalLayout = bestLayout ?: buildLayout(text, availW, minPx, color)
        if (layoutCache.size > 128) {
            layoutCache.clear()
        }
        layoutCache[key] = finalLayout
        return finalLayout
    }

    private fun buildLayout(text: String, widthPx: Int, textSizePx: Float, color: Int): StaticLayout {
        textPaint.color = color
        textPaint.textSize = textSizePx
        return StaticLayout.Builder.obtain(text, 0, text.length, textPaint, widthPx)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
            .build()
    }

    private fun spToPx(sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP,
        sp,
        resources.displayMetrics,
    )

    private fun updateOriginalButtonIcon() {
        buttonToggleOriginal.setIconResource(
            if (isShowingOriginal) R.drawable.ic_eye_off else R.drawable.ic_eye,
        )
        buttonToggleOriginal.contentDescription = context.getString(
            if (isShowingOriginal) R.string.ocr_show_translated else R.string.ocr_toggle_original,
        )
    }

    private fun createPillIconButton(
        iconRes: Int,
        descRes: Int,
        onClick: () -> Unit,
    ): MaterialButton = MaterialButton(
        context,
        null,
        com.google.android.material.R.attr.materialIconButtonStyle,
    ).apply {
        setIconResource(iconRes)
        contentDescription = context.getString(descRes)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(
            (38 * density).roundToInt(),
            (38 * density).roundToInt(),
        )
    }

    private companion object {
        const val BUBBLE_PAD_DP = 5f
        const val INNER_TEXT_PAD_DP = 4f
        const val CORNER_RADIUS_DP = 10f
        const val MIN_BUBBLE_WIDTH_DP = 64f
        const val MIN_BUBBLE_HEIGHT_DP = 28f
        const val MIN_TEXT_SP = 9.5f
        const val MAX_TEXT_SP = 19f
        const val SCROLL_IDLE_DEBOUNCE_MS = 450L
    }
}
