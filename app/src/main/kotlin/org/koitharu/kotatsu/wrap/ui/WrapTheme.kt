package org.koitharu.kotatsu.wrap.ui

import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.google.android.material.R as materialR
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.main.ui.nav.composeColorSchemeFromTheme

/**
 * The Wrap's Material 3 theme, taken from the app's own theme so it follows whatever the user
 * picked: Totoro and the named schemes, Monet / Expressive dynamic colour, light, dark and AMOLED
 * (which turns the surfaces pure black). The floating nav bar's bridge resolves the core roles;
 * the extra containers the story cycles through are resolved here the same way.
 */
@Composable
fun WrapTheme(content: @Composable () -> Unit) {
	val context = LocalContext.current
	val isDark = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
		Configuration.UI_MODE_NIGHT_YES
	val scheme = remember(context, isDark) { wrapColorScheme(context, isDark) }
	val typography = rememberWrapTypography()
	MaterialTheme(
		colorScheme = scheme,
		typography = typography,
		shapes = WrapShapes,
		content = content,
	)
}

private fun wrapColorScheme(context: Context, isDark: Boolean): ColorScheme {
	val base = composeColorSchemeFromTheme(context, isDark)
	fun c(@AttrRes attr: Int, fallback: Color): Color {
		val tv = TypedValue()
		if (!context.theme.resolveAttribute(attr, tv, true)) return fallback
		val argb = if (tv.resourceId != 0) {
			ResourcesCompat.getColor(context.resources, tv.resourceId, context.theme)
		} else {
			tv.data
		}
		return Color(argb)
	}
	return base.copy(
		tertiaryContainer = c(materialR.attr.colorTertiaryContainer, base.tertiaryContainer),
		onTertiaryContainer = c(materialR.attr.colorOnTertiaryContainer, base.onTertiaryContainer),
		surfaceContainerLowest = c(materialR.attr.colorSurfaceContainerLowest, base.surfaceContainerLowest),
		surfaceContainerLow = c(materialR.attr.colorSurfaceContainerLow, base.surfaceContainerLow),
		surfaceVariant = c(materialR.attr.colorSurfaceVariant, base.surfaceVariant),
		background = c(android.R.attr.colorBackground, base.background),
		onBackground = c(materialR.attr.colorOnBackground, base.onBackground),
		inverseSurface = c(materialR.attr.colorSurfaceInverse, base.inverseSurface),
		inverseOnSurface = c(materialR.attr.colorOnSurfaceInverse, base.inverseOnSurface),
		inversePrimary = c(materialR.attr.colorPrimaryInverse, base.inversePrimary),
		error = c(androidx.appcompat.R.attr.colorError, base.error),
	)
}

/** Large, soft corners: 28dp is the app's own extra-large (the Explore buttons use it). */
val WrapShapes = Shapes(
	small = RoundedCornerShape(12.dp),
	medium = RoundedCornerShape(20.dp),
	large = RoundedCornerShape(28.dp),
	extraLarge = RoundedCornerShape(32.dp),
)

/** Google Sans throughout, as in the rest of the app, with tabular figures on display sizes. */
@OptIn(ExperimentalTextApi::class)
@Composable
private fun rememberWrapTypography(): Typography = remember {
	fun w(weight: Int) = FontVariation.Settings(FontVariation.weight(weight))
	val sans = FontFamily(
		Font(R.font.google_sans, weight = FontWeight.Normal, variationSettings = w(400)),
		Font(R.font.google_sans, weight = FontWeight.Medium, variationSettings = w(500)),
		Font(R.font.google_sans, weight = FontWeight.SemiBold, variationSettings = w(600)),
		Font(R.font.google_sans, weight = FontWeight.Bold, variationSettings = w(700)),
	)
	val base = Typography()
	fun TextStyle.sans(weight: FontWeight? = null) = copy(fontFamily = sans, fontWeight = weight ?: fontWeight)
	base.copy(
		displayLarge = base.displayLarge.sans(FontWeight.Bold).copy(fontFeatureSettings = "tnum", letterSpacing = (-1.5).sp),
		displayMedium = base.displayMedium.sans(FontWeight.Bold).copy(fontFeatureSettings = "tnum", letterSpacing = (-1).sp),
		displaySmall = base.displaySmall.sans(FontWeight.Bold).copy(letterSpacing = (-0.5).sp),
		headlineLarge = base.headlineLarge.sans(FontWeight.Bold),
		headlineMedium = base.headlineMedium.sans(FontWeight.Bold),
		headlineSmall = base.headlineSmall.sans(FontWeight.SemiBold),
		titleLarge = base.titleLarge.sans(FontWeight.SemiBold),
		titleMedium = base.titleMedium.sans(FontWeight.SemiBold),
		titleSmall = base.titleSmall.sans(FontWeight.SemiBold),
		bodyLarge = base.bodyLarge.sans(),
		bodyMedium = base.bodyMedium.sans(),
		bodySmall = base.bodySmall.sans(),
		labelLarge = base.labelLarge.sans(FontWeight.SemiBold),
		labelMedium = base.labelMedium.sans(FontWeight.SemiBold),
		labelSmall = base.labelSmall.sans(FontWeight.Medium),
	)
}

/** The hero numerals: displayLarge pushed to poster size, tight and tabular so counting doesn't jitter. */
val Typography.heroNumber: TextStyle
	get() = displayLarge.copy(fontSize = 112.sp, lineHeight = 108.sp, letterSpacing = (-4).sp)

/**
 * Material 3 Expressive motion, as springs. Spatial specs may overshoot (things that move or
 * grow); effects specs never do (colour, alpha, counting).
 */
object WrapMotion {

	fun <T> fastSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.6f, stiffness = 800f)

	fun <T> spatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

	fun <T> slowSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 200f)

	fun <T> bouncy(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.5f, stiffness = 300f)

	fun <T> effects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

	fun <T> slowEffects(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 800f)
}
