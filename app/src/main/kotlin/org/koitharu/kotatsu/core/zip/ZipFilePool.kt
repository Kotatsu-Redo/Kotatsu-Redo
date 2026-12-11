package org.koitharu.kotatsu.core.zip

import androidx.annotation.VisibleForTesting
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Bounded, reference-counted LRU cache of open [ZipFile] handles.
 *
 * Reading a CBZ page hits the same archive repeatedly (validity check, animation sniff, dimension
 * probe, region/image decode). Keeping the most recently used archives open eliminates repeated
 * central-directory parsing while guaranteeing handles evicted from the LRU are closed only after
 * all active readers finish.
 */
object ZipFilePool {

	private const val MAX_OPEN_FILES = 4

	@PublishedApi
	internal data class CacheKey(
		val path: String,
		val lastModified: Long,
		val length: Long,
	)

	@PublishedApi
	internal class PooledZip(
		val key: CacheKey,
		val zip: ZipFile,
	) {
		var refCount: Int = 0
		var evicted: Boolean = false
		var closed: Boolean = false
	}

	private val lock = Any()
	private val entries = LinkedHashMap<String, PooledZip>(MAX_OPEN_FILES + 1, 0.75f, true)

	@Throws(IOException::class)
	inline fun <T> withZip(path: String, block: (ZipFile) -> T): T {
		val lease = acquire(path)
		try {
			return block(lease.zip)
		} finally {
			lease.close()
		}
	}

	/**
	 * Opens an [InputStream] for [entryName] inside the archive at [path], or returns `null` if the
	 * archive or entry does not exist. Closing the returned stream releases the pool lease without
	 * closing the shared [ZipFile].
	 */
	@Throws(IOException::class)
	fun openEntryStream(path: String, entryName: String): InputStream? {
		val lease = try {
			acquire(path)
		} catch (_: IOException) {
			return null
		}
		val entry = lease.zip.getEntry(entryName)
		if (entry == null) {
			lease.close()
			return null
		}
		val rawStream = try {
			lease.zip.getInputStream(entry)
		} catch (e: Throwable) {
			lease.close()
			throw e
		}
		return LeasedInputStream(rawStream, lease)
	}

	/**
	 * Returns the uncompressed byte size of [entryName] in [path], or `-1L` if the archive or entry
	 * does not exist or cannot be opened.
	 */
	fun entrySize(path: String, entryName: String): Long {
		val file = File(path)
		if (!file.isFile) {
			return -1L
		}
		return try {
			withZip(path) { zip ->
				zip.getEntry(entryName)?.size ?: -1L
			}
		} catch (_: IOException) {
			-1L
		}
	}

	fun evict(path: String) {
		val toClose = synchronized(lock) {
			val existing = entries.remove(path) ?: return
			existing.evicted = true
			if (existing.refCount == 0 && !existing.closed) {
				existing.closed = true
				existing.zip
			} else {
				null
			}
		}
		toClose?.closeQuietly()
	}

	fun clear() {
		val toClose = ArrayList<ZipFile>()
		synchronized(lock) {
			val it = entries.values.iterator()
			while (it.hasNext()) {
				val pooled = it.next()
				pooled.evicted = true
				if (pooled.refCount == 0 && !pooled.closed) {
					pooled.closed = true
					toClose += pooled.zip
				}
				it.remove()
			}
		}
		toClose.forEach { it.closeQuietly() }
	}

	@VisibleForTesting
	internal fun cachedCount(): Int = synchronized(lock) { entries.size }

	@PublishedApi
	internal fun acquire(path: String): Lease {
		val file = File(path)
		val key = CacheKey(
			path = path,
			lastModified = file.lastModified(),
			length = file.length(),
		)
		var staleToClose: ZipFile? = null
		synchronized(lock) {
			val existing = entries[path]
			if (existing != null && existing.key == key && !existing.closed) {
				existing.refCount++
				return Lease(existing)
			}
			if (existing != null) {
				entries.remove(path)
				existing.evicted = true
				if (existing.refCount == 0 && !existing.closed) {
					existing.closed = true
					staleToClose = existing.zip
				}
			}
		}
		staleToClose?.closeQuietly()

		val opened = ZipFile(file)
		val evictedToClose = ArrayList<ZipFile>()
		val leased: PooledZip
		synchronized(lock) {
			// Another thread may have populated the cache while we opened the archive
			val race = entries[path]
			if (race != null && race.key == key && !race.closed) {
				race.refCount++
				leased = race
				evictedToClose += opened
			} else {
				if (race != null) {
					entries.remove(path)
					race.evicted = true
					if (race.refCount == 0 && !race.closed) {
						race.closed = true
						evictedToClose += race.zip
					}
				}
				val created = PooledZip(key, opened)
				created.refCount = 1
				entries[path] = created
				leased = created
				while (entries.size > MAX_OPEN_FILES) {
					val eldestKey = entries.entries.first().key
					if (eldestKey == path) break
					val eldest = entries.remove(eldestKey) ?: break
					eldest.evicted = true
					if (eldest.refCount == 0 && !eldest.closed) {
						eldest.closed = true
						evictedToClose += eldest.zip
					}
				}
			}
		}
		evictedToClose.forEach { it.closeQuietly() }
		return Lease(leased)
	}

	private fun release(pooled: PooledZip) {
		val toClose = synchronized(lock) {
			pooled.refCount = (pooled.refCount - 1).coerceAtLeast(0)
			if (pooled.evicted && pooled.refCount == 0 && !pooled.closed) {
				pooled.closed = true
				pooled.zip
			} else {
				null
			}
		}
		toClose?.closeQuietly()
	}

	private fun ZipFile.closeQuietly() {
		try {
			close()
		} catch (_: IOException) {
		}
	}

	@PublishedApi
	internal class Lease(private val pooled: PooledZip) : AutoCloseable {
		private var released = false

		val zip: ZipFile
			get() = pooled.zip

		override fun close() {
			if (!released) {
				released = true
				release(pooled)
			}
		}
	}

	private class LeasedInputStream(
		delegate: InputStream,
		private val lease: Lease,
	) : FilterInputStream(delegate) {
		override fun close() {
			try {
				super.close()
			} finally {
				lease.close()
			}
		}
	}
}
