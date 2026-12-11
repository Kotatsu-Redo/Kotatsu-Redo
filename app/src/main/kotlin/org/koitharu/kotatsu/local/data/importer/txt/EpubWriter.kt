package org.koitharu.kotatsu.local.data.importer.txt

import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * One reading-order document of a book to be written: [title] is what the nav shows, [xhtml] the whole file. The text is
 * read only when the document is written, so that a long book can keep its chapters on disk until then.
 */
class EpubDocument(
	val title: String,
	/** Whether the document shows pictures from the web, which a package has to declare. */
	val hasRemoteResources: Boolean = false,
	private val source: () -> String,
) {

	constructor(title: String, xhtml: String, hasRemoteResources: Boolean = false) :
		this(title, hasRemoteResources, { xhtml })

	val xhtml: String get() = source()
}

/**
 * A file of the package that is not a document, such as a picture; [path] is relative to the package folder. Like a
 * document, it is read when it is written.
 */
class EpubResource(val path: String, val mimeType: String, private val source: () -> ByteArray) {

	constructor(path: String, mimeType: String, bytes: ByteArray) : this(path, mimeType, { bytes })

	val bytes: ByteArray get() = source()
}

class EpubMetadata(
	val title: String,
	val authors: List<String> = emptyList(),
	val description: String? = null,
	val identifier: String = "urn:uuid:" + UUID.randomUUID(),
	val modified: Date = Date(),
)

/**
 * Writes the zip, the package file and the navigation of a standard EPUB 3, so that everything that reads books reads
 * it. What goes into the documents is up to the caller: text imported from a file ([EpubTextBook]) and a downloaded
 * novel taken out of the app ([EpubExport]) share all the rest.
 */
object EpubWriter {

	const val MIME_TYPE = "application/epub+zip"
	const val ROOT = "OEBPS"

	private const val COVER_ID = "cover-image"

	fun documentPath(index: Int): String = "chap${index + 1}.xhtml"

	/** @param cover the cover picture, which is also the first picture a reader that names no cover would take */
	fun write(
		output: OutputStream,
		metadata: EpubMetadata,
		documents: List<EpubDocument>,
		resources: List<EpubResource> = emptyList(),
		cover: EpubResource? = null,
	) {
		ZipOutputStream(output).use { zip ->
			// The first entry, stored as it is: readers sniff the type of the file from these exact bytes
			val mime = MIME_TYPE.toByteArray(Charsets.US_ASCII)
			val mimeEntry = ZipEntry("mimetype").apply {
				method = ZipEntry.STORED
				size = mime.size.toLong()
				compressedSize = mime.size.toLong()
				crc = CRC32().also { it.update(mime) }.value
			}
			zip.putNextEntry(mimeEntry)
			zip.write(mime)
			zip.closeEntry()

			zip.entry("META-INF/container.xml", container())
			zip.entry("$ROOT/content.opf", opf(metadata, documents, resources, cover))
			zip.entry("$ROOT/nav.xhtml", nav(metadata.title, documents))
			documents.forEachIndexed { i, document ->
				zip.entry("$ROOT/${documentPath(i)}", document.xhtml)
			}
			for (resource in listOfNotNull(cover) + resources) {
				zip.putNextEntry(ZipEntry("$ROOT/${resource.path}"))
				zip.write(resource.bytes)
				zip.closeEntry()
			}
		}
	}

	private fun ZipOutputStream.entry(name: String, content: String) {
		putNextEntry(ZipEntry(name))
		write(content.toByteArray(Charsets.UTF_8))
		closeEntry()
	}

	fun container(): String = """<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="$ROOT/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>
"""

