package org.koitharu.kotatsu.local.data.output

import okio.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.koitharu.kotatsu.core.zip.ZipOutput
import org.koitharu.kotatsu.download.ui.worker.DownloadWorker
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class DownloadIntegrityTest {

	@get:Rule
	val tmp = TemporaryFolder()

	private fun writeBytes(name: String, bytes: ByteArray): File =
		tmp.newFile(name).apply { writeBytes(bytes) }

	private fun validJpeg(): ByteArray = byteArrayOf(
		0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
		0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
		0xFF.toByte(), 0xD9.toByte(),
	)

	private fun validPng(): ByteArray = byteArrayOf(
		0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
		0x00, 0x00, 0x00, 0x00,
		0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
	)

	private fun validWebp(payloadBytes: Int = 24): ByteArray {
		val riffSize = 4 + payloadBytes
		val buf = ByteBuffer.allocate(8 + riffSize).order(ByteOrder.LITTLE_ENDIAN)
		buf.put("RIFF".toByteArray())
		buf.putInt(riffSize)
		buf.put("WEBP".toByteArray())
		buf.put(ByteArray(payloadBytes) { 0x42 })
		return buf.array()
	}

	private fun validGif(): ByteArray =
		"GIF89a".toByteArray() + ByteArray(8) { 0x00 } + byteArrayOf(0x3B)

	@Test
	fun `accepts valid JPEG PNG WebP and GIF images`() {
		DownloadIntegrity.verifyImageFile(writeBytes("a.jpg", validJpeg()))
		DownloadIntegrity.verifyImageFile(writeBytes("b.png", validPng()))
		DownloadIntegrity.verifyImageFile(writeBytes("c.webp", validWebp()))
		DownloadIntegrity.verifyImageFile(writeBytes("d.gif", validGif()))
	}

	@Test
	fun `rejects empty file and content length mismatch`() {
		val empty = writeBytes("empty.jpg", ByteArray(0))
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(empty) }

		val jpeg = writeBytes("short.jpg", validJpeg())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(jpeg, expectedContentLength = jpeg.length() + 10L) }
	}

	@Test
	fun `rejects HTML error page served with HTTP 200`() {
		val html = writeBytes("cf.jpg", "<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toByteArray())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(html) }
	}

	@Test
	fun `rejects truncated JPEG PNG WebP and GIF files`() {
		val truncJpeg = writeBytes("trunc.jpg", validJpeg().dropLast(2).toByteArray())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(truncJpeg) }

		val truncPng = writeBytes("trunc.png", validPng().dropLast(4).toByteArray())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(truncPng) }

		val truncWebp = writeBytes("trunc.webp", validWebp(40).dropLast(5).toByteArray())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(truncWebp) }

		val truncGif = writeBytes("trunc.gif", validGif().dropLast(1).toByteArray())
		assertFailsWithIo { DownloadIntegrity.verifyImageFile(truncGif) }
	}

	@Test
	fun `verifyZipArchive validates structure entry count and required entry`() {
		val good = tmp.newFile("good.cbz")
		ZipOutputStream(good.outputStream()).use { zip ->
			zip.putNextEntry(ZipEntry("0001.jpg"))
			zip.write(validJpeg())
			zip.closeEntry()
			zip.putNextEntry(ZipEntry("index.json"))
			zip.write("{}".toByteArray())
			zip.closeEntry()
		}
		DownloadIntegrity.verifyZipArchive(good, minEntries = 2, requireEntry = "index.json")
		assertFailsWithIo { DownloadIntegrity.verifyZipArchive(good, minEntries = 3) }
		assertFailsWithIo { DownloadIntegrity.verifyZipArchive(good, requireEntry = "missing.json") }

		val corrupt = writeBytes("corrupt.cbz", byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x01))
		assertFailsWithIo { DownloadIntegrity.verifyZipArchive(corrupt) }
	}

	@Test
	fun `replaceFileAtomically replaces target and cleans up backup`() {
		val target = writeBytes("chapter.cbz", "old-good".toByteArray())
		val replacement = writeBytes("chapter.cbz.tmp", "new-good".toByteArray())

		DownloadIntegrity.replaceFileAtomically(replacement, target)

		assertEquals("new-good", target.readText())
		assertFalse(replacement.exists())
		assertFalse(File(target.parentFile, "chapter.cbz.bak").exists())
	}

	@Test
	fun `writeTextAtomically writes full index without leaving tmp file`() {
		val target = File(tmp.root, "index.json")
		DownloadIntegrity.writeTextAtomically(target, """{"version":1}""")
		assertEquals("""{"version":1}""", target.readText())
		assertFalse(File(tmp.root, "index.json.tmp").exists())
	}

	@Test
	fun `ZipOutput refuses reopen after close instead of appending corrupt stream`() {
		val archive = File(tmp.root, "ch.cbz")
		val page = writeBytes("p1.jpg", validJpeg())
		val zipOut = ZipOutput(archive)
		zipOut.put("0001.jpg", page)
		zipOut.finish()
		zipOut.close()

		// Writing again after close must fail rather than opening FileOutputStream(append = true)
		assertFailsWithIo { zipOut.put("0002.jpg", page) }

		// Original archive remains intact with 1 entry
		ZipFile(archive).use { zf ->
			assertEquals(1, zf.size())
			assertTrue(zf.getEntry("0001.jpg") != null)
		}
	}

	@Test
	fun `retryDelayMs uses bounded exponential backoff`() {
		assertEquals(1_500L, DownloadWorker.retryDelayMs(0))
		assertEquals(3_000L, DownloadWorker.retryDelayMs(1))
		assertEquals(6_000L, DownloadWorker.retryDelayMs(2))
		assertEquals(12_000L, DownloadWorker.retryDelayMs(3))
		assertEquals(24_000L, DownloadWorker.retryDelayMs(4))
		assertEquals(24_000L, DownloadWorker.retryDelayMs(10))
	}

	private fun assertFailsWithIo(block: () -> Unit) {
		try {
			block()
			fail("Expected IOException")
		} catch (_: IOException) {
			// expected
		} catch (_: java.io.IOException) {
			// expected
		}
	}
}
