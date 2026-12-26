package org.koitharu.kotatsu.reader.ui.ocr

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import androidx.appcompat.R as appcompatR

/**
 * Fullscreen overlay for selecting a speech bubble on a manga page to run on-demand OCR.
 *
 * Supports both dragging a rectangle around any bubble and a single quick tap (which creates
 * a smart bubble-sized region centered on the tap).
 */
class OcrOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    interface Listener {
        fun onRegionSelected(rawScreenRect: RectF)
        fun onTranslateFullPageRequested()
        fun onCaptureCancelled()
    }

    private enum class Mode { IDLE, SELECTING, PROCESSING }

    var listener: Listener? = null
    var onActiveChanged: ((Boolean) -> Unit)? = null

    val isActive: Boolean
        get() = mode != Mode.IDLE

    private var mode: Mode = Mode.IDLE
        set(value) {
            val wasActive = isActive
            field = value
            if (isActive != wasActive) {
                onActiveChanged?.invoke(isActive)
            }
        }

    private val density = resources.displayMetrics.density
    private val accent = context.getThemeColor(appcompatR.attr.colorPrimary, Color.WHITE)
    private val surfaceBg = context.getThemeColor(com.google.android.material.R.attr.colorSurfaceContainerHigh, Color.DKGRAY)
    private val onSurface = context.getThemeColor(com.google.android.material.R.attr.colorOnSurface, Color.WHITE)

    private val dimPaint = Paint().apply {
        color = ColorUtils.setAlphaComponent(Color.BLACK, 130)
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = accent
    }
    private val highlightFillPaint = Paint().apply {
        color = ColorUtils.setAlphaComponent(accent, 28)
    }

    private val selection = RectF()
    private val screenOffset = IntArray(2)
    private var hasSelection = false
    private var startX = 0f
    private var startY = 0f
    private var isDragging = false

    private val hintBar: LinearLayout
    private val hintText: TextView
    private val progressIndicator: CircularProgressIndicator
    private val pageButton: MaterialButton
    private val closeButton: MaterialButton

    init {
        setWillNotDraw(false)
        isClickable = true
        isFocusable = true

        val padH = (14 * density).roundToInt()
        val padV = (8 * density).roundToInt()
        hintBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setBackgroundResource(R.drawable.bg_card)
            background?.setTint(surfaceBg)
            elevation = 6f * density
            setPadding(padH, padV, (6 * density).roundToInt(), padV)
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
                marginEnd = (10 * density).roundToInt()
            }
        }

        hintText = TextView(context).apply {
            setText(R.string.ocr_overlay_hint)
            setTextColor(onSurface)
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        pageButton = MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialButtonTonalStyle,
        ).apply {
            setText(R.string.ocr_page_short)
            minWidth = 0
            minimumWidth = 0
            setPadding((10 * density).roundToInt(), 0, (10 * density).roundToInt(), 0)
            setOnClickListener {
                if (mode == Mode.SELECTING) {
                    dismiss()
                    listener?.onTranslateFullPageRequested()
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * density).roundToInt(),
            ).apply {
                marginStart = (10 * density).roundToInt()
            }
        }

        closeButton = MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialIconButtonStyle,
        ).apply {
            setIconResource(R.drawable.ic_text_close)
            contentDescription = context.getString(android.R.string.cancel)
            setOnClickListener { cancelCapture() }
            layoutParams = LinearLayout.LayoutParams(
                (36 * density).roundToInt(),
                (36 * density).roundToInt(),
            ).apply {
                marginStart = (4 * density).roundToInt()
            }
        }

        hintBar.addView(progressIndicator)
        hintBar.addView(hintText)
        hintBar.addView(pageButton)
        hintBar.addView(closeButton)

        addView(
            hintBar,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (16 * density).roundToInt()
            },
        )

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            hintBar.updateLayoutParams<LayoutParams> {
                topMargin = topInset + (16 * density).roundToInt()
            }
            insets
        }
    }

    fun startCapture() {
        selection.setEmpty()
        hasSelection = false
        isDragging = false
        progressIndicator.isVisible = false
        hintText.setText(R.string.ocr_overlay_hint)
        pageButton.isVisible = true
        closeButton.isEnabled = true
        mode = Mode.SELECTING
        isVisible = true
        invalidate()
    }

    fun showProcessing() {
        if (mode == Mode.IDLE) return
        mode = Mode.PROCESSING
        progressIndicator.isVisible = true
        pageButton.isVisible = false
        hintText.setText(R.string.ocr_recognizing)
        invalidate()
    }

    fun dismiss() {
        mode = Mode.IDLE
        hasSelection = false
        isDragging = false
        selection.setEmpty()
        isVisible = false
    }

    fun cancelCapture() {
        if (mode == Mode.IDLE) return
        dismiss()
        listener?.onCaptureCancelled()
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (mode != Mode.SELECTING) {
            return isActive
        }
        val x = event.x.coerceIn(0f, width.toFloat())
        val y = event.y.coerceIn(0f, height.toFloat())
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startX = x
                startY = y
                isDragging = true
                hasSelection = true
                selection.set(x, y, x, y)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return true
                selection.set(
                    min(startX, x),
                    min(startY, y),
                    max(startX, x),
                    max(startY, y),
                )
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDragging) return true
                isDragging = false
                val dragThreshold = MIN_DRAG_DP * density
                if (abs(x - startX) < dragThreshold && abs(y - startY) < dragThreshold) {
                    performClick()
                    // Single tap: build a smart speech-bubble-sized box around the tap
                    val halfW = (width * TAP_BOX_WIDTH_FRACTION * 0.5f).coerceAtLeast(72f * density)
                    val halfH = (height * TAP_BOX_HEIGHT_FRACTION * 0.5f).coerceAtLeast(48f * density)
                    selection.set(
                        (x - halfW).coerceAtLeast(0f),
                        (y - halfH).coerceAtLeast(0f),
                        (x + halfW).coerceAtMost(width.toFloat()),
                        (y + halfH).coerceAtMost(height.toFloat()),
                    )
                }
                invalidate()
                getLocationOnScreen(screenOffset)
                val rawRect = RectF(
                    selection.left + screenOffset[0],
                    selection.top + screenOffset[1],
                    selection.right + screenOffset[0],
                    selection.bottom + screenOffset[1],
                )
                showProcessing()
                listener?.onRegionSelected(rawRect)
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                hasSelection = false
                selection.setEmpty()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isActive) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (!hasSelection || selection.width() < 2f || selection.height() < 2f) {
            canvas.drawRect(0f, 0f, w, h, dimPaint)
            return
        }
        // Dim outside the selection rectangle in 4 strips (no saveLayer / Xfermode overhead)
        canvas.drawRect(0f, 0f, w, selection.top, dimPaint)
        canvas.drawRect(0f, selection.bottom, w, h, dimPaint)
        canvas.drawRect(0f, selection.top, selection.left, selection.bottom, dimPaint)
        canvas.drawRect(selection.right, selection.top, w, selection.bottom, dimPaint)

        val radius = 10f * density
        canvas.drawRoundRect(selection, radius, radius, highlightFillPaint)
        canvas.drawRoundRect(selection, radius, radius, borderPaint)
    }

    private companion object {
        const val MIN_DRAG_DP = 24f
        const val TAP_BOX_WIDTH_FRACTION = 0.48f
        const val TAP_BOX_HEIGHT_FRACTION = 0.18f
    }
}
