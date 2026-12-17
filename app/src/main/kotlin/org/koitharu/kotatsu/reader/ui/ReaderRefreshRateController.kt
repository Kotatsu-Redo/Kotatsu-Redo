package org.koitharu.kotatsu.reader.ui

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.MotionEvent
import android.view.View
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Manually adapts the reader's refresh rate to the user's activity so high-refresh LTPO/VRR
 * screens stay silky during touch & fast flings while shedding refresh-rate and UI/GPU power
 * during static reading and reading-pace autoscroll:
 *
 * - Touch / drag / fling / zoom / fast skim (`> 160 px/s`): system default / peak Hz (90–120 Hz).
 * - Steady reading-pace autoscroll: picks the lowest exact integer VSYNC divisor of the display
 *   (e.g. `24 / 30 / 40 / 60 Hz` on a 120 Hz panel, `30 / 45 Hz` on 90 Hz, `30 / 60 Hz` on 60 Hz)
 *   that keeps motion <= 1.0–1.5 px/frame (<= 2.6 px/frame at 60 Hz), eliminating wasted empty
 *   0-pixel frames with zero pulldown judder.
 * - Static reading (`>= 600 ms` after touch/scroll settles): `LOW` frame-rate category on
 *   Android 15+ (letting LTPO/VRR drop immediately instead of lingering at 120 Hz), or seamless
 *   lower Hz on Android 11–14.
 */
