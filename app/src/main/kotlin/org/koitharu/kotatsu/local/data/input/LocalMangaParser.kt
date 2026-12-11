package org.koitharu.kotatsu.local.data.input

import android.net.Uri
import androidx.core.net.toFile
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import okio.openZip
import org.jetbrains.annotations.Blocking
import org.koitharu.kotatsu.core.model.LocalMangaSource
import org.koitharu.kotatsu.core.model.isTextSource
import org.koitharu.kotatsu.core.util.AlphanumComparator
import org.koitharu.kotatsu.core.util.MimeTypes
import org.koitharu.kotatsu.core.util.ext.URI_SCHEME_ZIP
import org.koitharu.kotatsu.core.util.ext.isDirectory
import org.koitharu.kotatsu.core.util.ext.isFileUri
import org.koitharu.kotatsu.core.util.ext.isImage
import org.koitharu.kotatsu.core.util.ext.isRegularFile
import org.koitharu.kotatsu.core.util.ext.isZipUri
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.toFileNameSafe
import org.koitharu.kotatsu.core.util.ext.toListSorted
import org.koitharu.kotatsu.local.data.LocalKind
import org.koitharu.kotatsu.local.data.LocalKinds
import org.koitharu.kotatsu.local.data.MangaIndex
import org.koitharu.kotatsu.local.data.hasZipExtension
import org.koitharu.kotatsu.local.data.input.epub.EpubPackage
import org.koitharu.kotatsu.local.data.input.epub.ZipFileEntries
import org.koitharu.kotatsu.local.data.input.pdf.PdfAddress
import org.koitharu.kotatsu.local.data.input.pdf.PdfChapters
import org.koitharu.kotatsu.local.data.input.pdf.PdfOutlineCache
import org.koitharu.kotatsu.local.data.input.pdf.PdfPageRenderer
import org.koitharu.kotatsu.local.data.isEpubBook
import org.koitharu.kotatsu.local.data.isPdfDocument
import org.koitharu.kotatsu.local.data.isZipArchive
import org.koitharu.kotatsu.local.data.output.LocalMangaOutput.Companion.ENTRY_NAME_INDEX
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaPage
import org.koitharu.kotatsu.parsers.model.MangaTag
import org.koitharu.kotatsu.parsers.util.longHashCode
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.parsers.util.toTitleCase
import java.io.File

/**
 * Manga root {dir or zip file}
 * |--- index.json (optional)
 * |--- Page 1.png
 * |--- Page 2.png
 * |---Chapter 1/(dir or zip, optional)
 * |------Page 1.1.png
 * :
 * L--- Page x.png
 *
 * An EPUB (a file named .epub, or a zip whose mimetype entry says so) is a book instead: see [getEpubManga].
 */
