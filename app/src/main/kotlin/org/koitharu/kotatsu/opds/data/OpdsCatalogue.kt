package org.koitharu.kotatsu.opds.data

import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

class OpdsCatalogue(
	val id: String,
	val name: String,
	val url: String,
	val username: String,
	val password: String,
) {

	val hasCredentials: Boolean
		get() = username.isNotEmpty() || password.isNotEmpty()

	/** True when [target] is on the same host, port and scheme as the catalogue itself. */
	fun isSameHost(target: String): Boolean {
		val own = url.toHttpUrlOrNull() ?: return false
		val other = target.toHttpUrlOrNull() ?: return false
		return own.host.equals(other.host, ignoreCase = true) && own.port == other.port && own.scheme == other.scheme
	}

	/**
	 * The `Authorization` header value for [target], or null if there are no credentials or the address is not on
	 * the catalogue's own host. Everything that sends credentials goes through here.
	 */
	fun authHeaderFor(target: String): String? {
		if (!hasCredentials || !isSameHost(target)) return null
		return Credentials.basic(username, password, Charsets.UTF_8)
	}
}

/** The only plain-text case worth warning about: a password sent over `http`. */
fun isInsecureWithPassword(url: String, password: String): Boolean {
	return password.isNotEmpty() && url.trim().startsWith("http://", ignoreCase = true)
}

class OpdsException(val kind: Kind, val httpCode: Int = 0) : IOException("OPDS $kind $httpCode") {

	enum class Kind {
		AUTH,
		NOT_FOUND,
		HTTP,
		NOT_A_FEED,
		TOO_LARGE,
		INVALID_FILE,
	}
}
