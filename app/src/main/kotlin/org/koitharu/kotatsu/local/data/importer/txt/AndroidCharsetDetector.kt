package org.koitharu.kotatsu.local.data.importer.txt

import android.os.Build
import java.nio.charset.Charset

/** The part of [TextDecoding] that only exists on Android, kept apart so that the rest runs in plain JVM tests. */
object AndroidCharsetDetector {

	/**
	 * The platform's best match, or null before API 24, which has no detector, or when it finds nothing.
	 *
	 * `android.icu.text.CharsetDetector` is not part of the SDK that the app is compiled against, so it is reached by
	 * name: where the device does not offer it either, this is null and the text is read as windows-1252.
	 */
	fun detect(sample: ByteArray): Charset? {
		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
			return null
		}
		return try {
			val detectorClass = Class.forName("android.icu.text.CharsetDetector")
			val detector = detectorClass.getConstructor().newInstance()
			detectorClass.getMethod("setText", ByteArray::class.java).invoke(detector, sample)
			val match = detectorClass.getMethod("detect").invoke(detector) ?: return null
			val name = match.javaClass.getMethod("getName").invoke(match) as? String ?: return null
			Charset.forName(name)
		} catch (e: Throwable) {
			// Missing class, blocked access, unknown charset name: all mean "no guess"
			if (e is OutOfMemoryError) throw e
			null
		}
	}
}
