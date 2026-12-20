package org.koitharu.kotatsu.reader.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.core.net.toFile
import com.awxkee.jxlcoder.JxlCoder
import com.davemorrissey.labs.subscaleview.decoder.DecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.ImageDecodeException
import com.davemorrissey.labs.subscaleview.decoder.ImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaPooledImageRegionDecoder
import org.aomedia.avif.android.AvifDecoder
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.image.JxlSupport
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isLowRamDevice
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.ramAvailable
import org.koitharu.kotatsu.core.util.ext.toByteBuffer
import org.koitharu.kotatsu.core.zip.ZipFilePool
import org.koitharu.kotatsu.reader.domain.DecodedPageCache
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.locks.ReentrantLock
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Reader-optimized [ImageRegionDecoder] that eliminates CBZ / AVIF / WebP / PNG bottlenecks:
 *
 * 1. Checks [DecodedPageCache] first: if the page was pre-decoded ahead of time (next 1–2 pages),
 *    `init()` returns in <0.1 ms with zero I/O and tiles slice directly from RAM in ~1 ms.
 * 2. Reads `file+zip://` entries through [ZipFilePool] instead of re-opening the CBZ archive on
 *    every page and spawning 4 duplicate decoders in [SkiaPooledImageRegionDecoder].
 * 3. Decodes AVIF (multi-threaded `libavif`), WebP, PNG, and JXL pages in a single native pass
 *    lazily on first tile draw (instead of re-decoding the whole frame per tile in
 *    [BitmapRegionDecoder]), while holding zero pixel RAM for off-screen pages.
 */
