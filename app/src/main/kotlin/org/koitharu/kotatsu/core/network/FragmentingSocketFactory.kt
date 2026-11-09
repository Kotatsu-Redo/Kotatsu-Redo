package org.koitharu.kotatsu.core.network

import java.io.InterruptedIOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.channels.SocketChannel
import javax.net.SocketFactory

/**
 * Some ISPs reset TCP connections when they can read a blocked hostname (SNI) in the TLS ClientHello,
 * but only inspect the first packet of a connection and do not reassemble the stream. Android's TLS stack
 * sends a short (~500 bytes) ClientHello in a single segment, so it is matched; browsers send a much larger
 * one that spans two segments, so they get through.
 *
 * This factory wraps plain TCP sockets so that the first write on a connection, when it is a TLS ClientHello,
 * is sent as two TCP segments split in the middle of the SNI hostname. Everything after that is passed
 * through untouched. It must be installed with [okhttp3.OkHttpClient.Builder.socketFactory]: OkHttp then
 * layers TLS on top of the sockets created here, so the TLS stack writes the ClientHello into our stream.
 *
 * Note that OkHttp does not use the socket factory for SOCKS proxies, only for direct and HTTP connections.
 */
class FragmentingSocketFactory(
	private val delegate: SocketFactory = SocketFactory.getDefault(),
) : SocketFactory() {

	override fun createSocket(): Socket = FragmentingSocket(delegate.createSocket())

	override fun createSocket(host: String, port: Int): Socket =
		FragmentingSocket(delegate.createSocket(host, port))

	override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
		FragmentingSocket(delegate.createSocket(host, port, localHost, localPort))

	override fun createSocket(host: InetAddress, port: Int): Socket =
		FragmentingSocket(delegate.createSocket(host, port))

	override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
		FragmentingSocket(delegate.createSocket(address, port, localAddress, localPort))
}

/**
 * A [Socket] that forwards everything to [target] except [getOutputStream], which returns a stream that
 * splits the TLS ClientHello. The wrapper owns no file descriptor of its own, so TLS implementations
 * have to go through the streams instead of writing to the descriptor directly.
 */
internal class FragmentingSocket(
	private val target: Socket,
) : Socket() {

	private var splittingStream: OutputStream? = null

	@Synchronized
	override fun getOutputStream(): OutputStream {
		splittingStream?.let { return it }
		// Without this the kernel may hold back the second piece until the first one is acknowledged.
		runCatching { target.tcpNoDelay = true }
		return ClientHelloSplittingStream(target.getOutputStream()).also { splittingStream = it }
	}

	override fun getInputStream(): InputStream = target.getInputStream()

	override fun connect(endpoint: SocketAddress) = target.connect(endpoint)

	override fun connect(endpoint: SocketAddress, timeout: Int) = target.connect(endpoint, timeout)

	override fun bind(bindpoint: SocketAddress?) = target.bind(bindpoint)

	override fun getInetAddress(): InetAddress? = target.inetAddress

	override fun getLocalAddress(): InetAddress = target.localAddress

	override fun getPort(): Int = target.port

	override fun getLocalPort(): Int = target.localPort

	override fun getRemoteSocketAddress(): SocketAddress? = target.remoteSocketAddress

	override fun getLocalSocketAddress(): SocketAddress? = target.localSocketAddress

	override fun getChannel(): SocketChannel? = target.channel

	override fun setTcpNoDelay(on: Boolean) {
		target.tcpNoDelay = on
	}

	override fun getTcpNoDelay(): Boolean = target.tcpNoDelay

	override fun setSoLinger(on: Boolean, linger: Int) = target.setSoLinger(on, linger)

	override fun getSoLinger(): Int = target.soLinger

	override fun sendUrgentData(data: Int) = target.sendUrgentData(data)

	override fun setOOBInline(on: Boolean) {
		target.oobInline = on
	}

	override fun getOOBInline(): Boolean = target.oobInline

	override fun setSoTimeout(timeout: Int) {
		target.soTimeout = timeout
	}

	override fun getSoTimeout(): Int = target.soTimeout

	override fun setSendBufferSize(size: Int) {
		target.sendBufferSize = size
	}

	override fun getSendBufferSize(): Int = target.sendBufferSize

	override fun setReceiveBufferSize(size: Int) {
		target.receiveBufferSize = size
	}

	override fun getReceiveBufferSize(): Int = target.receiveBufferSize

	override fun setKeepAlive(on: Boolean) {
		target.keepAlive = on
	}

	override fun getKeepAlive(): Boolean = target.keepAlive

	override fun setTrafficClass(tc: Int) {
		target.trafficClass = tc
	}

	override fun getTrafficClass(): Int = target.trafficClass

	override fun setReuseAddress(on: Boolean) {
		target.reuseAddress = on
	}

	override fun getReuseAddress(): Boolean = target.reuseAddress

	override fun close() {
		target.close()
		// The unused superclass state is never connected, but closing it keeps isClosed consistent.
		super.close()
	}

	override fun shutdownInput() = target.shutdownInput()

	override fun shutdownOutput() = target.shutdownOutput()

	override fun isConnected(): Boolean = target.isConnected

	override fun isBound(): Boolean = target.isBound

	override fun isClosed(): Boolean = target.isClosed

	override fun isInputShutdown(): Boolean = target.isInputShutdown

	override fun isOutputShutdown(): Boolean = target.isOutputShutdown

	override fun setPerformancePreferences(connectionTime: Int, latency: Int, bandwidth: Int) =
		target.setPerformancePreferences(connectionTime, latency, bandwidth)

	override fun toString(): String = target.toString()
}

