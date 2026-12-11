package org.koitharu.kotatsu.reader.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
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

	private enum class Format { AVIF, WEBP, PNG, JXL, OTHER }

	private val rwLock = ReentrantReadWriteLock(true)
	private val decodeLock = Any()

	@Volatile
	private var recycled = false

	private var delegate: ImageRegionDecoder? = null
	private var regionDecoder: BitmapRegionDecoder? = null

	// Pre-decoded shared lease from DecodedPageCache (if hit)
	private var cachedLease: DecodedPageCache.Lease? = null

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
			rwLock.write { delegate = fallback }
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
					cachedLease = lease
					imageWidth = size.x
					imageHeight = size.y
				}
			}
			return size
		}

		val format = sniffFormat(uri)
		if (format == Format.AVIF || format == Format.WEBP || format == Format.PNG || (format == Format.JXL && JxlSupport.isAvailable)) {
			val probed = probeDimensions(uri, format)
			if (probed != null && probed.size.x > 0 && probed.size.y > 0) {
				if (shouldUseSinglePass(context, format, probed.size.x, probed.size.y)) {
					rwLock.write {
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
			rwLock.write { delegate = pooled }
			return size
		}

		val brd = openRegionDecoder(context, uri)
		val size = Point(brd.width, brd.height)
		rwLock.write {
			regionDecoder = brd
			imageWidth = size.x
			imageHeight = size.y
		}
		return size
	}

	override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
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
			val source = cachedLease?.bitmap ?: ownedFullBitmap
			if (recycled || source == null || source.isRecycled) {
				throw IllegalStateException("Decoder has been recycled")
			}
			sliceTile(source, sRect, sampleSize)
		}
	}

	override fun recycle() {
		rwLock.write {
			recycled = true
			cachedLease?.close()
			cachedLease = null
			delegate?.recycle()
			delegate = null
			regionDecoder?.recycle()
			regionDecoder = null
			ownedFullBitmap?.recycle()
			ownedFullBitmap = null
			pendingAvifBuffer = null
			singleDecodeUri = null
		}
	}

	private fun ensureFullBitmapDecoded() {
		rwLock.read {
			if (recycled || cachedLease != null || ownedFullBitmap != null) return
		}
		synchronized(decodeLock) {
			val uri: Uri
			val format: Format
			val avifBuf: ByteBuffer?
			rwLock.read {
				if (recycled || cachedLease != null || ownedFullBitmap != null) return
				uri = singleDecodeUri ?: return
				format = singleDecodeFormat
				avifBuf = pendingAvifBuffer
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
			val decoded = decodeWholeBitmap(uri, format, bitmapConfig, avifBuf)
			rwLock.write {
				pendingAvifBuffer = null
				if (recycled) {
					decoded.recycle()
				} else {
					ownedFullBitmap = decoded
				}
			}
		}
	}

	private fun sliceTile(source: Bitmap, sRect: Rect, sampleSize: Int): Bitmap {
		val left = sRect.left.coerceIn(0, source.width)
		val top = sRect.top.coerceIn(0, source.height)
		val right = sRect.right.coerceIn(left, source.width)
		val bottom = sRect.bottom.coerceIn(top, source.height)
		val srcW = (right - left).coerceAtLeast(1)
		val srcH = (bottom - top).coerceAtLeast(1)
		val step = sampleSize.coerceAtLeast(1)
		// Fast native row-copy path for full-res sub-tiles (avoids Canvas allocation overhead).
		// Never use Bitmap.createBitmap(source, 0, 0, w, h) on the exact full bounds because Android
		// returns `source` itself without copying, which SSIV would then recycle.
		if (step == 1 && (left > 0 || top > 0 || srcW < source.width || srcH < source.height)) {
			return Bitmap.createBitmap(source, left, top, srcW, srcH)
		}
		val outW = (srcW / step).coerceAtLeast(1)
		val outH = (srcH / step).coerceAtLeast(1)
		val outConfig = source.config ?: bitmapConfig
		val tile = Bitmap.createBitmap(outW, outH, outConfig)
		val canvas = Canvas(tile)
		val src = Rect(left, top, (left + srcW).coerceAtMost(source.width), (top + srcH).coerceAtMost(source.height))
		val dst = Rect(0, 0, outW, outH)
		val paint = if (step > 1) FILTER_PAINT else null
		canvas.drawBitmap(source, src, dst, paint)
		return tile
	}

	private fun shouldUseSinglePass(context: Context, format: Format, width: Int, height: Int): Boolean {
		val pixels = width.toLong() * height.toLong()
		if (pixels <= 0L) return false
		val bytesPerPixel = if (bitmapConfig == Bitmap.Config.RGB_565) 2L else 4L
		val estimatedBytes = pixels * bytesPerPixel
		val isPlatformAvifUnsupported = format == Format.AVIF && maxOf(width, height) > MAX_PLATFORM_AVIF_SIZE
		val maxPixels = when {
			isPlatformAvifUnsupported -> MAX_AVIF_OVERRIDE_PIXELS
			format == Format.JXL -> MAX_AVIF_OVERRIDE_PIXELS
			else -> MAX_SINGLE_DECODE_PIXELS
		}
		if (pixels > maxPixels) return false
		if (context.isLowRamDevice() && !isPlatformAvifUnsupported && format != Format.JXL) {
			return false
		}
		return context.ramAvailable >= estimatedBytes + RAM_HEADROOM_BYTES
	}

	private fun openRegionDecoder(context: Context, uri: Uri): BitmapRegionDecoder {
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

	private fun sniffFormat(uri: Uri): Format {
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

	private data class ProbeResult(val size: Point, val avifBuffer: ByteBuffer? = null)

	private fun probeDimensions(uri: Uri, format: Format): ProbeResult? {
		return try {
			when (format) {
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

				Format.WEBP, Format.PNG, Format.OTHER -> {
					val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
					if (uri.isFileUri()) {
						BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
					} else {
						openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
					}
					if (opts.outWidth > 0 && opts.outHeight > 0) ProbeResult(Point(opts.outWidth, opts.outHeight)) else null
				}
			}
		} catch (_: Throwable) {
			null
		}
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

		/** Covers high-res manga pages (e.g. 3000×4000 = 12 MP) while leaving tall webtoon strips tiled. */
		private const val MAX_SINGLE_DECODE_PIXELS = 12_000_000L

		/** Ceiling when platform decoder cannot decode the format at all (large AVIF / JXL). */
		private const val MAX_AVIF_OVERRIDE_PIXELS = 24_000_000L

		/** Keep at least 64 MB free RAM headroom before opting into single-pass full decode. */
		private const val RAM_HEADROOM_BYTES = 64L * 1024L * 1024L

		private val FILTER_PAINT = Paint(Paint.FILTER_BITMAP_FLAG)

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
					BitmapDecoderCompat.decodeAvif(bytes, config)
				}

				Format.JXL -> {
					val bytes = readBytes(uri) ?: throw FileNotFoundException("Cannot read JXL: $uri")
					BitmapDecoderCompat.decodeJxlBytes(bytes)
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
		val opts = BitmapFactory.Options().apply {
			inPreferredConfig = bitmapConfig
			inSampleSize = sampleSize.coerceAtLeast(1)
		}
		val direct = if (uri.isFileUri()) {
			BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
		} else {
			FastImageRegionDecoder.openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
		}
		if (direct != null) {
			return direct
		}
		val stream = FastImageRegionDecoder.openStream(uri) ?: throw FileNotFoundException("Not found: $uri")
		return stream.use { BitmapDecoderCompat.decode(it, null) }
	}

	class Factory(
		override val bitmapConfig: Bitmap.Config = Bitmap.Config.RGB_565,
	) : DecoderFactory<ImageDecoder> {

		override fun make(): ImageDecoder = FastImageDecoder(bitmapConfig)
	}
}
