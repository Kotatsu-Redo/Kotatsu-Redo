package org.koitharu.kotatsu.reader.text

import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.activityViewModels
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.sheet.BaseAdaptiveSheet
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.databinding.SheetTextReaderSettingsBinding
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/** Where the reader of a book chooses how the text looks. Every change is applied to the page at once. */
@AndroidEntryPoint
class TextReaderSettingsSheet : BaseAdaptiveSheet<SheetTextReaderSettingsBinding>() {

	private val viewModel by activityViewModels<TextReaderViewModel>()

	private val pickFont = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
		if (uri != null) {
			viewModel.installFont(uri)
		}
	}

	private val fontButtons = mapOf(
		R.id.button_font_book to TextFont.BOOK,
		R.id.button_font_serif to TextFont.SERIF,
		R.id.button_font_sans to TextFont.SANS,
		R.id.button_font_custom to TextFont.CUSTOM,
	)
	private val flowButtons = mapOf(
		R.id.button_flow_scroll to TextFlow.SCROLL,
		R.id.button_flow_pages to TextFlow.PAGES,
	)
	private val directionButtons = mapOf(
		R.id.button_direction_auto to TextDirection.AUTO,
		R.id.button_direction_horizontal to TextDirection.HORIZONTAL,
		R.id.button_direction_vertical to TextDirection.VERTICAL,
	)
	private val animButtons = mapOf(
		R.id.button_anim_slide to TextPageAnimation.SLIDE,
		R.id.button_anim_fade to TextPageAnimation.FADE,
		R.id.button_anim_instant to TextPageAnimation.INSTANT,
	)
	private val themeItems = listOf(
		TextTheme.APP to R.string.text_reader_theme_app,
		TextTheme.LIGHT to R.string.light,
		TextTheme.SEPIA to R.string.text_reader_theme_sepia,
		TextTheme.DARK to R.string.dark,
		TextTheme.BLACK to R.string.black_dark_theme,
	)

	private val themeSwatches = HashMap<TextTheme, Pair<TextView, TextView>>()
	private var bindingInProgress = false

	override fun onCreateViewBinding(inflater: LayoutInflater, container: ViewGroup?) =
		SheetTextReaderSettingsBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: SheetTextReaderSettingsBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		buildThemeRow(binding)

		val current = viewModel.textSettings.value
		bindingInProgress = true
		binding.switchBookOnly.isChecked = viewModel.isBookSpecific.value
		showValues(binding, current)
		showLabels(binding, current)
		bindingInProgress = false

		binding.sliderFontSize.addOnChangeListener { _, value, fromUser ->
			if (fromUser) update { it.copy(fontSizePercent = value.roundToInt()) }
		}
		binding.sliderLineHeight.addOnChangeListener { _, value, fromUser ->
			if (fromUser) update { it.copy(lineHeight = value / 10f) }
		}
		binding.sliderMargin.addOnChangeListener { _, value, fromUser ->
			if (fromUser) update { it.copy(marginDp = value.roundToInt()) }
		}
		binding.sliderParagraphSpacing.addOnChangeListener { _, value, fromUser ->
			if (fromUser) update { it.copy(paragraphSpacingDp = value.roundToInt()) }
		}
		binding.chipFirstLineIndent.setOnCheckedChangeListener { _, isChecked ->
			if (!bindingInProgress) update { it.copy(firstLineIndent = isChecked) }
		}
		binding.chipJustify.setOnCheckedChangeListener { _, isChecked ->
			if (!bindingInProgress) update { it.copy(justify = isChecked) }
		}
		binding.switchShowFooter.setOnCheckedChangeListener { _, isChecked ->
			if (!bindingInProgress) update { it.copy(showFooter = isChecked) }
		}
		binding.switchSeamlessChapters.setOnCheckedChangeListener { _, isChecked ->
			if (!bindingInProgress) update { it.copy(seamlessChapters = isChecked) }
		}
		binding.toggleFont.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked || bindingInProgress) return@addOnButtonCheckedListener
			val font = fontButtons[checkedId] ?: return@addOnButtonCheckedListener
			update { it.copy(font = font) }
			if (font == TextFont.CUSTOM && viewModel.customFontVersion.value == null) {
				pickFont.launch(arrayOf("*/*"))
			}
		}
		binding.buttonFontFile.setOnClickListener { pickFont.launch(arrayOf("*/*")) }
		binding.toggleDirection.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked || bindingInProgress) return@addOnButtonCheckedListener
			val direction = directionButtons[checkedId] ?: return@addOnButtonCheckedListener
			update { it.copy(direction = direction) }
		}
		binding.toggleFlow.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked || bindingInProgress) return@addOnButtonCheckedListener
			val flow = flowButtons[checkedId] ?: return@addOnButtonCheckedListener
			update { it.copy(flow = flow) }
		}
		binding.togglePageAnimation.addOnButtonCheckedListener { _, checkedId, isChecked ->
			if (!isChecked || bindingInProgress) return@addOnButtonCheckedListener
			val anim = animButtons[checkedId] ?: return@addOnButtonCheckedListener
			update { it.copy(pageAnimation = anim) }
		}
		binding.switchBookOnly.setOnCheckedChangeListener { _, isChecked ->
			if (!bindingInProgress) viewModel.setBookSpecific(isChecked)
		}

		viewModel.isBookSpecific.observe(viewLifecycleOwner) { specific ->
			bindingInProgress = true
			if (binding.switchBookOnly.isChecked != specific) {
				binding.switchBookOnly.isChecked = specific
			}
			bindingInProgress = false
		}
		viewModel.textSettings.observe(viewLifecycleOwner) { settings ->
			bindingInProgress = true
			showValues(binding, settings)
			showLabels(binding, settings)
			bindingInProgress = false
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		viewBinding?.scrollView?.updatePadding(bottom = insets.getInsets(typeMask).bottom)
		return insets.consume(v, typeMask, bottom = true)
	}

	private fun buildThemeRow(binding: SheetTextReaderSettingsBinding) {
		val ctx = requireContext()
		val density = resources.displayMetrics.density
		val circleSize = (SWATCH_SIZE_DP * density).roundToInt()
		val isNight = isAppNight()
		val light = TextReaderStyle.palette(TextTheme.LIGHT, isNight)
		val dark = TextReaderStyle.palette(TextTheme.DARK, isNight)
		val ripple = TypedValue().also {
			ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
		}.resourceId
		binding.rowThemes.removeAllViews()
		themeSwatches.clear()

		for ((theme, labelRes) in themeItems) {
			val label = getString(labelRes)
			val item = LinearLayout(ctx).apply {
				orientation = LinearLayout.VERTICAL
				gravity = Gravity.CENTER_HORIZONTAL
				isClickable = true
				isFocusable = true
				contentDescription = label
				if (ripple != 0) setBackgroundResource(ripple)
				val padH = (2 * density).roundToInt()
				val padV = (6 * density).roundToInt()
				setPadding(padH, padV, padH, padV)
				layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
				setOnClickListener { update { it.copy(theme = theme) } }
			}
			val circle = TextView(ctx).apply {
				gravity = Gravity.CENTER
				includeFontPadding = false
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
				typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
				layoutParams = LinearLayout.LayoutParams(circleSize, circleSize)
				if (theme == TextTheme.APP) {
					// Following the app: half the light page, half the dark one, each letter in its own half's ink
					text = SpannableString(SAMPLE).apply {
						setSpan(ForegroundColorSpan(light.textArgb), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
						setSpan(ForegroundColorSpan(dark.textArgb), 1, 2, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
					}
				} else {
					text = SAMPLE
					setTextColor(TextReaderStyle.palette(theme, isNight).textArgb)
				}
			}
			val caption = AppCompatTextView(ctx).apply {
				text = label
				gravity = Gravity.CENTER
				// Two lines, then smaller, so that no language's name of a theme is ever cut off
				maxLines = 2
				setLineSpacing(0f, 0.9f)
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
				layoutParams = LinearLayout.LayoutParams(
					ViewGroup.LayoutParams.MATCH_PARENT,
					ViewGroup.LayoutParams.WRAP_CONTENT,
				).apply { topMargin = (4 * density).roundToInt() }
			}
			TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(caption, 9, 12, 1, TypedValue.COMPLEX_UNIT_SP)
			item.addView(circle)
			item.addView(caption)
			binding.rowThemes.addView(item)
			themeSwatches[theme] = circle to caption
		}
	}

	private fun updateThemeSelection(binding: SheetTextReaderSettingsBinding, selected: TextTheme) {
		val density = resources.displayMetrics.density
		val isNight = isAppNight()
		val primary = MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary)
		val outline = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOutline)
		val muted = MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurfaceVariant)
		val light = TextReaderStyle.palette(TextTheme.LIGHT, isNight)
		val dark = TextReaderStyle.palette(TextTheme.DARK, isNight)
		for ((theme, pair) in themeSwatches) {
			val (circle, caption) = pair
			val palette = TextReaderStyle.palette(theme, isNight)
			val active = theme == selected
			val split = theme == TextTheme.APP
			circle.background = SwatchDrawable(
				fillStart = if (split) light.backgroundArgb else palette.backgroundArgb,
				fillEnd = if (split) dark.backgroundArgb else palette.backgroundArgb,
				splitX = if (split) sampleSplitX(circle) else Float.NaN,
				borderColor = ColorUtils.setAlphaComponent(outline, if (active) 0x66 else 0xB3),
				borderWidth = 1f * density,
				ringColor = if (active) primary else Color.TRANSPARENT,
				ringWidth = 2.5f * density,
				ringGap = 3f * density,
			)
			circle.isSelected = active
			caption.setTextColor(if (active) primary else muted)
			caption.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
			(caption.parent as? View)?.isSelected = active
		}
	}

	/** Where, from the left of [circle], the first letter of the sample ends: the split of the "Follow app" swatch. */
	private fun sampleSplitX(circle: TextView): Float {
		val paint = circle.paint
		val whole = paint.measureText(SAMPLE)
		val first = paint.measureText(SAMPLE, 0, 1)
		val width = (SWATCH_SIZE_DP * resources.displayMetrics.density).roundToInt()
		return (width - whole) / 2f + first
	}

	private fun isAppNight() =
		resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

	/**
	 * A theme swatch: a disc of the page colour (or two halves of it, split at [splitX] from the left) with a thin rim so
	 * that a white page on a white sheet or a black page on a black one still has an edge, and, when chosen, a ring
	 * around it with a gap, in the app's accent.
	 */
	private class SwatchDrawable(
		private val fillStart: Int,
		private val fillEnd: Int,
		private val splitX: Float,
		private val borderColor: Int,
		private val borderWidth: Float,
		private val ringColor: Int,
		private val ringWidth: Float,
		private val ringGap: Float,
	) : Drawable() {

		private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
		private var drawAlpha = 255

		override fun draw(canvas: Canvas) {
			val b = bounds
			val cx = b.exactCenterX()
			val cy = b.exactCenterY()
			val outer = min(b.width(), b.height()) / 2f
			if (Color.alpha(ringColor) != 0) {
				paint.style = Paint.Style.STROKE
				paint.strokeWidth = ringWidth
				setPaintColor(ringColor)
				canvas.drawCircle(cx, cy, outer - ringWidth / 2f, paint)
			}
			val r = outer - ringWidth - ringGap
			paint.style = Paint.Style.FILL
			setPaintColor(fillStart)
			canvas.drawCircle(cx, cy, r, paint)
			if (fillEnd != fillStart && !splitX.isNaN()) {
				val count = canvas.save()
				canvas.clipRect(b.left + splitX, cy - r, cx + r, cy + r)
				setPaintColor(fillEnd)
				canvas.drawCircle(cx, cy, r, paint)
				canvas.restoreToCount(count)
			}
			if (borderWidth > 0f) {
				paint.style = Paint.Style.STROKE
				paint.strokeWidth = borderWidth
				setPaintColor(borderColor)
				canvas.drawCircle(cx, cy, r - borderWidth / 2f, paint)
			}
		}

		private fun setPaintColor(color: Int) {
			paint.color = color
			paint.alpha = Color.alpha(color) * drawAlpha / 255
		}

		override fun setAlpha(alpha: Int) {
			drawAlpha = alpha
			invalidateSelf()
		}

		override fun setColorFilter(colorFilter: ColorFilter?) {
			paint.colorFilter = colorFilter
		}

		@Deprecated("Deprecated in Java")
		override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
	}

	private companion object {
		const val SAMPLE = "Aa"
		const val SWATCH_SIZE_DP = 56
	}

	private fun update(transform: (TextReaderSettings) -> TextReaderSettings) {
		viewModel.updateSettings(transform)
		viewBinding?.let { showLabels(it, viewModel.textSettings.value) }
	}

	private fun showValues(binding: SheetTextReaderSettingsBinding, s: TextReaderSettings) {
		binding.sliderFontSize.value = snap(s.fontSizePercent, TextReaderSettings.MIN_FONT_SIZE, 5)
		binding.sliderLineHeight.value = (s.lineHeight * 10f).roundToInt().toFloat()
		binding.sliderMargin.value = snap(s.marginDp, TextReaderSettings.MIN_MARGIN, 4)
		binding.sliderParagraphSpacing.value = snap(s.paragraphSpacingDp, TextReaderSettings.MIN_PARAGRAPH_SPACING, 2)
		if (binding.chipFirstLineIndent.isChecked != s.firstLineIndent) {
			binding.chipFirstLineIndent.isChecked = s.firstLineIndent
		}
		if (binding.chipJustify.isChecked != s.justify) {
			binding.chipJustify.isChecked = s.justify
		}
		if (binding.switchShowFooter.isChecked != s.showFooter) {
			binding.switchShowFooter.isChecked = s.showFooter
		}
		if (binding.switchSeamlessChapters.isChecked != s.seamlessChapters) {
			binding.switchSeamlessChapters.isChecked = s.seamlessChapters
		}
		checkSegment(binding.toggleFont, fontButtons.entries.first { it.value == s.font }.key)
		checkSegment(binding.toggleFlow, flowButtons.entries.first { it.value == s.flow }.key)
		checkSegment(binding.toggleDirection, directionButtons.entries.first { it.value == s.direction }.key)
		checkSegment(binding.togglePageAnimation, animButtons.entries.first { it.value == s.pageAnimation }.key)
		binding.rowFontFile.isVisible = s.font == TextFont.CUSTOM
		binding.layoutPageAnimation.isVisible = s.flow == TextFlow.PAGES
		updateThemeSelection(binding, s.theme)
	}

	private fun snap(value: Int, from: Int, step: Int): Float =
		(from + ((value - from) / step.toFloat()).roundToInt() * step).toFloat()

	private fun checkSegment(group: MaterialButtonToggleGroup, buttonId: Int) {
		if (group.checkedButtonId != buttonId) {
			group.check(buttonId)
		}
	}

	private fun showLabels(binding: SheetTextReaderSettingsBinding, s: TextReaderSettings) {
		binding.labelFontSize.text = "${s.fontSizePercent}%"
		binding.labelLineHeight.text = String.format(Locale.getDefault(), "%.1f", s.lineHeight)
		binding.labelMargin.text = "${s.marginDp} dp"
		binding.labelParagraphSpacing.text = "${s.paragraphSpacingDp} dp"
		binding.labelFontFile.text = if (viewModel.customFontVersion.value != null) {
			s.customFontName ?: getString(R.string.text_reader_font_none)
		} else {
			getString(R.string.text_reader_font_none)
		}
	}
}
