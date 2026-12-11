package org.koitharu.kotatsu.opds.ui

import android.content.res.Resources
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.opds.data.OpdsException

fun describeOpdsError(error: Throwable, resources: Resources): String {
	if (error !is OpdsException) return error.getDisplayMessage(resources)
	return when (error.kind) {
		OpdsException.Kind.AUTH -> resources.getString(R.string.opds_error_auth)
		OpdsException.Kind.NOT_FOUND -> resources.getString(R.string.opds_error_not_found)
		OpdsException.Kind.HTTP -> resources.getString(R.string.opds_error_http, error.httpCode)
		OpdsException.Kind.NOT_A_FEED -> resources.getString(R.string.opds_error_not_feed)
		OpdsException.Kind.TOO_LARGE -> resources.getString(R.string.opds_error_too_large)
		OpdsException.Kind.INVALID_FILE -> resources.getString(R.string.opds_error_invalid_file)
	}
}
