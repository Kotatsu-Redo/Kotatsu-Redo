package org.koitharu.kotatsu.reader.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.annotation.VisibleForTesting
import androidx.core.net.toFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.image.BitmapDecoderCompat
import org.koitharu.kotatsu.core.image.JxlSupport
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isLowRamDevice
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.ramAvailable
import org.koitharu.kotatsu.core.util.ext.toByteBuffer
import org.koitharu.kotatsu.core.zip.ZipFilePool
import org.koitharu.kotatsu.reader.ui.FastImageMemoryPolicy
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Strictly bounded, reference-counted memory cache holding up to 2 pre-decoded full page bitmaps
 * (hard cap 48 MB total) so swiping to the next page renders in ~5–15 ms across all image formats
 * (AVIF, WebP, JPEG, PNG, JXL) without holding heavy off-screen SSIV tile pyramids in RAM.
 */
object DecodedPageCache {

	private const val MAX_ENTRIES = 2
	private const val MAX_TOTAL_BYTES = 48L * 1024L * 1024L
	private const val MAX_PREDECODE_PIXELS = 20_000_000L
	private const val RAM_HEADROOM_BYTES = 96L * 1024L * 1024L
	private const val SNIFF_BYTES = 256
	private const val IN_FLIGHT_WAIT_TIMEOUT_MS = 2_000L

	@OptIn(ExperimentalCoroutinesApi::class)
	private val predecodeDispatcher = Dispatchers.IO.limitedParallelism(1)

	private data class Key(
		val uri: String,
		val config: Bitmap.Config,
	)

	internal class Entry(
		val bitmap: Bitmap,
		val byteSize: Long,
	) {
		var refCount: Int = 0
		var evicted: Boolean = false
		var recycled: Boolean = false
	}

	class Lease internal constructor(private val entry: Entry) : AutoCloseable {
		private var closed = false

		val bitmap: Bitmap
			get() = entry.bitmap

		override fun close() {
			if (!closed) {
				closed = true
				release(entry)
			}
		}
	}

	private val lock = Any()
	private val cache = LinkedHashMap<Key, Entry>(MAX_ENTRIES + 1, 0.75f, true)
	private val inFlight = ConcurrentHashMap<Key, CompletableDeferred<Unit>>()
	private var totalBytes: Long = 0L

	fun acquire(uri: Uri, config: Bitmap.Config): Lease? {
		val key = Key(uri.toString(), config)
		synchronized(lock) {
			val entry = cache[key] ?: return null
			if (entry.recycled || entry.bitmap.isRecycled) {
				cache.remove(key)
				totalBytes = (totalBytes - entry.byteSize).coerceAtLeast(0L)
				return null
			}
			entry.refCount++
			return Lease(entry)
		}
	}

	/**
	 * Acquires any cached bitmap for [uri] regardless of [Bitmap.Config], so auxiliary consumers
	 * (such as [org.koitharu.kotatsu.reader.domain.erase.ImageHider]) can reuse an already-decoded
	 * page from RAM instead of decoding the file from disk a second time.
	 */
	fun acquireAny(uri: Uri): Lease? {
		val uriStr = uri.toString()
		synchronized(lock) {
			val it = cache.entries.iterator()
			while (it.hasNext()) {
				val (k, entry) = it.next()
				if (k.uri != uriStr) continue
				if (entry.recycled || entry.bitmap.isRecycled) {
					it.remove()
					totalBytes = (totalBytes - entry.byteSize).coerceAtLeast(0L)
					continue
				}
				entry.refCount++
				return Lease(entry)
			}
			return null
		}
	}

	/**
	 * If a background pre-decode is already in progress for [uri], waits for it so we never decode
	 * the same page twice when the user swipes onto it mid-decode.
	 */
	fun acquireWaitingIfInFlight(uri: Uri, config: Bitmap.Config): Lease? {
		acquire(uri, config)?.let { return it }
		if (Thread.currentThread().isInterrupted) return null
		val key = Key(uri.toString(), config)
		val pending = inFlight[key] ?: return null
		// Brief synchronous wait on the background decode thread (called from SSIV's worker thread)
		try {
			kotlinx.coroutines.runBlocking {
				kotlinx.coroutines.withTimeoutOrNull(IN_FLIGHT_WAIT_TIMEOUT_MS) {
					pending.await()
				}
			}
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			return null
		} catch (_: Throwable) {
			// Best-effort wait; caller will fall back to direct decode
		}
		return acquire(uri, config)
	}

	/**
	 * Transfers sole ownership of a pre-decoded, unleased [Bitmap] directly to the caller (e.g.
	 * non-tiled [org.koitharu.kotatsu.reader.ui.FastImageDecoder]), removing it from the cache
	 * with zero pixel copies and immediately freeing its cache budget.
	 */
	fun take(uri: Uri, config: Bitmap.Config): Bitmap? {
		val key = Key(uri.toString(), config)
		synchronized(lock) {
			val entry = cache[key] ?: return null
			if (entry.recycled || entry.bitmap.isRecycled) {
				cache.remove(key)
				totalBytes = (totalBytes - entry.byteSize).coerceAtLeast(0L)
				return null
			}
			if (entry.refCount != 0) {
				return null
			}
			cache.remove(key)
			totalBytes = (totalBytes - entry.byteSize).coerceAtLeast(0L)
			entry.evicted = true
			return entry.bitmap
		}
	}