class FastImageRegionDecoder(
	private val bitmapConfig: Bitmap.Config = Bitmap.Config.RGB_565,
) : ImageRegionDecoder {

	internal enum class Format { AVIF, WEBP, PNG, JXL, OTHER }

	private val rwLock = ReentrantReadWriteLock(true)
	private val decodeLock = ReentrantLock()

	@Volatile
	private var recycled = false

	private var delegate: ImageRegionDecoder? = null
	private var regionDecoder: BitmapRegionDecoder? = null

	// Pre-decoded shared lease from DecodedPageCache (if hit)
	private var cachedLease: DecodedPageCache.Lease? = null

	// Original URI retained for OOM fallback to streaming BitmapRegionDecoder
	private var sourceUri: Uri? = null

	// Lazy single-pass decode state (allocated only when first tile is requested)
	private var singleDecodeUri: Uri? = null
	private var singleDecodeFormat: Format = Format.OTHER
	private var pendingAvifBuffer: ByteBuffer? = null
	private var ownedFullBitmap: Bitmap? = null
	private var imageWidth: Int = 0
	private var imageHeight: Int = 0

	override val isReady: Boolean
		get() = rwLock.read {
			if (recycled) return@read false
			cachedLease != null ||
				delegate?.isReady == true ||
				(regionDecoder?.isRecycled == false) ||
				(singleDecodeUri != null && imageWidth > 0 && imageHeight > 0)
		}

	override fun init(context: Context, uri: Uri): Point {
		if (!uri.isZipUri() && !uri.isFileUri()) {
			val fallback = SkiaImageRegionDecoder(bitmapConfig)
			val size = fallback.init(context, uri)
			rwLock.write {
				sourceUri = uri
				delegate = fallback
			}
			return size
		}

		// Fast path 0: already pre-decoded in DecodedPageCache (zero I/O, zero ZIP lookup, zero decode)
		DecodedPageCache.acquire(uri, bitmapConfig)?.let { lease ->
			val bmp = lease.bitmap
			val size = Point(bmp.width, bmp.height)
			rwLock.write {
				if (recycled) {
					lease.close()
				} else {
					sourceUri = uri
					cachedLease = lease
					imageWidth = size.x
					imageHeight = size.y
				}
			}
			return size
		}

		val sniff = sniffHeader(uri)
		val format = sniff.format
		if (format == Format.AVIF || format == Format.WEBP || format == Format.PNG || (format == Format.JXL && JxlSupport.isAvailable)) {
			val probed = probeDimensions(uri, sniff)
			if (probed != null && probed.size.x > 0 && probed.size.y > 0) {
				if (shouldUseSinglePass(context, format, probed.size.x, probed.size.y)) {
					rwLock.write {
						sourceUri = uri
						singleDecodeUri = uri
						singleDecodeFormat = format
						pendingAvifBuffer = probed.avifBuffer
						imageWidth = probed.size.x
						imageHeight = probed.size.y
					}
					return probed.size
				}
			}
		}

		// Streaming BitmapRegionDecoder path (JPEG, oversized tall webtoon strips, or low-RAM devices)
		if (uri.isFileUri() && format == Format.OTHER && !context.isLowRamDevice()) {
			val pooled = SkiaPooledImageRegionDecoder(bitmapConfig)
			val size = pooled.init(context, uri)
			rwLock.write {
				sourceUri = uri
				delegate = pooled
			}
			return size
		}

		val brd = openRegionDecoder(uri)
		val size = Point(brd.width, brd.height)
		rwLock.write {
			sourceUri = uri
			regionDecoder = brd
			imageWidth = size.x
			imageHeight = size.y
		}
		return size
	}

	override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
		return try {
			decodeRegionInternal(sRect, sampleSize)
		} catch (oom: OutOfMemoryError) {
			recoverDecodeRegionFromOom(sRect, sampleSize, oom)
		}
	}

	private fun decodeRegionInternal(sRect: Rect, sampleSize: Int): Bitmap {
		rwLock.read {
			if (recycled) {
				throw IllegalStateException("Decoder has been recycled")
			}
			cachedLease?.let { lease ->
				return sliceTile(lease.bitmap, sRect, sampleSize)
			}
			delegate?.let { return it.decodeRegion(sRect, sampleSize) }
			regionDecoder?.let { brd ->
				if (brd.isRecycled) {
					throw IllegalStateException("BitmapRegionDecoder has been recycled")
				}
				val options = BitmapFactory.Options().apply {
					inSampleSize = sampleSize
					inPreferredConfig = bitmapConfig
				}
				return brd.decodeRegion(sRect, options)
					?: throw RuntimeException("Skia image decoder returned null bitmap")
			}
		}

		// Single-pass decode path: reuse in-flight predecode or decode ONCE lazily
		ensureFullBitmapDecoded()
		return rwLock.read {
			if (recycled) {
				throw IllegalStateException("Decoder has been recycled")
			}
			regionDecoder?.let { brd ->
				if (brd.isRecycled) {
					throw IllegalStateException("BitmapRegionDecoder has been recycled")
				}
				val options = BitmapFactory.Options().apply {
					inSampleSize = sampleSize
					inPreferredConfig = bitmapConfig
				}
				return brd.decodeRegion(sRect, options)
					?: throw RuntimeException("Skia image decoder returned null bitmap")
			}
			val source = cachedLease?.bitmap ?: ownedFullBitmap
			if (source == null || source.isRecycled) {
				throw IllegalStateException("Decoder has been recycled")
			}
			sliceTile(source, sRect, sampleSize)
		}
	}

	private fun recoverDecodeRegionFromOom(sRect: Rect, sampleSize: Int, oom: OutOfMemoryError): Bitmap {
		DecodedPageCache.clear()
		val uri: Uri?
		val fmt: Format
		val hasExistingBrd: Boolean
		val hasDelegate: Boolean
		val isRecycledNow: Boolean
		rwLock.read {
			uri = sourceUri
			fmt = singleDecodeFormat
			hasExistingBrd = regionDecoder != null
			hasDelegate = delegate != null
			isRecycledNow = recycled
		}
		if (isRecycledNow) {
			throw IllegalStateException("Decoder has been recycled")
		}
		try {
			if (!hasExistingBrd && !hasDelegate && uri != null) {
				val effectiveFormat = if (fmt == Format.OTHER) sniffFormatFast(uri) else fmt
				if (effectiveFormat != Format.AVIF && effectiveFormat != Format.JXL) {
					val leaseToClose: DecodedPageCache.Lease?
					val bitmapToRecycle: Bitmap?
					rwLock.write {
						leaseToClose = cachedLease
						cachedLease = null
						bitmapToRecycle = ownedFullBitmap
						ownedFullBitmap = null
						pendingAvifBuffer = null
						singleDecodeUri = null
					}
					leaseToClose?.close()
					bitmapToRecycle?.recycle()
					val brd = openRegionDecoder(uri)
					rwLock.write {
						if (recycled) {
							brd.recycle()
							throw IllegalStateException("Decoder has been recycled")
						}
						regionDecoder = brd
					}
					return rwLock.read {
						if (recycled || brd.isRecycled) {
							throw IllegalStateException("Decoder has been recycled")
						}
						val options = BitmapFactory.Options().apply {
							inSampleSize = sampleSize
							inPreferredConfig = Bitmap.Config.RGB_565
						}
						brd.decodeRegion(sRect, options)
							?: throw RuntimeException("Skia image decoder returned null bitmap")
					}
				}
			}
			return rwLock.read {
				if (recycled) {
					throw IllegalStateException("Decoder has been recycled")
				}
				regionDecoder?.let { brd ->
					if (brd.isRecycled) {
						throw IllegalStateException("BitmapRegionDecoder has been recycled")
					}
					val options = BitmapFactory.Options().apply {
						inSampleSize = sampleSize
						inPreferredConfig = Bitmap.Config.RGB_565
					}
					return brd.decodeRegion(sRect, options)
						?: throw RuntimeException("Skia image decoder returned null bitmap")
				}
				(cachedLease?.bitmap ?: ownedFullBitmap)?.takeIf { !it.isRecycled }?.let { src ->
					return sliceTile(src, sRect, sampleSize, forceRgb565 = true)
				}
				delegate?.let {
					return it.decodeRegion(sRect, sampleSize)
				}
				throw oom
			}
		} catch (_: OutOfMemoryError) {
			throw oom
		}
	}

	override fun recycle() {
		val leaseToClose: DecodedPageCache.Lease?
		val delegateToRecycle: ImageRegionDecoder?
		val regionToRecycle: BitmapRegionDecoder?
		val bitmapToRecycle: Bitmap?
		recycled = true
		rwLock.write {
			leaseToClose = cachedLease
			cachedLease = null
			delegateToRecycle = delegate
			delegate = null
			regionToRecycle = regionDecoder
			regionDecoder = null
			bitmapToRecycle = ownedFullBitmap
			ownedFullBitmap = null
			pendingAvifBuffer = null
			singleDecodeUri = null
			sourceUri = null
		}
		leaseToClose?.close()
		bitmapToRecycle?.recycle()
		if (delegateToRecycle != null || regionToRecycle != null) {
			recycleExecutor.execute {
				runCatching { delegateToRecycle?.recycle() }
				runCatching { regionToRecycle?.recycle() }
			}
		}
	}

	private fun ensureFullBitmapDecoded() {
		rwLock.read {
			if (recycled || cachedLease != null || ownedFullBitmap != null || regionDecoder != null) return
		}
		decodeLock.lockInterruptibly()
		try {
			val uri: Uri
			val format: Format
			val avifBuf: ByteBuffer?
			rwLock.read {
				if (recycled || cachedLease != null || ownedFullBitmap != null || regionDecoder != null) return
				uri = singleDecodeUri ?: return
				format = singleDecodeFormat
				avifBuf = pendingAvifBuffer
			}
			if (Thread.currentThread().isInterrupted) {
				throw InterruptedException()
			}
			// Check if background pre-decode finished or is in-flight right now
			DecodedPageCache.acquireWaitingIfInFlight(uri, bitmapConfig)?.let { lease ->
				rwLock.write {
					pendingAvifBuffer = null
					if (recycled) {
						lease.close()
					} else {
						cachedLease = lease
					}
				}
				return
			}
			if (recycled) return
			if (Thread.currentThread().isInterrupted) {
				throw InterruptedException()
			}
			val decoded = run {
				fullDecodeSemaphore.acquire()
				try {
					if (recycled) return
					if (Thread.currentThread().isInterrupted) {
						throw InterruptedException()
					}
					val claim = DecodedPageCache.tryBeginForegroundDecode(uri, bitmapConfig)
					try {
						decodeWholeBitmap(uri, format, bitmapConfig, avifBuf)
					} catch (error: Throwable) {
						val canFallback = (error is OutOfMemoryError || error is IOException) &&
							!recycled &&
							!Thread.currentThread().isInterrupted &&
							format != Format.AVIF &&
							format != Format.JXL
						if (canFallback) {
							try {
								val brd = openRegionDecoder(uri)
								rwLock.write {
									pendingAvifBuffer = null
									if (recycled) {
										brd.recycle()
									} else {
										regionDecoder = brd
										singleDecodeUri = null
									}
								}
								return
							} catch (_: Throwable) {
								throw error
							}
						}
						throw error
					} finally {
						if (claim != null) {
							DecodedPageCache.endForegroundDecode(uri, bitmapConfig, claim)
						}
					}
				} finally {
					fullDecodeSemaphore.release()
				}
			}
			rwLock.write {
				pendingAvifBuffer = null
				if (recycled) {
					decoded.recycle()
				} else {
					ownedFullBitmap = decoded
				}
			}
		} finally {
			decodeLock.unlock()
		}
	}

	private fun sliceTile(source: Bitmap, sRect: Rect, sampleSize: Int, forceRgb565: Boolean = false): Bitmap {
		val left = sRect.left.coerceIn(0, source.width)
		val top = sRect.top.coerceIn(0, source.height)
		val right = sRect.right.coerceIn(left, source.width)
		val bottom = sRect.bottom.coerceIn(top, source.height)
		val srcW = (right - left).coerceAtLeast(1)
		val srcH = (bottom - top).coerceAtLeast(1)
		val step = sampleSize.coerceAtLeast(1)
		val outW = (srcW / step).coerceAtLeast(1)
		val outH = (srcH / step).coerceAtLeast(1)
		val outConfig = when {
			forceRgb565 -> Bitmap.Config.RGB_565
			bitmapConfig == Bitmap.Config.RGB_565 && !source.hasAlpha() -> Bitmap.Config.RGB_565
			else -> source.config ?: bitmapConfig
		}
		val tile = createTileBitmap(outW, outH, outConfig, source)
		val canvas = Canvas(tile)
		val src = Rect(left, top, (left + srcW).coerceAtMost(source.width), (top + srcH).coerceAtMost(source.height))
		val dst = Rect(0, 0, outW, outH)
		val paint = if (step > 1) FILTER_PAINT else COPY_PAINT
		canvas.drawBitmap(source, src, dst, paint)
		return tile
	}

	private fun createTileBitmap(width: Int, height: Int, config: Bitmap.Config, source: Bitmap): Bitmap {
		// Match source color space & alpha so Skia uses its direct row-blit/memcpy path
		// instead of running a software color-space conversion or alpha-blend pipeline.
		// Guard against non-RGB/LUT ICC profiles and non-sRGB RGB_565 which throw IllegalArgumentException.
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && config != Bitmap.Config.HARDWARE) {
			val cs = source.colorSpace
			if (cs is android.graphics.ColorSpace.Rgb &&
				cs.transferParameters != null &&
				(config != Bitmap.Config.RGB_565 || cs.isSrgb)
			) {
				try {
					return Bitmap.createBitmap(width, height, config, source.hasAlpha(), cs)
				} catch (_: IllegalArgumentException) {
					// Fall through to default sRGB bitmap
				}
			}
		}
		return Bitmap.createBitmap(width, height, config)
	}

	private fun shouldUseSinglePass(context: Context, format: Format, width: Int, height: Int): Boolean {
		val pixels = width.toLong() * height.toLong()
		val bytesPerPixel = if (bitmapConfig == Bitmap.Config.RGB_565) 2L else 4L
		val estimatedBytes = pixels * bytesPerPixel
		val isPlatformAvifUnsupported = format == Format.AVIF && maxOf(width, height) > MAX_PLATFORM_AVIF_SIZE
		val maxPixels = when {
			isPlatformAvifUnsupported -> MAX_AVIF_OVERRIDE_PIXELS
			format == Format.JXL -> MAX_AVIF_OVERRIDE_PIXELS
			else -> MAX_SINGLE_DECODE_PIXELS
		}
		return FastImageMemoryPolicy.canUseSinglePass(
			sdkInt = Build.VERSION.SDK_INT,
			isLowRam = context.isLowRamDevice(),
			isPlatformAvifUnsupported = isPlatformAvifUnsupported,
			isJxl = format == Format.JXL,
			pixels = pixels,
			estimatedBytes = estimatedBytes,
			maxPixels = maxPixels,
			maxBytes = MAX_SINGLE_DECODE_BYTES,
			ramAvailableBytes = context.ramAvailable,
			ramHeadroomBytes = RAM_HEADROOM_BYTES,
			javaHeapFreeBytes = FastImageMemoryPolicy.javaHeapFreeBytes(),
		)
	}

	private fun openRegionDecoder(uri: Uri): BitmapRegionDecoder {
		try {
			val brd = when {
				uri.isFileUri() -> {
					val path = uri.toFile().absolutePath
					if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
						BitmapRegionDecoder.newInstance(path)
					} else {
						@Suppress("DEPRECATION")
						BitmapRegionDecoder.newInstance(path, false)
					}
				}

				uri.isZipUri() -> {
					val stream = openStream(uri)
						?: throw FileNotFoundException("Zip entry not found: $uri")
					stream.use { input ->
						if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
							BitmapRegionDecoder.newInstance(input)
						} else {
							@Suppress("DEPRECATION")
							BitmapRegionDecoder.newInstance(input, false)
						}
					}
				}

				else -> throw IOException("Unsupported uri: $uri")
			}
			return brd ?: throw ImageDecodeException(uri.toString(), null)
		} catch (e: IOException) {
			if (e.message == "Image format not supported") {
				throw ImageDecodeException(uri.toString(), null)
			}
			throw e
		}
	}

	private data class SniffResult(val format: Format, val header: ByteArray, val length: Int)

	private fun sniffHeader(uri: Uri): SniffResult {
		val header = ByteArray(SNIFF_HEADER_BYTES)
		val read = openStream(uri)?.use { input ->
			var total = 0
			while (total < header.size) {
				val n = input.read(header, total, header.size - total)
				if (n < 0) break
				total += n
			}
			total
		} ?: return SniffResult(Format.OTHER, header, 0)
		val format = when {
			BitmapDecoderCompat.isAvifHeader(header, read) -> Format.AVIF
			BitmapDecoderCompat.isWebpHeader(header, read) -> Format.WEBP
			BitmapDecoderCompat.isPngHeader(header, read) -> Format.PNG
			BitmapDecoderCompat.isJxlHeader(header, read) -> Format.JXL
			else -> Format.OTHER
		}
		return SniffResult(format, header, read)
	}

	private data class ProbeResult(val size: Point, val avifBuffer: ByteBuffer? = null)

	private fun probeDimensions(uri: Uri, sniff: SniffResult): ProbeResult? {
		return try {
			when (sniff.format) {
				Format.AVIF -> {
					val bytes = readByteBuffer(uri) ?: return null
					val info = AvifDecoder.Info()
					if (AvifDecoder.getInfo(bytes, bytes.remaining(), info)) {
						// Retain the compact compressed AVIF buffer (~50–400 KB) so first decode skips a 2nd read
						val keepBuf = if (bytes.remaining() <= MAX_RETAINED_AVIF_BYTES) bytes else null
						ProbeResult(Point(info.width, info.height), keepBuf)
					} else {
						null
					}
				}

				Format.JXL -> {
					val bytes = readBytes(uri) ?: return null
					val size = JxlCoder.getSize(bytes) ?: return null
					ProbeResult(Point(size.width, size.height))
				}

				Format.PNG -> {
					parsePngDimensions(sniff.header, sniff.length)?.let { return ProbeResult(it) }
					probeBitmapFactoryBounds(uri)
				}

				Format.WEBP -> {
					parseWebpDimensions(sniff.header, sniff.length)?.let { return ProbeResult(it) }
					probeBitmapFactoryBounds(uri)
				}

				Format.OTHER -> probeBitmapFactoryBounds(uri)
			}
		} catch (_: Throwable) {
			null
		}
	}

	private fun probeBitmapFactoryBounds(uri: Uri): ProbeResult? {
		val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
		if (uri.isFileUri()) {
			BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
		} else {
			openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
		}
		return if (opts.outWidth > 0 && opts.outHeight > 0) ProbeResult(Point(opts.outWidth, opts.outHeight)) else null
	}

	class Factory(
		override val bitmapConfig: Bitmap.Config = Bitmap.Config.RGB_565,
	) : DecoderFactory<ImageRegionDecoder> {

		override fun make(): ImageRegionDecoder = FastImageRegionDecoder(bitmapConfig)
	}

	companion object {
		private const val SNIFF_HEADER_BYTES = 256
		private const val MAX_RETAINED_AVIF_BYTES = 2 * 1024 * 1024

		/** Matches Android platform AV1 video-frame decoder ceiling. */
		private const val MAX_PLATFORM_AVIF_SIZE = 4096

		/** Covers standard manga pages and typical 1100×14000 (~15 MP) WebP/PNG webtoon strips in RGB_565. */
		private const val MAX_SINGLE_DECODE_PIXELS = 20_000_000L

		/** Hard decoded byte cap for single-pass WebP/PNG so ARGB_8888 stays <=11 MP while RGB_565 covers up to 20 MP. */
		private const val MAX_SINGLE_DECODE_BYTES = 44L * 1024L * 1024L

		/** Limits concurrent full-page single-pass decodes across Webtoon holders to avoid OOM spikes. */
		private val fullDecodeSemaphore = Semaphore(2)

		/** Offloads native/pooled decoder teardown off the main thread to avoid recycle() ANRs. */
		private val recycleExecutor = Executors.newSingleThreadExecutor { runnable ->
			Thread(runnable, "FastDecoderRecycle").apply { isDaemon = true }
		}

		/** Ceiling when platform decoder cannot decode the format at all (large AVIF / JXL). */
		private const val MAX_AVIF_OVERRIDE_PIXELS = 24_000_000L

		/** Keep at least 64 MB free RAM headroom before opting into single-pass full decode. */
		private const val RAM_HEADROOM_BYTES = 64L * 1024L * 1024L

		private val FILTER_PAINT = Paint(Paint.FILTER_BITMAP_FLAG).apply {
			xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
			isDither = false
		}

		private val COPY_PAINT = Paint().apply {
			xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
			isFilterBitmap = false
			isDither = false
			isAntiAlias = false
		}

		internal fun openStream(uri: Uri): InputStream? = when {
			uri.isZipUri() -> {
				val path = uri.schemeSpecificPart ?: return null
				val entry = uri.fragment ?: return null
				ZipFilePool.openEntryStream(path, entry)
			}

			uri.isFileUri() -> FileInputStream(uri.toFile())
			else -> null
		}

		internal fun readByteBuffer(uri: Uri): ByteBuffer? = when {
			uri.isZipUri() -> {
				val path = uri.schemeSpecificPart ?: return null
				val entryName = uri.fragment ?: return null
				ZipFilePool.withZip(path) { zip ->
					val entry = zip.getEntry(entryName) ?: return@withZip null
					zip.getInputStream(entry).use { it.toByteBuffer() }
				}
			}

			uri.isFileUri() -> FileInputStream(uri.toFile()).use { it.toByteBuffer() }
			else -> null
		}

		internal fun readBytes(uri: Uri): ByteArray? = openStream(uri)?.use { it.readBytes() }

		internal fun sniffFormatFast(uri: Uri): Format {
			val header = ByteArray(SNIFF_HEADER_BYTES)
			val read = openStream(uri)?.use { input ->
				var total = 0
				while (total < header.size) {
					val n = input.read(header, total, header.size - total)
					if (n < 0) break
					total += n
				}
				total
			} ?: return Format.OTHER
			return when {
				BitmapDecoderCompat.isAvifHeader(header, read) -> Format.AVIF
				BitmapDecoderCompat.isWebpHeader(header, read) -> Format.WEBP
				BitmapDecoderCompat.isPngHeader(header, read) -> Format.PNG
				BitmapDecoderCompat.isJxlHeader(header, read) -> Format.JXL
				else -> Format.OTHER
			}
		}

		private fun parsePngDimensions(header: ByteArray, length: Int): Point? =
			FastImageHeaderParser.parsePngDimensionsRaw(header, length)?.let { (w, h) -> Point(w, h) }

		private fun parseWebpDimensions(header: ByteArray, length: Int): Point? =
			FastImageHeaderParser.parseWebpDimensionsRaw(header, length)?.let { (w, h) -> Point(w, h) }

		private fun decodeWholeBitmap(
			uri: Uri,
			format: Format,
			config: Bitmap.Config,
			cachedAvifBuffer: ByteBuffer?,
		): Bitmap {
			return when (format) {
				Format.AVIF -> {
					val bytes = cachedAvifBuffer ?: readByteBuffer(uri)
						?: throw FileNotFoundException("Cannot read AVIF: $uri")
					BitmapDecoderCompat.decodeAvif(bytes, config, maxThreads = 3)
				}

				Format.JXL -> {
					val bytes = readBytes(uri) ?: throw FileNotFoundException("Cannot read JXL: $uri")
					BitmapDecoderCompat.decodeJxlBytes(bytes, preferredConfig = config)
				}

				Format.WEBP, Format.PNG, Format.OTHER -> {
					val opts = BitmapFactory.Options().apply {
						inPreferredConfig = config
					}
					val decoded = if (uri.isFileUri()) {
						BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
					} else {
						openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
					}
					decoded ?: throw IOException("Failed to decode image: $uri")
				}
			}
		}
	}
}

