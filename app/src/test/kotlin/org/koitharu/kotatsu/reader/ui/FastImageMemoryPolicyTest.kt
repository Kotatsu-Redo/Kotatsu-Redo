package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastImageMemoryPolicyTest {

	@Test
	fun `canPredecode disables predecode on Android 7 and low RAM devices`() {
		assertFalse(FastImageMemoryPolicy.canPredecode(sdkInt = 24, isLowRam = false))
		assertFalse(FastImageMemoryPolicy.canPredecode(sdkInt = 25, isLowRam = false))
		assertTrue(FastImageMemoryPolicy.canPredecode(sdkInt = 26, isLowRam = false))
		assertFalse(FastImageMemoryPolicy.canPredecode(sdkInt = 34, isLowRam = true))
	}

	@Test
	fun `canUseSinglePass rejects WebP and PNG on Android 7 even with ample system RAM`() {
		// Reproduces KOTATSU-1MA (Android 7.0, ~700 MB free system RAM)
		val pixels = 1080L * 14000L
		val estimatedBytes = pixels * 2L
		assertFalse(
			FastImageMemoryPolicy.canUseSinglePass(
				sdkInt = 24,
				isLowRam = false,
				isPlatformAvifUnsupported = false,
				isJxl = false,
				pixels = pixels,
				estimatedBytes = estimatedBytes,
				maxPixels = 20_000_000L,
				maxBytes = 44L * 1024L * 1024L,
				ramAvailableBytes = 700L * 1024L * 1024L,
				ramHeadroomBytes = 64L * 1024L * 1024L,
				javaHeapFreeBytes = 128L * 1024L * 1024L,
			),
		)
	}

	@Test
	fun `canUseSinglePass allows 14_5 MP RGB_565 WebP strip on API 26 plus with sufficient RAM`() {
		val pixels = 1100L * 13205L
		val estimatedBytes = pixels * 2L
		assertTrue(
			FastImageMemoryPolicy.canUseSinglePass(
				sdkInt = 26,
				isLowRam = false,
				isPlatformAvifUnsupported = false,
				isJxl = false,
				pixels = pixels,
				estimatedBytes = estimatedBytes,
				maxPixels = 20_000_000L,
				maxBytes = 44L * 1024L * 1024L,
				ramAvailableBytes = 512L * 1024L * 1024L,
				ramHeadroomBytes = 64L * 1024L * 1024L,
				javaHeapFreeBytes = 32L * 1024L * 1024L,
			),
		)
	}

	@Test
	fun `canUseSinglePass enforces Java heap headroom for AVIF and JXL on API 24`() {
		val pixels = 4500L * 2000L
		val estimatedBytes = pixels * 2L // 18 MB
		// Required heap on API < 26 = 18 MB * 2 + 24 MB = 60 MB
		assertFalse(
			FastImageMemoryPolicy.canUseSinglePass(
				sdkInt = 24,
				isLowRam = false,
				isPlatformAvifUnsupported = true,
				isJxl = false,
				pixels = pixels,
				estimatedBytes = estimatedBytes,
				maxPixels = 24_000_000L,
				maxBytes = 44L * 1024L * 1024L,
				ramAvailableBytes = 700L * 1024L * 1024L,
				ramHeadroomBytes = 64L * 1024L * 1024L,
				javaHeapFreeBytes = 50L * 1024L * 1024L,
			),
		)
		assertTrue(
			FastImageMemoryPolicy.canUseSinglePass(
				sdkInt = 24,
				isLowRam = false,
				isPlatformAvifUnsupported = false,
				isJxl = true,
				pixels = pixels,
				estimatedBytes = estimatedBytes,
				maxPixels = 24_000_000L,
				maxBytes = 44L * 1024L * 1024L,
				ramAvailableBytes = 700L * 1024L * 1024L,
				ramHeadroomBytes = 64L * 1024L * 1024L,
				javaHeapFreeBytes = 80L * 1024L * 1024L,
			),
		)
	}
}