	/**
	 * Awaits an in-flight pre-decode for [uri] if one is running, then transfers sole ownership of
	 * the resulting [Bitmap] via [take] so non-tiled loads never decode the same page twice.
	 */
	fun takeWaitingIfInFlight(uri: Uri, config: Bitmap.Config): Bitmap? {
		take(uri, config)?.let { return it }
		if (Thread.currentThread().isInterrupted) return null
		val key = Key(uri.toString(), config)
		val pending = inFlight[key] ?: return null
		try {
			kotlinx.coroutines.runBlocking {
				kotlinx.coroutines.withTimeoutOrNull(IN_FLIGHT_WAIT_TIMEOUT_MS) {
					pending.await()
				}
			}
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			return null
		} catch (_: Throwable) {
			// Best-effort wait; caller will fall back to direct decode
		}
		return take(uri, config)
	}

	/**
	 * Marks [uri] as actively being decoded by a foreground decoder so [predecode] skips it
	 * instead of racing and decoding the same page a second time.
	 */
	internal fun tryBeginForegroundDecode(uri: Uri, config: Bitmap.Config): CompletableDeferred<Unit>? {
		val key = Key(uri.toString(), config)
		val signal = CompletableDeferred<Unit>()
		return if (inFlight.putIfAbsent(key, signal) == null) signal else null
	}

	internal fun endForegroundDecode(uri: Uri, config: Bitmap.Config, signal: CompletableDeferred<Unit>) {
		val key = Key(uri.toString(), config)
		inFlight.remove(key, signal)
		signal.complete(Unit)
	}

	/**
	 * Stores a freshly decoded [bitmap] into the cache if it fits within bounds and returns a
	 * [Lease] to it, or returns `null` if the bitmap exceeds the cache budget (caller owns it).
	 */
	fun putAndAcquire(uri: Uri, config: Bitmap.Config, bitmap: Bitmap): Lease? {
		val bytes = bitmap.allocationByteCount.toLong()
		if (bytes <= 0L || bytes > MAX_TOTAL_BYTES) {
			return null
		}
		val key = Key(uri.toString(), config)
		val toRecycle = ArrayList<Bitmap>()
		val lease: Lease
		synchronized(lock) {
			cache.remove(key)?.let { old ->
				totalBytes = (totalBytes - old.byteSize).coerceAtLeast(0L)
				old.evicted = true
				if (old.refCount == 0 && !old.recycled) {
					old.recycled = true
					toRecycle += old.bitmap
				}
			}
			val entry = Entry(bitmap, bytes)
			entry.refCount = 1
			cache[key] = entry
			totalBytes += bytes
			evictOverflowLocked(protectKey = key, toRecycle = toRecycle)
			lease = Lease(entry)
		}
		toRecycle.forEach { if (!it.isRecycled) it.recycle() }
		return lease
	}

	/**
	 * Pre-decodes [uri] on a single low-priority background thread so the next 1–2 pages are ready
	 * in RAM before the user swipes to them. Safe no-op if already cached, low-RAM, or too large.
	 */
	suspend fun predecode(context: Context, uri: Uri, config: Bitmap.Config) {
		if (!uri.isZipUri() && !uri.isFileUri()) return
		if (!FastImageMemoryPolicy.canPredecode(Build.VERSION.SDK_INT, context.isLowRamDevice())) return
		val key = Key(uri.toString(), config)
		synchronized(lock) {
			if (cache.containsKey(key)) return
		}
		val signal = CompletableDeferred<Unit>()
		if (inFlight.putIfAbsent(key, signal) != null) {
			return
		}
		try {
			withContext(predecodeDispatcher) {
				val prevPriority = Process.getThreadPriority(Process.myTid())
				Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
				try {
					val bitmap = decodeIfWithinBudget(context, uri, config) ?: return@withContext
					val lease = putAndAcquire(uri, config, bitmap)
					if (lease != null) {
						lease.close()
					} else {
						bitmap.recycle()
					}
				} finally {
					Process.setThreadPriority(prevPriority)
				}
			}
		} catch (_: Throwable) {
			// Best-effort pre-decode: the reader decodes normally if anything fails
		} finally {
			inFlight.remove(key, signal)
			signal.complete(Unit)
		}
	}

	fun clear() {
		val toRecycle = ArrayList<Bitmap>()
		synchronized(lock) {
			val it = cache.values.iterator()
			while (it.hasNext()) {
				val entry = it.next()
				entry.evicted = true
				if (entry.refCount == 0 && !entry.recycled) {
					entry.recycled = true
					toRecycle += entry.bitmap
				}
				it.remove()
			}
			totalBytes = 0L
		}
		toRecycle.forEach { if (!it.isRecycled) it.recycle() }
	}