internal object FastImageMemoryPolicy {
	private const val JAVA_HEAP_HEADROOM_BYTES = 24L * 1024L * 1024L

	fun canUseSinglePass(
		sdkInt: Int,
		isLowRam: Boolean,
		isPlatformAvifUnsupported: Boolean,
		isJxl: Boolean,
		pixels: Long,
		estimatedBytes: Long,
		maxPixels: Long,
		maxBytes: Long,
		ramAvailableBytes: Long,
		ramHeadroomBytes: Long,
		javaHeapFreeBytes: Long,
	): Boolean {
		if (pixels <= 0L || pixels > maxPixels) return false
		val mustSinglePass = isPlatformAvifUnsupported || isJxl
		if (!mustSinglePass) {
			if (estimatedBytes > maxBytes) return false
			if (isLowRam) return false
			// On Android < 8.0 (API < 26), Bitmap pixel buffers live on the tiny Java heap (~128-192 MB).
			// Stream WebP/PNG via BitmapRegionDecoder instead of holding a full page + tile bitmaps in Java heap.
			if (sdkInt < 26) return false
		}
		if (ramAvailableBytes < estimatedBytes + ramHeadroomBytes) return false
		if (sdkInt < 26) {
			val requiredHeap = estimatedBytes * 2L + JAVA_HEAP_HEADROOM_BYTES
			if (javaHeapFreeBytes < requiredHeap) return false
		}
		return true
	}

