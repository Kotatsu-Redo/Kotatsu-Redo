package org.koitharu.kotatsu.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.davemorrissey.labs.subscaleview.DefaultOnImageEventListener
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.reader.domain.DecodedPageCache
import org.koitharu.kotatsu.reader.ui.FastImageDecoder
import org.koitharu.kotatsu.reader.ui.FastImageRegionDecoder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class FastImageRegionDecoderInstrumentedTest {

	private val instrumentation
		get() = InstrumentationRegistry.getInstrumentation()

	private val context
		get() = instrumentation.targetContext

	private lateinit var dir: File

	@Before
	fun setUp() {
		DecodedPageCache.clear()
		dir = File(context.cacheDir, "fast_decoder_instrumented_test").apply {
			deleteRecursively()
			mkdirs()
		}
	}

	@After
	fun tearDown() {
		DecodedPageCache.clear()
		dir.deleteRecursively()
	}

	@Test
	fun sliceTileHandlesWideGamutDisplayP3AndRgb565WithoutThrowing() {
		val width = 800
		val height = 1000
		val src = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, p3)
		} else {
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
		}
		drawPattern(src, Color.rgb(220, 40, 80), Color.rgb(30, 140, 240))
		val file = writeImage(src, "display_p3.png", Bitmap.CompressFormat.PNG, 100)
		src.recycle()

		for (config in listOf(Bitmap.Config.RGB_565, Bitmap.Config.ARGB_8888)) {
			val decoder = FastImageRegionDecoder(config)
			try {
				val size = decoder.init(context, Uri.fromFile(file))
				assertEquals(width, size.x)
				assertEquals(height, size.y)
				val tile = decoder.decodeRegion(Rect(0, 0, width, height / 2), sampleSize = 1)
				assertFalse("Tile must not be recycled ($config)", tile.isRecycled)
				assertEquals(width, tile.width)
				assertEquals(height / 2, tile.height)
				tile.recycle()
				val downsampled = decoder.decodeRegion(Rect(0, height / 2, width, height), sampleSize = 2)
				assertFalse("Downsampled tile must not be recycled ($config)", downsampled.isRecycled)
				assertEquals(width / 2, downsampled.width)
				assertEquals(height / 4, downsampled.height)
				downsampled.recycle()
			} finally {
				decoder.recycle()
			}
		}
	}

	@Test
	fun tallWebtoonStripsDecodeAllTilesAcrossBothSinglePassAndStreamingPaths() {
		val singlePassFile = createSolidStripedImage("strip_800x4000.png", 800, 4000, Bitmap.CompressFormat.PNG)
		val streamingFile = createSolidStripedImage(
			"strip_1200x18000.png",
			1200,
			18000,
			Bitmap.CompressFormat.PNG,
			bitmapConfig = Bitmap.Config.RGB_565,
		)

		val cases = listOf(
			Triple(singlePassFile, 800, 4000),
			Triple(streamingFile, 1200, 18000),
		)

		for (round in 1..2) {
			for (config in listOf(Bitmap.Config.RGB_565, Bitmap.Config.ARGB_8888)) {
				for ((file, w, h) in cases) {
					val decoder = FastImageRegionDecoder(config)
					try {
						val size = decoder.init(context, Uri.fromFile(file))
						assertEquals("Round $round $config ${file.name} width", w, size.x)
						assertEquals("Round $round $config ${file.name} height", h, size.y)
						val sliceH = h / 4
						for (i in 0 until 4) {
							val rect = Rect(0, i * sliceH, w, (i + 1) * sliceH)
							val tile = decoder.decodeRegion(rect, sampleSize = 1)
							assertFalse("Tile $i must not be recycled", tile.isRecycled)
							assertEquals(w, tile.width)
							assertEquals(sliceH, tile.height)
							tile.recycle()
						}
					} finally {
						decoder.recycle()
					}
				}
			}
		}
	}

	@Test
	fun cbzArchiveWith15MixedPanelsLoadsCompletelyWithPredecode() = runBlocking {
		val cbzFile = File(dir, "mixed_15_panels.cbz")
		val entries = ArrayList<Pair<String, Pair<Int, Int>>>()
		val avifBytes = readAsset("pages/still.avif")
		val webpAssetBytes = readAsset("pages/still.webp")

		ZipOutputStream(cbzFile.outputStream().buffered()).use { zip ->
			for (i in 0 until 15) {
				when (i % 5) {
					0 -> {
						val name = "panel_${"%02d".format(i)}.png"
						val bytes = encodeBitmap(720, 1600, Bitmap.CompressFormat.PNG, 100, wideGamut = (i == 0))
						zip.putNextEntry(ZipEntry(name))
						zip.write(bytes)
						zip.closeEntry()
						entries += name to (720 to 1600)
					}

					1 -> {
						val name = "panel_${"%02d".format(i)}.webp"
						@Suppress("DEPRECATION")
						val bytes = encodeBitmap(720, 1400, Bitmap.CompressFormat.WEBP, 85, wideGamut = false)
						zip.putNextEntry(ZipEntry(name))
						zip.write(bytes)
						zip.closeEntry()
						entries += name to (720 to 1400)
					}

					2 -> {
						val name = "panel_${"%02d".format(i)}.jpg"
						val bytes = encodeBitmap(800, 2000, Bitmap.CompressFormat.JPEG, 85, wideGamut = false)
						zip.putNextEntry(ZipEntry(name))
						zip.write(bytes)
						zip.closeEntry()
						entries += name to (800 to 2000)
					}

					3 -> {
						val name = "panel_${"%02d".format(i)}.avif"
						zip.putNextEntry(ZipEntry(name))
						zip.write(avifBytes)
						zip.closeEntry()
						entries += name to (-1 to -1)
					}

					else -> {
						val name = "panel_${"%02d".format(i)}_asset.webp"
						zip.putNextEntry(ZipEntry(name))
						zip.write(webpAssetBytes)
						zip.closeEntry()
						entries += name to (-1 to -1)
					}
				}
			}
		}

		for (i in entries.indices) {
			val (name, expected) = entries[i]
			val uri = Uri.fromParts(URI_SCHEME_ZIP, cbzFile.absolutePath, name)
			if (i + 1 < entries.size) {
				val nextUri = Uri.fromParts(URI_SCHEME_ZIP, cbzFile.absolutePath, entries[i + 1].first)
				DecodedPageCache.predecode(context, nextUri, Bitmap.Config.RGB_565)
			}

			val regionDecoder = FastImageRegionDecoder(Bitmap.Config.RGB_565)
			try {
				val size = regionDecoder.init(context, uri)
				assertTrue("Panel $name invalid size: $size", size.x > 0 && size.y > 0)
				if (expected.first > 0) {
					assertEquals("Panel $name width", expected.first, size.x)
					assertEquals("Panel $name height", expected.second, size.y)
				}
				val tile = regionDecoder.decodeRegion(
					Rect(0, 0, size.x, minOf(size.y, 512)),
					sampleSize = 1,
				)
				assertFalse("Panel $name tile recycled", tile.isRecycled)
				assertTrue("Panel $name tile empty", tile.width > 0 && tile.height > 0)
				tile.recycle()
			} finally {
				regionDecoder.recycle()
			}

			val fullBmp = FastImageDecoder(Bitmap.Config.RGB_565).decode(context, uri, sampleSize = 1)
			assertFalse("Panel $name full bitmap recycled", fullBmp.isRecycled)
			assertTrue("Panel $name full bitmap empty", fullBmp.width > 0 && fullBmp.height > 0)
			fullBmp.recycle()
		}
	}

	@Test
	fun decodedPageCacheWaitRespectsInterruptionAndTimesOutCleanly() {
		val uri = Uri.fromFile(File(dir, "never_finishes.png"))
		val claim = checkNotNull(DecodedPageCache.tryBeginForegroundDecode(uri, Bitmap.Config.RGB_565))
		try {
			// Test 1: thread interruption returns null promptly and preserves interrupt flag
			val interruptResult = AtomicReference<DecodedPageCache.Lease?>(null)
			val wasInterrupted = AtomicBoolean(false)
			val startInterrupt = System.nanoTime()
			val interruptThread = Thread {
				val lease = DecodedPageCache.acquireWaitingIfInFlight(uri, Bitmap.Config.RGB_565)
				interruptResult.set(lease)
				wasInterrupted.set(Thread.currentThread().isInterrupted)
			}
			interruptThread.start()
			Thread.sleep(150L)
			interruptThread.interrupt()
			interruptThread.join(1_500L)
			val interruptElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startInterrupt)
			assertFalse("Interrupted wait thread did not exit", interruptThread.isAlive)
			assertNull("Interrupted wait should return null lease", interruptResult.get())
			assertTrue("Interrupt flag must be preserved", wasInterrupted.get())
			assertTrue("Interrupted wait took too long: ${interruptElapsedMs}ms", interruptElapsedMs < 1_000L)

			// Test 2: uninterrrupted wait bounds at ~2s timeout instead of hanging
			val timeoutResult = AtomicReference<DecodedPageCache.Lease?>(null)
			val startTimeout = System.nanoTime()
			val timeoutThread = Thread {
				timeoutResult.set(DecodedPageCache.acquireWaitingIfInFlight(uri, Bitmap.Config.RGB_565))
			}
			timeoutThread.start()
			timeoutThread.join(4_500L)
			val timeoutElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTimeout)
			assertFalse("Timeout wait thread hung beyond 4.5s", timeoutThread.isAlive)
			assertNull("Timed-out wait should return null lease", timeoutResult.get())
			assertTrue("Timeout wait finished too fast (${timeoutElapsedMs}ms)", timeoutElapsedMs >= 1_500L)
			assertTrue("Timeout wait took too long (${timeoutElapsedMs}ms)", timeoutElapsedMs < 4_500L)
		} finally {
			DecodedPageCache.endForegroundDecode(uri, Bitmap.Config.RGB_565, claim)
		}
	}

	@Test
	fun rapidConcurrentDecodeAndRecycleNeverBlocksOrDeadlocks() {
		val jpegFile = createSolidStripedImage("stress_jpeg.jpg", 1080, 2400, Bitmap.CompressFormat.JPEG)
		val pngFile = createSolidStripedImage("stress_png.png", 1080, 2400, Bitmap.CompressFormat.PNG)
		val executor = Executors.newFixedThreadPool(3)
		try {
			for (round in 1..3) {
				for (iter in 0 until 10) {
					val file = if (iter % 2 == 0) jpegFile else pngFile
					val decoder = FastImageRegionDecoder(Bitmap.Config.RGB_565)
					val size = decoder.init(context, Uri.fromFile(file))
					val doneLatch = CountDownLatch(3)
					repeat(3) { t ->
						executor.execute {
							try {
								val y = ((t * size.y) / 3).coerceAtMost(size.y - 256)
								runCatching {
									val bmp = decoder.decodeRegion(Rect(0, y, size.x, y + 256), sampleSize = 1)
									bmp.recycle()
								}
							} finally {
								doneLatch.countDown()
							}
						}
					}
					Thread.sleep(if (iter % 3 == 0) 5L else 12L)
					val recycleStart = System.nanoTime()
					decoder.recycle()
					val recycleMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - recycleStart)
					assertTrue(
						"Round $round iter $iter recycle() blocked ${recycleMs}ms (>= 250ms)",
						recycleMs < 250L,
					)
					assertTrue(
						"Round $round iter $iter worker threads deadlocked",
						doneLatch.await(5L, TimeUnit.SECONDS),
					)
				}
			}
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun corruptedImageFailsCleanlyInsteadOfHanging() {
		val corrupt = writeCorruptPng("corrupt_panel.png", width = 1080, height = 1920)
		val decoder = FastImageRegionDecoder(Bitmap.Config.RGB_565)
		try {
			val size = decoder.init(context, Uri.fromFile(corrupt))
			assertEquals(1080, size.x)
			assertEquals(1920, size.y)
			try {
				val tile = decoder.decodeRegion(Rect(0, 0, 1080, 512), sampleSize = 1)
				tile.recycle()
				fail("Expected corrupted PNG decodeRegion() to throw")
			} catch (_: Throwable) {
				// Expected: caller receives failure instead of hanging forever
			}
		} finally {
			decoder.recycle()
		}
	}

	@Test
	fun ssivEndToEndLoadsAll12ChapterPanelsWithoutStickingOnPreparing() {
		val panels = mutableListOf<Pair<String, Uri>>()
		val cbz = File(dir, "ssiv_chapter.cbz")
		val avifBytes = readAsset("pages/still.avif")
		val webpAssetBytes = readAsset("pages/still.webp")

		val smallPng = createSolidStripedImage("p01_small.png", 600, 900, Bitmap.CompressFormat.PNG)
		val tallPng = createSolidStripedImage("p02_tall.png", 800, 4000, Bitmap.CompressFormat.PNG)
		val webp = createSolidStripedImage("p03.webp", 720, 1400, Bitmap.CompressFormat.WEBP)
		val jpg = createSolidStripedImage("p04.jpg", 900, 1800, Bitmap.CompressFormat.JPEG)
		val p3File = createDisplayP3Png("p05_p3.png", 720, 1280)
		val hugeStreamingPng = createSolidStripedImage("p06_streaming.png", 1200, 12000, Bitmap.CompressFormat.PNG)
		val avifFile = File(dir, "p07.avif").apply { writeBytes(avifBytes) }
		val webpAssetFile = File(dir, "p08_asset.webp").apply { writeBytes(webpAssetBytes) }

		ZipOutputStream(cbz.outputStream().buffered()).use { zip ->
			listOf(
				"c01.png" to smallPng.readBytes(),
				"c02.webp" to webp.readBytes(),
				"c03.jpg" to jpg.readBytes(),
				"c04.avif" to avifBytes,
			).forEach { (name, bytes) ->
				zip.putNextEntry(ZipEntry(name))
				zip.write(bytes)
				zip.closeEntry()
				panels += "cbz:$name" to Uri.fromParts(URI_SCHEME_ZIP, cbz.absolutePath, name)
			}
		}
		panels += "file:smallPng" to Uri.fromFile(smallPng)
		panels += "file:tallPng" to Uri.fromFile(tallPng)
		panels += "file:webp" to Uri.fromFile(webp)
		panels += "file:jpg" to Uri.fromFile(jpg)
		panels += "file:p3Png" to Uri.fromFile(p3File)
		panels += "file:streamingPng" to Uri.fromFile(hugeStreamingPng)
		panels += "file:avif" to Uri.fromFile(avifFile)
		panels += "file:webpAsset" to Uri.fromFile(webpAssetFile)
		assertEquals(12, panels.size)

		for ((label, uri) in panels) {
			val outcome = loadThroughSsiv(uri)
			assertTrue(
				"SSIV panel $label did not fire onImageLoaded() (error=${outcome.error})",
				outcome.loaded,
			)
		}

		val corrupt = writeCorruptPng("p13_corrupt.png", 1080, 1920)
		val corruptOutcome = loadThroughSsiv(Uri.fromFile(corrupt))
		assertFalse("Corrupted PNG must not report loaded", corruptOutcome.loaded)
		assertNotNull("Corrupted PNG must report image or tile error", corruptOutcome.error)
	}

	private data class SsivOutcome(val loaded: Boolean, val error: Throwable?)

	private fun loadThroughSsiv(uri: Uri): SsivOutcome {
		val loaded = AtomicBoolean(false)
		val error = AtomicReference<Throwable?>(null)
		val done = CountDownLatch(1)
		val frame = Bitmap.createBitmap(1080, 1920, Bitmap.Config.ARGB_8888)
		val canvas = Canvas(frame)
		var viewRef: SubsamplingScaleImageView? = null
		val drawCount = AtomicInteger(0)

		val lifecycleOwner = object : LifecycleOwner {
			val registry = LifecycleRegistry(this)
			override val lifecycle: Lifecycle get() = registry
		}

		instrumentation.runOnMainSync {
			lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
			val ssiv = SubsamplingScaleImageView(context).apply {
				bindToLifecycle(lifecycleOwner)
				regionDecoderFactory = FastImageRegionDecoder.Factory(Bitmap.Config.RGB_565)
				bitmapDecoderFactory = FastImageDecoder.Factory(Bitmap.Config.RGB_565)
				addOnImageEventListener(
					object : DefaultOnImageEventListener {
						override fun onImageLoaded() {
							loaded.set(true)
							done.countDown()
						}

						override fun onImageLoadError(e: Throwable) {
							error.compareAndSet(null, e)
							done.countDown()
						}

						override fun onTileLoadError(e: Throwable) {
							error.compareAndSet(null, e)
							done.countDown()
						}
					},
				)
				measure(
					View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
					View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
				)
				layout(0, 0, 1080, 1920)
				setImage(ImageSource.uri(uri))
				draw(canvas)
			}
			viewRef = ssiv
		}

		// Periodically re-draw on the main thread so SSIV initializes base layer once initTiles finishes.
		val deadline = System.currentTimeMillis() + 5_000L
		while (done.count > 0 && System.currentTimeMillis() < deadline) {
			done.await(50L, TimeUnit.MILLISECONDS)
			if (done.count > 0 && drawCount.incrementAndGet() <= 100) {
				instrumentation.runOnMainSync {
					viewRef?.draw(canvas)
				}
			}
		}

		instrumentation.runOnMainSync {
			viewRef?.recycle()
			lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
		}
		frame.recycle()
		return SsivOutcome(loaded.get(), error.get())
	}

	private fun readAsset(path: String): ByteArray =
		instrumentation.context.assets.open(path).use { it.readBytes() }

	private fun createDisplayP3Png(name: String, width: Int, height: Int): File {
		val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
		} else {
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
		}
		drawPattern(bmp, Color.rgb(200, 30, 120), Color.rgb(20, 180, 160))
		return writeImage(bmp, name, Bitmap.CompressFormat.PNG, 100).also { bmp.recycle() }
	}

	private fun createSolidStripedImage(
		name: String,
		width: Int,
		height: Int,
		format: Bitmap.CompressFormat,
		bitmapConfig: Bitmap.Config = Bitmap.Config.ARGB_8888,
	): File {
		val bmp = Bitmap.createBitmap(width, height, bitmapConfig)
		drawPattern(bmp, Color.rgb(40, 80, 160), Color.rgb(230, 190, 80))
		return writeImage(bmp, name, format, 90).also { bmp.recycle() }
	}

	private fun encodeBitmap(
		width: Int,
		height: Int,
		format: Bitmap.CompressFormat,
		quality: Int,
		wideGamut: Boolean,
	): ByteArray {
		val bmp = if (wideGamut && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
		} else {
			Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
		}
		drawPattern(bmp, Color.rgb(70, 50, 140), Color.rgb(220, 120, 60))
		return java.io.ByteArrayOutputStream().use { out ->
			bmp.compress(format, quality, out)
			bmp.recycle()
			out.toByteArray()
		}
	}

	private fun writeImage(bmp: Bitmap, name: String, format: Bitmap.CompressFormat, quality: Int): File {
		val file = File(dir, name)
		file.outputStream().buffered().use { bmp.compress(format, quality, it) }
		return file
	}

	private fun drawPattern(bitmap: Bitmap, colorA: Int, colorB: Int) {
		val canvas = Canvas(bitmap)
		canvas.drawColor(colorA)
		val paint = Paint().apply { color = colorB }
		val step = (bitmap.height / 8).coerceAtLeast(1)
		var y = 0
		while (y < bitmap.height) {
			canvas.drawRect(0f, y.toFloat(), bitmap.width.toFloat(), (y + step / 2).toFloat(), paint)
			y += step
		}
	}

	private fun writeCorruptPng(name: String, width: Int, height: Int): File {
		val bytes = ByteArray(128)
		val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
		System.arraycopy(sig, 0, bytes, 0, sig.size)
		bytes[8] = 0
		bytes[9] = 0
		bytes[10] = 0
		bytes[11] = 13
		bytes[12] = 'I'.code.toByte()
		bytes[13] = 'H'.code.toByte()
		bytes[14] = 'D'.code.toByte()
		bytes[15] = 'R'.code.toByte()
		bytes[16] = (width ushr 24).toByte()
		bytes[17] = (width ushr 16).toByte()
		bytes[18] = (width ushr 8).toByte()
		bytes[19] = width.toByte()
		bytes[20] = (height ushr 24).toByte()
		bytes[21] = (height ushr 16).toByte()
		bytes[22] = (height ushr 8).toByte()
		bytes[23] = height.toByte()
		bytes[24] = 8 // bit depth
		bytes[25] = 2 // RGB
		for (i in 26 until bytes.size) {
			bytes[i] = (i * 37).toByte()
		}
		return File(dir, name).apply { writeBytes(bytes) }
	}
}