	@VisibleForTesting
	internal fun cachedCount(): Int = synchronized(lock) { cache.size }

	private fun release(entry: Entry) {
		val recycleNow = synchronized(lock) {
			entry.refCount = (entry.refCount - 1).coerceAtLeast(0)
			if (entry.evicted && entry.refCount == 0 && !entry.recycled) {
				entry.recycled = true
				entry.bitmap
			} else {
				null
			}
		}
		if (recycleNow != null && !recycleNow.isRecycled) {
			recycleNow.recycle()
		}
	}

	private fun evictOverflowLocked(protectKey: Key, toRecycle: MutableList<Bitmap>) {
		val it = cache.entries.iterator()
		while (it.hasNext() && (cache.size > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES)) {
			val (k, entry) = it.next()
			if (k == protectKey) continue
			it.remove()
			totalBytes = (totalBytes - entry.byteSize).coerceAtLeast(0L)
			entry.evicted = true
			if (entry.refCount == 0 && !entry.recycled) {
				entry.recycled = true
				toRecycle += entry.bitmap
			}
		}
	}

	private fun decodeIfWithinBudget(context: Context, uri: Uri, config: Bitmap.Config): Bitmap? {
		val header = ByteArray(SNIFF_BYTES)
		val read = openStream(uri)?.use { input ->
			var total = 0
			while (total < header.size) {
				val n = input.read(header, total, header.size - total)
				if (n < 0) break
				total += n
			}
			total
		} ?: return null

		val bytesPerPixel = if (config == Bitmap.Config.RGB_565) 2L else 4L
		return when {
			BitmapDecoderCompat.isAvifHeader(header, read) -> {
				val buffer = readByteBuffer(uri) ?: return null
				val info = org.aomedia.avif.android.AvifDecoder.Info()
				if (!org.aomedia.avif.android.AvifDecoder.getInfo(buffer, buffer.remaining(), info)) return null
				val pixels = info.width.toLong() * info.height.toLong()
				val estimated = pixels * if (info.alphaPresent) 4L else bytesPerPixel
				if (pixels <= 0L || pixels > MAX_PREDECODE_PIXELS || estimated > MAX_TOTAL_BYTES) return null
				if (context.ramAvailable < estimated + RAM_HEADROOM_BYTES) return null
				// libavif (dav1d NEON) is ~2.2x faster than Android MediaCodec platform AVIF
				// and avoids video-DSP IPC spin-up per image; cap to 2 threads for background predecode.
				BitmapDecoderCompat.decodeAvif(buffer, config, maxThreads = 2)
			}

			BitmapDecoderCompat.isJxlHeader(header, read) -> {
				if (!JxlSupport.isAvailable) return null
				val bytes = openStream(uri)?.use { it.readBytes() } ?: return null
				val size = com.awxkee.jxlcoder.JxlCoder.getSize(bytes) ?: return null
				val pixels = size.width.toLong() * size.height.toLong()
				val estimated = pixels * bytesPerPixel
				if (pixels <= 0L || pixels > MAX_PREDECODE_PIXELS || estimated > MAX_TOTAL_BYTES) return null
				if (context.ramAvailable < estimated + RAM_HEADROOM_BYTES) return null
				BitmapDecoderCompat.decodeJxlBytes(bytes, preferredConfig = config)
			}

			BitmapDecoderCompat.isWebpHeader(header, read) || BitmapDecoderCompat.isPngHeader(header, read) -> {
				// WebP & PNG: BitmapRegionDecoder re-decodes scanlines per tile, so single-pass predecode wins
				val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
				if (uri.isFileUri()) {
					BitmapFactory.decodeFile(uri.toFile().absolutePath, bounds)
				} else {
					openStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
				}
				val pixels = bounds.outWidth.toLong() * bounds.outHeight.toLong()
				val estimated = pixels * bytesPerPixel
				if (pixels <= 0L || pixels > MAX_PREDECODE_PIXELS || estimated > MAX_TOTAL_BYTES) return null
				if (context.ramAvailable < estimated + RAM_HEADROOM_BYTES) return null
				val opts = BitmapFactory.Options().apply { inPreferredConfig = config }
				if (uri.isFileUri()) {
					BitmapFactory.decodeFile(uri.toFile().absolutePath, opts)
				} else {
					openStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
				}
			}

			else -> {
				// JPEG already decodes regions in ~50 ms via fast libjpeg-turbo IDCT; leave it to BitmapRegionDecoder
				null
			}
		}
	}

	private fun openStream(uri: Uri): InputStream? = when {
		uri.isZipUri() -> {
			val path = uri.schemeSpecificPart ?: return null
			val entry = uri.fragment ?: return null
			ZipFilePool.openEntryStream(path, entry)
		}

		uri.isFileUri() -> FileInputStream(uri.toFile())
		else -> null
	}

	private fun readByteBuffer(uri: Uri): ByteBuffer? = when {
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
}
