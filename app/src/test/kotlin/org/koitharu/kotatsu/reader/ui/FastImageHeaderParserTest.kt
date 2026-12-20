package org.koitharu.kotatsu.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastImageHeaderParserTest {

	@Test
	fun pngValidIhdrReturnsDimensions() {
		val header = pngHeader(width = 1080, height = 16000)
		assertEquals(1080 to 16000, FastImageHeaderParser.parsePngDimensionsRaw(header, header.size))
	}

	@Test
	fun pngTruncatedOrInvalidHeaderReturnsNull() {
		val valid = pngHeader(width = 800, height = 1200)
		assertNull(FastImageHeaderParser.parsePngDimensionsRaw(valid, 23))

		val badChunk = valid.copyOf().also { it[12] = 't'.code.toByte() }
		assertNull(FastImageHeaderParser.parsePngDimensionsRaw(badChunk, badChunk.size))

		val zeroWidth = pngHeader(width = 0, height = 1200)
		assertNull(FastImageHeaderParser.parsePngDimensionsRaw(zeroWidth, zeroWidth.size))

		val zeroHeight = pngHeader(width = 800, height = 0)
		assertNull(FastImageHeaderParser.parsePngDimensionsRaw(zeroHeight, zeroHeight.size))
	}

	@Test
	fun webpVp8xReturnsDimensions() {
		val header = webpVp8xHeader(width = 1200, height = 14000)
		assertEquals(1200 to 14000, FastImageHeaderParser.parseWebpDimensionsRaw(header, header.size))
	}

	@Test
	fun webpLossyVp8ReturnsDimensionsAndRejectsBadSyncCode() {
		val valid = webpVp8Header(width = 1080, height = 1920, validSync = true)
		assertEquals(1080 to 1920, FastImageHeaderParser.parseWebpDimensionsRaw(valid, valid.size))

		val badSync = webpVp8Header(width = 1080, height = 1920, validSync = false)
		assertNull(FastImageHeaderParser.parseWebpDimensionsRaw(badSync, badSync.size))
	}

	@Test
	fun webpLosslessVp8lReturnsDimensionsAndRejectsBadSignature() {
		val valid = webpVp8lHeader(width = 960, height = 1440, signature = 0x2F)
		assertEquals(960 to 1440, FastImageHeaderParser.parseWebpDimensionsRaw(valid, valid.size))

		val badSig = webpVp8lHeader(width = 960, height = 1440, signature = 0x2E)
		assertNull(FastImageHeaderParser.parseWebpDimensionsRaw(badSig, badSig.size))
	}

	@Test
	fun webpTruncatedOrNonVp8ChunkReturnsNull() {
		val valid = webpVp8xHeader(width = 800, height = 1200)
		assertNull(FastImageHeaderParser.parseWebpDimensionsRaw(valid, 29))

		val badChunk = valid.copyOf().also {
			it[12] = 'I'.code.toByte()
			it[13] = 'C'.code.toByte()
			it[14] = 'C'.code.toByte()
			it[15] = 'P'.code.toByte()
		}
		assertNull(FastImageHeaderParser.parseWebpDimensionsRaw(badChunk, badChunk.size))

		val unknownVariant = valid.copyOf().also { it[15] = 'Z'.code.toByte() }
		assertNull(FastImageHeaderParser.parseWebpDimensionsRaw(unknownVariant, unknownVariant.size))
	}

	private fun pngHeader(width: Int, height: Int): ByteArray {
		val bytes = ByteArray(24)
		val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
		System.arraycopy(sig, 0, bytes, 0, sig.size)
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
		return bytes
	}

	private fun webpHeaderBase(subchunk: String): ByteArray {
		val bytes = ByteArray(30)
		bytes[0] = 'R'.code.toByte()
		bytes[1] = 'I'.code.toByte()
		bytes[2] = 'F'.code.toByte()
		bytes[3] = 'F'.code.toByte()
		bytes[8] = 'W'.code.toByte()
		bytes[9] = 'E'.code.toByte()
		bytes[10] = 'B'.code.toByte()
		bytes[11] = 'P'.code.toByte()
		for (i in 0 until 4) {
			bytes[12 + i] = subchunk[i].code.toByte()
		}
		return bytes
	}

	private fun webpVp8xHeader(width: Int, height: Int): ByteArray = webpHeaderBase("VP8X").apply {
		val w = width - 1
		val h = height - 1
		this[24] = (w and 0xFF).toByte()
		this[25] = ((w ushr 8) and 0xFF).toByte()
		this[26] = ((w ushr 16) and 0xFF).toByte()
		this[27] = (h and 0xFF).toByte()
		this[28] = ((h ushr 8) and 0xFF).toByte()
		this[29] = ((h ushr 16) and 0xFF).toByte()
	}

	private fun webpVp8Header(width: Int, height: Int, validSync: Boolean): ByteArray = webpHeaderBase("VP8 ").apply {
		this[23] = (if (validSync) 0x9D else 0x00).toByte()
		this[24] = 0x01
		this[25] = 0x2A
		this[26] = (width and 0xFF).toByte()
		this[27] = ((width ushr 8) and 0x3F).toByte()
		this[28] = (height and 0xFF).toByte()
		this[29] = ((height ushr 8) and 0x3F).toByte()
	}

	private fun webpVp8lHeader(width: Int, height: Int, signature: Int): ByteArray = webpHeaderBase("VP8L").apply {
		val w = width - 1
		val h = height - 1
		this[20] = signature.toByte()
		this[21] = (w and 0xFF).toByte()
		this[22] = (((w ushr 8) and 0x3F) or ((h and 0x03) shl 6)).toByte()
		this[23] = ((h ushr 2) and 0xFF).toByte()
		this[24] = ((h ushr 10) and 0x0F).toByte()
	}
}