/**
 * Passes bytes through, except that the first write is split in two when it is a complete TLS ClientHello
 * record carrying an SNI hostname. The first piece is flushed before the second is written so that they
 * leave as separate TCP segments.
 */
internal class ClientHelloSplittingStream(
	private val out: OutputStream,
	private val splitDelayMs: Long = SPLIT_DELAY_MS,
) : OutputStream() {

	private var firstWriteSeen = false

	override fun write(b: Int) {
		firstWriteSeen = true
		out.write(b)
	}

	override fun write(b: ByteArray, off: Int, len: Int) {
		if (!firstWriteSeen) {
			firstWriteSeen = true
			val split = TlsClientHello.findSplitOffset(b, off, len)
			if (split in 1 until len) {
				out.write(b, off, split)
				out.flush()
				pause()
				out.write(b, off + split, len - split)
				return
			}
		}
		out.write(b, off, len)
	}

	override fun flush() = out.flush()

	override fun close() = out.close()

	// A very short pause keeps TCP autocorking from merging the two pieces back into one segment.
	private fun pause() {
		if (splitDelayMs <= 0L) return
		try {
			Thread.sleep(splitDelayMs)
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			throw InterruptedIOException("Interrupted while splitting TLS ClientHello")
		}
	}

	companion object {

		const val SPLIT_DELAY_MS = 1L
	}
}

internal object TlsClientHello {

	private const val RECORD_HEADER_SIZE = 5
	private const val CONTENT_TYPE_HANDSHAKE = 0x16
	private const val HANDSHAKE_TYPE_CLIENT_HELLO = 0x01
	private const val EXTENSION_SERVER_NAME = 0
	private const val NAME_TYPE_HOST_NAME = 0

	/**
	 * Where to split a write that starts with a TLS record, as an offset from [off], or -1 if the bytes are not
	 * a complete ClientHello with an SNI hostname. The split lands in the middle of the hostname.
	 */
	fun findSplitOffset(b: ByteArray, off: Int, len: Int): Int {
		val host = findSniHostRange(b, off, len) ?: return -1
		val middle = host.first + (host.last - host.first + 1) / 2
		return middle - off
	}

	/** Indices of the SNI hostname bytes within [b], or null if there is none. */
	fun findSniHostRange(b: ByteArray, off: Int, len: Int): IntRange? {
		val end = off + len

		fun u8(i: Int): Int {
			if (i < off || i >= end) throw IndexOutOfBoundsException()
			return b[i].toInt() and 0xFF
		}

		fun u16(i: Int): Int = (u8(i) shl 8) or u8(i + 1)

		return try {
			if (u8(off) != CONTENT_TYPE_HANDSHAKE) return null
			// The whole record has to be in this write, otherwise it is not a plain single-segment hello.
			if (RECORD_HEADER_SIZE + u16(off + 3) > len) return null
			if (u8(off + RECORD_HEADER_SIZE) != HANDSHAKE_TYPE_CLIENT_HELLO) return null
			// Handshake header (type + 3 bytes of length), then client_version and random.
			var p = off + RECORD_HEADER_SIZE + 4 + 2 + 32
			p += 1 + u8(p) // session id
			p += 2 + u16(p) // cipher suites
			p += 1 + u8(p) // compression methods
			val extensionsEnd = p + 2 + u16(p)
			p += 2
			while (p + 4 <= extensionsEnd) {
				val type = u16(p)
				val extensionLength = u16(p + 2)
				p += 4
				if (type == EXTENSION_SERVER_NAME) {
					// server_name_list length (2), then name_type (1), host_name length (2), host_name.
					if (u8(p + 2) != NAME_TYPE_HOST_NAME) return null
					val nameLength = u16(p + 3)
					val start = p + 5
					if (nameLength == 0 || start + nameLength > end) return null
					return start until start + nameLength
				}
				p += extensionLength
			}
			null
		} catch (e: IndexOutOfBoundsException) {
			null
		}
	}
}
