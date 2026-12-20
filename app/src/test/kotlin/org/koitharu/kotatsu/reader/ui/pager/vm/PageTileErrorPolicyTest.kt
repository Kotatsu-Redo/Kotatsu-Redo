package org.koitharu.kotatsu.reader.ui.pager.vm

import kotlinx.coroutines.CancellationException
import okio.IOException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageTileErrorPolicyTest {

	@Test
	fun ignoresErrorsWhenNotInLoadedState() {
		assertFalse(shouldHandleTileLoadError(isLoadedState = false, error = IOException("disk error")))
		assertFalse(shouldHandleTileLoadError(isLoadedState = false, error = IllegalArgumentException("bad colorspace")))
		assertFalse(shouldHandleTileLoadError(isLoadedState = false, error = OutOfMemoryError("oom")))
	}

	@Test
	fun ignoresCancellationAndRecycledDecoderErrors() {
		assertFalse(shouldHandleTileLoadError(isLoadedState = true, error = CancellationException("cancelled")))
		assertFalse(
			shouldHandleTileLoadError(
				isLoadedState = true,
				error = IllegalStateException("Decoder has been recycled"),
			),
		)
		assertFalse(
			shouldHandleTileLoadError(
				isLoadedState = true,
				error = IllegalStateException("BitmapRegionDecoder has been recycled"),
			),
		)
	}

	@Test
	fun handlesRealDecodeFailuresWhileLoadedSoPageDoesNotHangOnPreparing() {
		assertTrue(shouldHandleTileLoadError(isLoadedState = true, error = IllegalArgumentException("Invalid ColorSpace")))
		assertTrue(shouldHandleTileLoadError(isLoadedState = true, error = OutOfMemoryError("Failed to allocate")))
		assertTrue(shouldHandleTileLoadError(isLoadedState = true, error = IOException("Corrupt PNG")))
		assertTrue(shouldHandleTileLoadError(isLoadedState = true, error = RuntimeException("Skia decode failed")))
		assertTrue(
			shouldHandleTileLoadError(
				isLoadedState = true,
				error = IllegalStateException("unexpected decoder failure"),
			),
		)
	}
}