class ReaderRefreshRateController(
	private val activity: Activity,
	private val rootView: View,
) : DefaultLifecycleObserver {

	sealed interface Target {
		data object Interactive : Target
		data class Autoscroll(val hz: Float) : Target
		data object ReadingIdle : Target
	}

	private val peakHz: Float
	private val isHighRefreshDisplay: Boolean
	private val seamlessLowerHz: Float?

	private var currentTarget: Target? = null
	private var isTouchDown = false
	private var isScrollActive = false
	private var isAutoscrollMoving = false
	private var autoscrollVelocityPxPerSec = 0f

	private val idleDropRunnable = Runnable {
		if (!isTouchDown && !isScrollActive) {
			applyDesiredTarget()
		}
	}

	init {
		val info = inspectDisplay()
		peakHz = info.peakHz
		isHighRefreshDisplay = info.peakHz > STANDARD_REFRESH_RATE_THRESHOLD_HZ
		seamlessLowerHz = info.seamlessLowerHz
	}

	/**
	 * Returns the exact target frame rate (Hz) for autoscroll at [velocityPxPerSec] on this
	 * display, or `0f` when peak display refresh rate should be used. Used by [ScrollTimer] to
	 * pace frames identically even on displays that ignore `setRequestedFrameRate`.
	 */
	fun targetAutoscrollHz(velocityPxPerSec: Float): Float =
		selectAutoscrollHz(velocityPxPerSec, peakHz)

	override fun onResume(owner: LifecycleOwner) {
		applyDesiredTarget()
	}

	override fun onPause(owner: LifecycleOwner) {
		rootView.removeCallbacks(idleDropRunnable)
		// Reset to default so leaving the reader never leaks a lowered frame rate.
		applyTarget(Target.Interactive)
	}

	override fun onDestroy(owner: LifecycleOwner) {
		rootView.removeCallbacks(idleDropRunnable)
	}

	fun onTouchEvent(event: MotionEvent) {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				isTouchDown = true
				rootView.removeCallbacks(idleDropRunnable)
				applyTarget(Target.Interactive)
			}

			MotionEvent.ACTION_UP,
			MotionEvent.ACTION_CANCEL -> {
				isTouchDown = false
				scheduleIdleDrop()
			}
		}
	}

	fun onScrollStateChanged(isScrolling: Boolean) {
		if (isScrollActive == isScrolling) return
		isScrollActive = isScrolling
		if (isScrolling) {
			rootView.removeCallbacks(idleDropRunnable)
			applyTarget(Target.Interactive)
		} else {
			scheduleIdleDrop()
		}
	}

	fun onAutoscrollChanged(isMoving: Boolean, velocityPxPerSec: Float) {
		isAutoscrollMoving = isMoving
		autoscrollVelocityPxPerSec = velocityPxPerSec
		if (isMoving) {
			rootView.removeCallbacks(idleDropRunnable)
			applyDesiredTarget()
		} else if (!isTouchDown && !isScrollActive) {
			scheduleIdleDrop()
		}
	}

	private fun scheduleIdleDrop() {
		rootView.removeCallbacks(idleDropRunnable)
		rootView.postDelayed(idleDropRunnable, IDLE_DROP_DELAY_MS)
	}

	private fun applyDesiredTarget() {
		val desired = when {
			isTouchDown || isScrollActive -> Target.Interactive
			isAutoscrollMoving -> {
				val hz = selectAutoscrollHz(autoscrollVelocityPxPerSec, peakHz)
				if (hz <= 0f) Target.Interactive else Target.Autoscroll(hz)
			}

			else -> Target.ReadingIdle
		}
		applyTarget(desired)
	}

	private fun applyTarget(target: Target) {
		if (currentTarget == target) return
		currentTarget = target
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
			val requested = when (target) {
				Target.Interactive -> View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
				is Target.Autoscroll -> target.hz
				Target.ReadingIdle -> if (isHighRefreshDisplay) {
					View.REQUESTED_FRAME_RATE_CATEGORY_LOW
				} else {
					View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT
				}
			}
			rootView.requestedFrameRate = requested
		} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && isHighRefreshDisplay) {
			val lowerHz = seamlessLowerHz ?: return
			val preferred = when (target) {
				Target.Interactive -> 0f
				is Target.Autoscroll, Target.ReadingIdle -> lowerHz
			}
			val window = activity.window ?: return
			val lp = window.attributes
			if (lp.preferredRefreshRate != preferred) {
				lp.preferredRefreshRate = preferred
				window.attributes = lp
			}
		}
	}

	private data class DisplayInfo(
		val peakHz: Float,
		val seamlessLowerHz: Float?,
	)

	private fun inspectDisplay(): DisplayInfo {
		val display = getDisplayCompat() ?: return DisplayInfo(60f, null)
		val activeMode = display.mode
		val sameResModes = display.supportedModes.filter {
			it.physicalWidth == activeMode.physicalWidth && it.physicalHeight == activeMode.physicalHeight
		}
		val peak = sameResModes.maxOfOrNull { it.refreshRate } ?: activeMode.refreshRate
		if (peak <= STANDARD_REFRESH_RATE_THRESHOLD_HZ) {
			return DisplayInfo(peak.coerceAtLeast(60f), null)
		}
		// Only consider seamless alternative refresh rates to avoid black-screen mode switches on API 30-34.
		val seamlessRates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			activeMode.alternativeRefreshRates.toList() + activeMode.refreshRate
		} else {
			sameResModes.map { it.refreshRate }
		}
		val lower = seamlessRates
			.filter { it >= MIN_SEAMLESS_HZ && it <= SMOOTH_AUTOSCROLL_HZ + 2f }
			.minOrNull()
		return DisplayInfo(peak, lower)
	}

	@Suppress("DEPRECATION")
	private fun getDisplayCompat(): Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
		activity.display
	} else {
		activity.windowManager.defaultDisplay
	}

	companion object {
		private const val IDLE_DROP_DELAY_MS = 600L
		private const val STANDARD_REFRESH_RATE_THRESHOLD_HZ = 65f
		private const val MIN_SEAMLESS_HZ = 48f
		private const val MIN_AUTOSCROLL_HZ = 24f
		const val SMOOTH_AUTOSCROLL_HZ = 60f
		const val SMOOTH_AUTOSCROLL_MAX_PX_PER_SEC = 160f

		// Velocity thresholds keep pixel steps <= ~1.0-1.5 px/frame on sub-60 Hz tiers so motion
		// stays visually indistinguishable from 120 Hz while dropping frame rate by 2x-5x.
		private const val ULTRA_SLOW_MAX_PX_PER_SEC = 24f
		private const val SLOW_MAX_PX_PER_SEC = 36f
		private const val MEDIUM_MAX_PX_PER_SEC = 60f

		/**
		 * Selects the lowest exact integer VSYNC divisor of [peakHz] (no pulldown judder) suited
		 * to [velocityPxPerSec], or `0f` when peak refresh rate should be used.
		 */
		internal fun selectAutoscrollHz(velocityPxPerSec: Float, peakHz: Float): Float {
			if (velocityPxPerSec <= 0f || velocityPxPerSec > SMOOTH_AUTOSCROLL_MAX_PX_PER_SEC) {
				return 0f
			}
			val nominalPeak = peakHz.roundToInt().coerceAtLeast(60)
			val desiredFloor = when {
				velocityPxPerSec <= ULTRA_SLOW_MAX_PX_PER_SEC -> 24f
				velocityPxPerSec <= SLOW_MAX_PX_PER_SEC -> 30f
				velocityPxPerSec <= MEDIUM_MAX_PX_PER_SEC -> 40f
				else -> SMOOTH_AUTOSCROLL_HZ
			}
			// Enumerate exact integer VSYNC divisors >= 24 Hz (e.g. 120 -> 24, 30, 40, 60; 90 -> 30, 45; 60 -> 30).
			var bestHz = 0f
			for (divisor in 2..6) {
				val candidate = nominalPeak.toFloat() / divisor
				if (candidate < MIN_AUTOSCROLL_HZ - 0.5f) continue
				// Require integer Hz so SurfaceFlinger & VSYNC cadence align cleanly without judder.
				if (abs(candidate - candidate.roundToInt()) > 0.05f) continue
				if (candidate >= desiredFloor - 0.5f) {
					if (bestHz == 0f || candidate < bestHz) {
						bestHz = candidate.roundToInt().toFloat()
					}
				}
			}
			return bestHz
		}
	}
}