	fun opf(
		metadata: EpubMetadata,
		documents: List<EpubDocument>,
		resources: List<EpubResource>,
		cover: EpubResource?,
	): String {
		val stamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
			timeZone = TimeZone.getTimeZone("UTC")
		}.format(metadata.modified)
		val items = StringBuilder()
		documents.forEachIndexed { i, document ->
			val properties = if (document.hasRemoteResources) """ properties="remote-resources"""" else ""
			items.append("""<item id="c${i + 1}" href="${documentPath(i)}" media-type="application/xhtml+xml"$properties/>""")
				.append('\n')
		}
		if (cover != null) {
			items.append(
				"""<item id="$COVER_ID" href="${escape(cover.path)}" media-type="${escape(cover.mimeType)}" properties="cover-image"/>""",
			).append('\n')
		}
		resources.forEachIndexed { i, resource ->
			items.append(
				"""<item id="r${i + 1}" href="${escape(resource.path)}" media-type="${escape(resource.mimeType)}"/>""",
			).append('\n')
		}
		val refs = documents.indices.joinToString("\n") { i -> """<itemref idref="c${i + 1}"/>""" }
		val authors = metadata.authors.filter { it.isNotBlank() }
			.joinToString("") { "<dc:creator>${escape(it.trim())}</dc:creator>\n" }
		val description = metadata.description?.takeIf { it.isNotBlank() }
			?.let { "<dc:description>${escape(it)}</dc:description>\n" }.orEmpty()
		// The second form is for EPUB 2 readers, which look for the cover by this name
		val coverMeta = if (cover != null) """<meta name="cover" content="$COVER_ID"/>""" + "\n" else ""
		return """<?xml version="1.0" encoding="UTF-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="bookid">${escape(metadata.identifier)}</dc:identifier>
<dc:title>${escape(metadata.title)}</dc:title>
$authors$description<dc:language>und</dc:language>
<meta property="dcterms:modified">$stamp</meta>
$coverMeta</metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
$items</manifest>
<spine>
$refs
</spine>
</package>
"""
	}

	fun nav(title: String, documents: List<EpubDocument>): String {
		val links = documents.mapIndexed { i, document ->
			"""<li><a href="${documentPath(i)}">${escape(document.title)}</a></li>"""
		}.joinToString("\n")
		return xhtml(
			title,
			"""<nav xmlns:epub="http://www.idpf.org/2007/ops" epub:type="toc" id="toc">
<h1>${escape(title)}</h1>
<ol>
$links
</ol>
</nav>""",
		)
	}

	/** A whole XHTML file around [body], which has to be well-formed already. */
	fun xhtml(title: String, body: String): String = """<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="und">
<head>
<meta charset="utf-8"/>
<title>${escape(title)}</title>
</head>
<body>
$body
</body>
</html>
"""

	/**
	 * Text for XML: the five characters that mean something are escaped, and the ones XML 1.0 cannot hold at all, such
	 * as control characters of a badly converted file, are dropped, or the whole document would be unreadable.
	 */
	fun escape(text: String): String {
		val sb = StringBuilder(text.length + 16)
		var i = 0
		while (i < text.length) {
			val c = text[i]
			when {
				c == '&' -> sb.append("&amp;")
				c == '<' -> sb.append("&lt;")
				c == '>' -> sb.append("&gt;")
				c == '"' -> sb.append("&quot;")
				c == '\'' -> sb.append("&#39;")
				Character.isHighSurrogate(c) -> {
					if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
						sb.append(c).append(text[i + 1])
						i++
					}
				}

				Character.isLowSurrogate(c) -> Unit
				c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
				c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> Unit
				else -> sb.append(c)
			}
			i++
		}
		return sb.toString()
	}

	/** [text] without the characters XML 1.0 cannot hold, but with its markup as it is. */
	fun stripInvalidXmlChars(text: String): String {
		val sb = StringBuilder(text.length)
		var i = 0
		while (i < text.length) {
			val c = text[i]
			when {
				Character.isHighSurrogate(c) -> {
					if (i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
						sb.append(c).append(text[i + 1])
						i++
					}
				}

				Character.isLowSurrogate(c) -> Unit
				c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
				c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> Unit
				else -> sb.append(c)
			}
			i++
		}
		return sb.toString()
	}

	/** The type of a picture from its first bytes, or null when they are not one of the types a book can hold. */
	fun sniffImageType(bytes: ByteArray): String? {
		fun starts(vararg sig: Int) = bytes.size >= sig.size && sig.indices.all { (bytes[it].toInt() and 0xFF) == sig[it] }
		return when {
			starts(0xFF, 0xD8, 0xFF) -> "image/jpeg"
			starts(0x89, 0x50, 0x4E, 0x47) -> "image/png"
			starts(0x47, 0x49, 0x46, 0x38) -> "image/gif"
			// RIFF....WEBP
			bytes.size >= 12 && starts(0x52, 0x49, 0x46, 0x46) &&
				String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"

			else -> null
		}
	}

	fun extensionOf(mimeType: String): String = when (mimeType.lowercase()) {
		"image/jpeg", "image/jpg" -> "jpg"
		"image/png" -> "png"
		"image/gif" -> "gif"
		"image/webp" -> "webp"
		"image/svg+xml" -> "svg"
		"image/avif" -> "avif"
		"image/bmp" -> "bmp"
		else -> "bin"
	}
}