	fun canPredecode(
		sdkInt: Int,
		isLowRam: Boolean,
	): Boolean = sdkInt >= 26 && !isLowRam

	fun javaHeapFreeBytes(runtime: Runtime = Runtime.getRuntime()): Long {
		val used = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
		return (runtime.maxMemory() - used).coerceAtLeast(0L)
	}
}

internal object FastImageHeaderParser {

	fun parsePngDimensionsRaw(header: ByteArray, length: Int): Pair<Int, Int>? {
		if (length < 24) return null
		if (header[12] != 'I'.code.toByte() || header[13] != 'H'.code.toByte() ||
			header[14] != 'D'.code.toByte() || header[15] != 'R'.code.toByte()
		) {
			return null
		}
		val w = ((header[16].toInt() and 0xFF) shl 24) or
			((header[17].toInt() and 0xFF) shl 16) or
			((header[18].toInt() and 0xFF) shl 8) or
			(header[19].toInt() and 0xFF)
		val h = ((header[20].toInt() and 0xFF) shl 24) or
			((header[21].toInt() and 0xFF) shl 16) or
			((header[22].toInt() and 0xFF) shl 8) or
			(header[23].toInt() and 0xFF)
		return if (w > 0 && h > 0) w to h else null
	}

	fun parseWebpDimensionsRaw(header: ByteArray, length: Int): Pair<Int, Int>? {
		if (length < 30) return null
		val c0 = header[12].toInt().toChar()
		val c1 = header[13].toInt().toChar()
		val c2 = header[14].toInt().toChar()
		val c3 = header[15].toInt().toChar()
		if (c0 != 'V' || c1 != 'P' || c2 != '8') return null
		return when (c3) {
			'X' -> {
				val w = 1 + ((header[24].toInt() and 0xFF) or
					((header[25].toInt() and 0xFF) shl 8) or
					((header[26].toInt() and 0xFF) shl 16))
				val h = 1 + ((header[27].toInt() and 0xFF) or
					((header[28].toInt() and 0xFF) shl 8) or
					((header[29].toInt() and 0xFF) shl 16))
				if (w > 0 && h > 0) w to h else null
			}

			' ' -> {
				// Lossy VP8 keyframe: 3-byte frame tag at 20..22, sync code 9D 01 2A at 23..25
				if (header[23] != 0x9D.toByte() || header[24] != 0x01.toByte() || header[25] != 0x2A.toByte()) {
					return null
				}
				val w = ((header[26].toInt() and 0xFF) or ((header[27].toInt() and 0x3F) shl 8))
				val h = ((header[28].toInt() and 0xFF) or ((header[29].toInt() and 0x3F) shl 8))
				if (w > 0 && h > 0) w to h else null
			}

			'L' -> {
				// Lossless VP8L: signature 0x2F at byte 20, packed 14-bit w-1 & h-1 at bytes 21..24
				if (header[20] != 0x2F.toByte()) return null
				val b0 = header[21].toInt() and 0xFF
				val b1 = header[22].toInt() and 0xFF
				val b2 = header[23].toInt() and 0xFF
				val b3 = header[24].toInt() and 0xFF
				val w = 1 + (b0 or ((b1 and 0x3F) shl 8))
				val h = 1 + (((b1 and 0xC0) shr 6) or (b2 shl 2) or ((b3 and 0x0F) shl 10))
				if (w > 0 && h > 0) w to h else null
			}

			else -> null
		}
	}
}

