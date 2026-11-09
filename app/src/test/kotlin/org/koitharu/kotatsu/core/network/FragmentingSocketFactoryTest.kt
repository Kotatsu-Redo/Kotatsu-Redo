package org.koitharu.kotatsu.core.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.OutputStream

class FragmentingSocketFactoryTest {

	@Test
	fun findsSniHostname() {
		val hello = clientHello("api.mangadex.org")
		val range = TlsClientHello.findSniHostRange(hello, 0, hello.size)
		assertEquals("api.mangadex.org", String(hello, range!!.first, range.count()))
	}

	@Test
	fun findsSniHostnameAtNonZeroOffset() {
		val hello = clientHello("api.mangadex.org")
		val padded = ByteArray(7) + hello + ByteArray(3)
		val range = TlsClientHello.findSniHostRange(padded, 7, hello.size)
		assertEquals("api.mangadex.org", String(padded, range!!.first, range.count()))
	}

	@Test
	fun noSniMeansNoSplit() {
		val hello = clientHello(host = null)
		assertNull(TlsClientHello.findSniHostRange(hello, 0, hello.size))
		assertEquals(-1, TlsClientHello.findSplitOffset(hello, 0, hello.size))
	}

	@Test
	fun splitsInsideHostname() {
		val hello = clientHello("api.mangadex.org")
		val split = TlsClientHello.findSplitOffset(hello, 0, hello.size)
		val range = TlsClientHello.findSniHostRange(hello, 0, hello.size)!!
		assertTrue(split > range.first && split <= range.last)
	}

	@Test
	fun truncatedRecordIsNotSplit() {
		val hello = clientHello("api.mangadex.org")
		for (cut in listOf(0, 1, 5, 6, 20, hello.size - 1)) {
			assertEquals("cut=$cut", -1, TlsClientHello.findSplitOffset(hello, 0, cut))
		}
	}

	@Test
	fun nonHandshakeDataIsNotSplit() {
		val data = "GET / HTTP/1.1\r\nHost: example.com\r\n\r\n".toByteArray()
		assertEquals(-1, TlsClientHello.findSplitOffset(data, 0, data.size))
	}

	@Test
	fun firstWriteIsSentAsTwoPiecesWithSameBytes() {
		val hello = clientHello("api.mangadex.org")
		val sink = RecordingOutputStream()
		val stream = ClientHelloSplittingStream(sink, splitDelayMs = 0)

		stream.write(hello, 0, hello.size)

		assertEquals(2, sink.writes.size)
		assertEquals(1, sink.flushes)
		assertArrayEquals(hello, sink.writes.reduce { a, b -> a + b })
		assertTrue(sink.writes.all { it.isNotEmpty() })
	}

	@Test
	fun onlyTheFirstWriteIsSplit() {
		val hello = clientHello("api.mangadex.org")
		val sink = RecordingOutputStream()
		val stream = ClientHelloSplittingStream(sink, splitDelayMs = 0)

		stream.write(hello, 0, hello.size)
		val before = sink.writes.size
		stream.write(hello, 0, hello.size)

		assertEquals(before + 1, sink.writes.size)
	}

	@Test
	fun nonClientHelloFirstWriteIsPassedThrough() {
		val data = "hello".toByteArray()
		val sink = RecordingOutputStream()
		val stream = ClientHelloSplittingStream(sink, splitDelayMs = 0)

		stream.write(data, 0, data.size)

		assertEquals(1, sink.writes.size)
		assertArrayEquals(data, sink.writes.single())
	}

	@Test
	fun clientHelloAfterOtherDataIsNotSplit() {
		val hello = clientHello("api.mangadex.org")
		val sink = RecordingOutputStream()
		val stream = ClientHelloSplittingStream(sink, splitDelayMs = 0)

		stream.write(0)
		stream.write(hello, 0, hello.size)

		assertEquals(2, sink.writes.size)
		assertArrayEquals(hello, sink.writes[1])
	}

	private class RecordingOutputStream : OutputStream() {

		val writes = ArrayList<ByteArray>()
		var flushes = 0

		override fun write(b: Int) {
			writes += byteArrayOf(b.toByte())
		}

		override fun write(b: ByteArray, off: Int, len: Int) {
			writes += b.copyOfRange(off, off + len)
		}

		override fun flush() {
			flushes++
		}
	}

	/** A structurally valid TLS 1.3-style ClientHello record, with the SNI extension when [host] is set. */
	private fun clientHello(host: String?): ByteArray {
		val extensions = ByteArrayOutputStream()
		if (host != null) {
			val name = host.toByteArray()
			val entry = byteArrayOf(0) + u16(name.size) + name
			val list = u16(entry.size) + entry
			extensions.write(u16(0) + u16(list.size) + list)
		}
		// supported_versions, so there is something after the SNI too
		val versions = byteArrayOf(2, 3, 4)
		extensions.write(u16(43) + u16(versions.size) + versions)
		val ext = extensions.toByteArray()

		val body = ByteArrayOutputStream()
		body.write(byteArrayOf(3, 3)) // legacy_version
		body.write(ByteArray(32) { it.toByte() }) // random
		body.write(byteArrayOf(32) + ByteArray(32)) // session id
		body.write(u16(4) + byteArrayOf(0x13, 0x01, 0x13, 0x02)) // cipher suites
		body.write(byteArrayOf(1, 0)) // compression methods
		body.write(u16(ext.size) + ext)
		val hello = body.toByteArray()

		val handshake = byteArrayOf(1, 0) + u16(hello.size) + hello
		return byteArrayOf(0x16, 3, 1) + u16(handshake.size) + handshake
	}

	private fun u16(value: Int) = byteArrayOf((value shr 8).toByte(), value.toByte())
}