class LocalMangaParser(
	private val uri: Uri,
	/** What the pages before the first bookmark of a PDF are called, if the document has no title to give them. */
	private val pdfStartTitle: String = DEFAULT_PDF_START_TITLE,
) {

	constructor(file: File, pdfStartTitle: String = DEFAULT_PDF_START_TITLE) : this(file.toUri(), pdfStartTitle)

	private val rootFile: File = File(uri.schemeSpecificPart)

	suspend fun getManga(withDetails: Boolean): LocalManga = runInterruptible(Dispatchers.IO) {
		if (rootFile.isEpubBook) {
			return@runInterruptible getEpubManga(withDetails)
		}
		if (rootFile.isPdfDocument) {
			return@runInterruptible getPdfManga(withDetails)
		}
		(uri.resolveFsAndPath()).use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			val mangaInfo = index?.getMangaInfo()
			var kind = LocalKind.COMIC
			if (mangaInfo != null) {
				// What the title was saved from, which is gone once its source is replaced by the local one below
				kind = LocalKinds.of(rootFile.name, isEpubBook = false, indexedSourceIsText = mangaInfo.source.isTextSource())
				val coverEntry: Path? = index.getCoverEntry()?.let { rootPath / it }?.takeIf {
					fileSystem.exists(it)
				}
				mangaInfo.copy(
					source = LocalMangaSource,
					url = rootFile.toUri().toString(),
					coverUrl = coverEntry?.let {
						uri.child(it, resolve = true).toString()
					} ?: fileSystem.findFirstImageUri(rootPath)?.toString(),
					largeCoverUrl = null,
					chapters = if (withDetails) {
						mangaInfo.chapters?.mapNotNull { c ->
							val path = index.getChapterFileName(c.id)?.toPath()
							if (path != null && !fileSystem.exists(rootPath / path)) {
								null
							} else {
								c.copy(
									url = path?.let {
										uri.child(it, resolve = false).toString()
									} ?: uri.toString(),
									source = LocalMangaSource,
								)
							}
						}
					} else {
						null
					},
				)
			} else {
				val title = rootFile.name.fileNameToTitle()
				Manga(
					id = rootFile.absolutePath.longHashCode(),
					title = title,
					url = rootFile.toUri().toString(),
					publicUrl = rootFile.toUri().toString(),
					source = LocalMangaSource,
					coverUrl = fileSystem.findFirstImageUri(rootPath)?.toString(),
					chapters = if (withDetails) {
						val chapters = fileSystem.listRecursively(rootPath)
							.mapNotNullTo(HashSet()) { path ->
								when {
									!fileSystem.isRegularFile(path) -> null
									path.isImage() -> path.parent
									hasZipExtension(path.name) -> path
									else -> null
								}
							}.sortedWith(compareBy(AlphanumComparator()) { x -> x.toString() })
						chapters.mapIndexed { i, p ->
							val s = if (p.root == rootPath.root) {
								p.relativeTo(rootPath).toString()
							} else {
								p
							}.toString().removePrefix(Path.DIRECTORY_SEPARATOR)
							MangaChapter(
								id = "$i$s".longHashCode(),
								title = p.userFriendlyName(),
								number = 0f,
								volume = 0,
								source = LocalMangaSource,
								uploadDate = 0L,
								url = uri.child(p.relativeTo(rootPath), resolve = false).toString(),
								scanlator = null,
								branch = null,
							)
						}
					} else {
						null
					},
					altTitles = emptySet(),
					rating = -1f,
					contentRating = null,
					tags = emptySet(),
					state = null,
					authors = emptySet(),
					largeCoverUrl = null,
					description = null,
				)
			}.let { LocalManga(it, rootFile, kind) }
		}
	}

	suspend fun getMangaInfo(): Manga? = runInterruptible(Dispatchers.IO) {
		if (rootFile.isEpubBook || rootFile.isPdfDocument) {
			return@runInterruptible null // a book is never a saved copy of an online title, nor is a PDF
		}
		uri.resolveFsAndPath().use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			index?.getMangaInfo()
		}
	}

	suspend fun getPages(chapter: MangaChapter): List<MangaPage> = runInterruptible(Dispatchers.IO) {
		if (rootFile.isEpubBook) {
			return@runInterruptible getEpubPages()
		}
		if (rootFile.isPdfDocument) {
			return@runInterruptible getPdfPages()
		}
		val chapterUri = chapter.url.toUri().resolve()
		chapterUri.resolveFsAndPath().use { (fileSystem, rootPath) ->
			val index = MangaIndex.read(fileSystem, rootPath / ENTRY_NAME_INDEX)
			val entries = fileSystem.listRecursively(rootPath)
				.filter { fileSystem.isRegularFile(it) }
			if (index != null) {
				val pattern = index.getChapterNamesPattern(chapter)
				entries.filter { x -> x.name.substringBefore('.').matches(pattern) }
			} else {
				val images = entries.filter { x -> x.isImage() && x.parent == rootPath }.toList()
				// A downloaded chapter of a novel, as one archive of a folder (which has no index of its own), is one
				// HTML document and no picture. Documents are pages only then, so that an HTML file left in a comic
				// archive never turns its chapter into text
				images.ifEmpty {
					entries.filter { x -> x.isTextDocument() && x.parent == rootPath }.toList()
				}.asSequence()
			}.toListSorted(compareBy(AlphanumComparator()) { x -> x.toString() })
				.map { x ->
					val entryUri = chapterUri.child(x, resolve = true).toString()
					MangaPage(
						id = entryUri.longHashCode(),
						url = entryUri,
						preview = null,
						source = LocalMangaSource,
					)
				}
		}
	}

	/**
	 * A book is one manga with a chapter for each document of its reading order. Its chapters and its cover are zip
	 * addresses of entries of the book, and a chapter has exactly one page, the document itself, which is text and not
	 * an image. A book that cannot be read at all still lists, under its file name, without chapters.
	 */
	private fun getEpubManga(withDetails: Boolean): LocalManga {
		val book = runCatching { ZipFileEntries(rootFile).use { EpubPackage.parse(it) } }.getOrNull()
		val fileUrl = rootFile.toUri().toString()
		val coverPath = book?.coverPath ?: book?.firstImagePath
		val manga = Manga(
			id = rootFile.absolutePath.longHashCode(),
			title = book?.title ?: rootFile.name.fileNameToTitle(),
			url = fileUrl,
			publicUrl = fileUrl,
			source = LocalMangaSource,
			coverUrl = coverPath?.let { epubEntryUri(it) },
			chapters = if (withDetails) {
				book?.chapters?.mapIndexed { i, chapter ->
					MangaChapter(
						// From the entry and not the position, so that the id outlives a book that is reordered
						id = (rootFile.absolutePath + "!" + chapter.path).longHashCode(),
						title = chapter.title,
						number = (i + 1).toFloat(),
						volume = 0,
						source = LocalMangaSource,
						uploadDate = 0L,
						url = epubEntryUri(chapter.path),
						scanlator = null,
						branch = null,
					)
				}.orEmpty()
			} else {
				null
			},
			altTitles = emptySet(),
			rating = -1f,
			contentRating = null,
			tags = book?.tags.orEmpty().mapTo(LinkedHashSet()) {
				MangaTag(title = it, key = it, source = LocalMangaSource)
			},
			state = null,
			authors = book?.authors.orEmpty().toSet(),
			largeCoverUrl = null,
			description = book?.description,
		)
		return LocalManga(manga, rootFile, LocalKind.BOOK)
	}

	private fun getEpubPages(): List<MangaPage> {
		if (uri.fragment.isNullOrEmpty()) {
			return emptyList()
		}
		val pageUrl = uri.buildUpon().scheme(URI_SCHEME_ZIP).build().toString()
		return listOf(
			MangaPage(
				id = pageUrl.longHashCode(),
				url = pageUrl,
				preview = null,
				source = LocalMangaSource,
			),
		)
	}

	/**
	 * A PDF is one manga whose pages are those of the document, drawn when they are read. Its chapters are the top level
	 * of its outline (its bookmarks) if it has one, and otherwise it is one chapter with every page. The ids come from the
	 * path and, for a page, its index, so they are the same each time the file is listed. A PDF that cannot be opened
	 * still lists, under its name, with no chapter.
	 *
	 * The outline is only read for the details, and once for each version of the file.
	 */
	private fun getPdfManga(withDetails: Boolean): LocalManga {
		val fileUrl = rootFile.toUri().toString()
		val pageCount = if (withDetails) PdfPageRenderer.countPages(rootFile) else 0
		val manga = Manga(
			id = rootFile.absolutePath.longHashCode(),
			title = rootFile.name.fileNameToTitle(),
			url = fileUrl,
			publicUrl = fileUrl,
			source = LocalMangaSource,
			coverUrl = PdfAddress.build(rootFile, 0),
			chapters = if (withDetails) {
				if (pageCount > 0) getPdfChapters(fileUrl, pageCount) else emptyList()
			} else {
				null
			},
			altTitles = emptySet(),
			rating = -1f,
			contentRating = null,
			tags = emptySet(),
			state = null,
			authors = emptySet(),
			largeCoverUrl = null,
			description = null,
		)
		return LocalManga(manga, rootFile, LocalKind.BOOK)
	}

	private fun getPdfChapters(fileUrl: String, pageCount: Int): List<MangaChapter> {
		val outline = PdfOutlineCache.get(rootFile)
		val ranges = outline?.let { PdfChapters.of(it.entries, pageCount, it.title ?: pdfStartTitle) }
		if (ranges == null) {
			// No outline, or one that does not split it: one chapter, as it always was, with the id it always had
			return listOf(
				MangaChapter(
					id = (rootFile.absolutePath + "!pdf").longHashCode(),
					title = rootFile.name.fileNameToTitle(),
					number = 1f,
					volume = 0,
					source = LocalMangaSource,
					uploadDate = 0L,
					url = fileUrl,
					scanlator = null,
					branch = null,
				),
			)
		}
		return ranges.mapIndexed { i, range ->
			MangaChapter(
				// From where the chapter starts, so that a document that gains a bookmark elsewhere keeps the ids of the rest
				id = (rootFile.absolutePath + "!pdf:" + range.first).longHashCode(),
				title = range.title ?: (i + 1).toString(),
				number = (i + 1).toFloat(),
				volume = 0,
				source = LocalMangaSource,
				uploadDate = 0L,
				// The pages are in the address, so that reading a chapter never needs the outline again
				url = fileUrl + "#" + PdfChapters.formatRange(range.first, range.last),
				scanlator = null,
				branch = null,
			)
		}
	}

	private fun getPdfPages(): List<MangaPage> {
		val pageCount = PdfPageRenderer.countPages(rootFile)
		val range = PdfChapters.parseRange(uri.fragment, pageCount) ?: 0 until pageCount
		return range.map { index ->
			val address = PdfAddress.build(rootFile, index)
			MangaPage(
				id = address.longHashCode(),
				url = address,
				preview = null,
				source = LocalMangaSource,
			)
		}
	}

	private fun epubEntryUri(entryPath: String): String = rootFile.toUri().buildUpon()
		.scheme(URI_SCHEME_ZIP)
		.fragment(entryPath)
		.build()
		.toString()

	private fun Uri.child(path: Path, resolve: Boolean): Uri {
		val file = fileFromPath()
		val builder = buildUpon()
		val isZip = isZipUri() || file.isZipArchive
		if (isZip) {
			builder.scheme(URI_SCHEME_ZIP)
		}
		if (isZip || !resolve) {
			builder.fragment(path.toString().removePrefix(Path.DIRECTORY_SEPARATOR))
		} else {
			builder.appendEncodedPath(path.relativeTo(file.toOkioPath()).toString())
		}
		return builder.build()
	}

	private fun FileSystem.findFirstImageUri(
		rootPath: Path,
		recursive: Boolean = false
	): Uri? = runCatchingCancellable {
		val list = list(rootPath)
		for (file in list.sortedWith(compareBy(AlphanumComparator()) { x -> x.name })) {
			if (isRegularFile(file)) {
				if (file.isImage()) {
					return@runCatchingCancellable uri.child(file, resolve = true)
				}
				if (recursive && file.isZip()) {
					openZip(file).use { zipFs ->
						zipFs.findFirstImageUri(Path.DIRECTORY_SEPARATOR.toPath())?.let { subUri ->
							val subPath = subUri.path.orEmpty().removePrefix(uri.path.orEmpty())
								.replace(REGEX_PARENT_PATH_PREFIX, "")
							return@runCatchingCancellable uri.child(file, resolve = true)
								.child(subPath.toPath(), resolve = false)
						}
					}
				}
			} else if (recursive && isDirectory(file)) {
				findFirstImageUri(file, true)?.let {
					return@runCatchingCancellable it
				}
			}
		}
		if (recursive) {
			null
		} else {
			findFirstImageUri(rootPath, recursive = true)
		}
	}.onFailure { e ->
		e.printStackTraceDebug()
	}.getOrNull()

	private fun Path.userFriendlyName(): String = name.substringBeforeLast('.')
		.replace('_', ' ')
		.toTitleCase()

	private class FsAndPath(
		val fileSystem: FileSystem,
		val path: Path,
		private val isCloseable: Boolean,
	) : AutoCloseable {

		override fun close() {
			if (isCloseable) {
				fileSystem.close()
			}
		}

		operator fun component1() = fileSystem

		operator fun component2() = path
	}

	companion object {

		private const val DEFAULT_PDF_START_TITLE = "Start"

		private val REGEX_PARENT_PATH_PREFIX = Regex("^(/\\.\\.)+")

		@Blocking
		fun getOrNull(file: File): LocalMangaParser? = if ((file.isDirectory || file.isZipArchive || file.isPdfDocument) && file.canRead()) {
			LocalMangaParser(file)
		} else {
			null
		}

		suspend fun find(roots: Iterable<File>, manga: Manga): LocalMangaParser? = channelFlow {
			val fileName = manga.title.toFileNameSafe()
			for (root in roots) {
				launch {
					val parser = getOrNull(File(root, fileName)) ?: getOrNull(File(root, "$fileName.cbz"))
						?: getOrNull(File(root, "$fileName.epub"))
					val info = runCatchingCancellable { parser?.getMangaInfo() }.getOrNull()
					if (info?.id == manga.id) {
						send(parser)
					}
				}
			}
		}.flowOn(Dispatchers.Default).firstOrNull()

		private fun Path.isImage(): Boolean = MimeTypes.getMimeTypeFromExtension(name)?.isImage == true

		private fun Path.isZip(): Boolean = hasZipExtension(name)

		private fun Path.isTextDocument(): Boolean = name.substringAfterLast('.', "").lowercase() in TEXT_DOCUMENT_EXTENSIONS

		private val TEXT_DOCUMENT_EXTENSIONS = setOf("html", "xhtml", "htm")

		private fun Uri.resolve(): Uri = if (isFileUri()) {
			val file = toFile()
			if (file.isZipArchive) {
				this
			} else if (file.isDirectory) {
				file.resolve(fragment.orEmpty()).toUri()
			} else {
				this
			}
		} else {
			this
		}

		private fun Uri.fileFromPath(): File = File(requireNotNull(path) { "Uri path is null: $this" })

		@Blocking
		private fun Uri.resolveFsAndPath(): FsAndPath {
			val resolved = resolve()
			return when {
				resolved.isZipUri() -> FsAndPath(
					FileSystem.SYSTEM.openZip(resolved.schemeSpecificPart.toPath()),
					resolved.fragment.orEmpty().toRootedPath(),
					isCloseable = true,
				)

				isFileUri() -> {
					val file = toFile()
					if (file.isZipArchive) {
						FsAndPath(
							FileSystem.SYSTEM.openZip(schemeSpecificPart.toPath()),
							fragment.orEmpty().toRootedPath(),
							isCloseable = true,
						)
					} else {
						FsAndPath(FileSystem.SYSTEM, file.toOkioPath(), isCloseable = false)
					}
				}

				else -> throw IllegalArgumentException("Unsupported uri $resolved")
			}
		}

		private fun String.toRootedPath(): Path = if (startsWith(Path.DIRECTORY_SEPARATOR)) {
			this
		} else {
			Path.DIRECTORY_SEPARATOR + this
		}.toPath()

		private fun String.fileNameToTitle() = substringBeforeLast('.')
			.replace('_', ' ')
			.replaceFirstChar { it.uppercase() }
	}
}