/**
 * Non-tiled [ImageDecoder] partner for [FastImageRegionDecoder], backed by [ZipFilePool] and
 * [BitmapDecoderCompat] so `file+zip://` and AVIF/JXL non-tiled loads also reuse cached ZIP handles.
 */
class FastImageDecoder(
	private val bitmapConfig: Bitmap.Config = Bitmap.Config.RGB_565,
) : ImageDecoder {

	override fun decode(context: Context, uri: Uri, sampleSize: Int): Bitmap {
		if (!uri.isZipUri() && !uri.isFileUri()) {
			return SkiaImageDecoder(bitmapConfig).decode(context, uri, sampleSize)
		}
		if (sampleSize <= 1) {
			DecodedPageCache.takeWaitingIfInFlight(uri, bitmapConfig)?.let { return it }
			if (Thread.currentThread().isInterrupted) {
				throw InterruptedException()
			}
		}
		val claim = if (sampleSize <= 1) {
			DecodedPageCache.tryBeginForegroundDecode(uri, bitmapConfig)
		} else {
			null
		}
		try {
			// Sniff AVIF & JXL upfront so BitmapFactory does not stall on MediaCodec AVIF (~1s) or fail on JXL.
			when (FastImageRegionDecoder.sniffFormatFast(uri)) {
				FastImageRegionDecoder.Format.AVIF -> {
					val bytes = FastImageRegionDecoder.readByteBuffer(uri)
						?: throw FileNotFoundException("Cannot read AVIF: $uri")
					return BitmapDecoderCompat.decodeAvif(bytes, bitmapConfig, maxThreads = 3)
				}

				FastImageRegionDecoder.Format.JXL -> {
					val bytes = FastImageRegionDecoder.readBytes(uri)
						?: throw FileNotFoundException("Cannot read JXL: $uri")
					return BitmapDecoderCompat.decodeJxlBytes(bytes, preferredConfig = bitmapConfig)
				}

				else -> Unit
			}
			val opts = BitmapFactory.Options().apply {
				inPreferredConfig = bitmapConfig
				inSampleSize = sampleSize.coerceAtLeast(1)
			}
			val direct = try {
				if (uri.isFileUri()) {
					BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
				} else {
					FastImageRegionDecoder.openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
				}
			} catch (_: OutOfMemoryError) {
				DecodedPageCache.clear()
				val retryOpts = BitmapFactory.Options().apply {
					inPreferredConfig = Bitmap.Config.RGB_565
					inSampleSize = sampleSize.coerceAtLeast(1) * 2
				}
				if (uri.isFileUri()) {
					BitmapFactory.decodeFile(uri.toFile().absolutePath, retryOpts)
				} else {
					FastImageRegionDecoder.openStream(uri)?.use { BitmapFactory.decodeStream(it, null, retryOpts) }
				}
			}
			if (direct != null) {
				return direct
			}
			val stream = FastImageRegionDecoder.openStream(uri) ?: throw FileNotFoundException("Not found: $uri")
			return stream.use { BitmapDecoderCompat.decode(it, null, preferredConfig = bitmapConfig) }
		} finally {
			if (claim != null) {
				DecodedPageCache.endForegroundDecode(uri, bitmapConfig, claim)
			}
		}
	}

	class Factory(
		override val bitmapConfig: Bitmap.Config = Bitmap.Config.RGB_565,
	) : DecoderFactory<ImageDecoder> {

		override fun make(): ImageDecoder = FastImageDecoder(bitmapConfig)
	}
}
