package org.koitharu.kotatsu.core.exceptions

import java.io.IOException

/** A chapter of a novel or book source did not give text (its page was an image, or the address was not text). */
class NotTextChapterException(message: String? = null) : IOException(message)
