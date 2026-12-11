package org.koitharu.kotatsu.core.image

import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.Options
import coil3.size.Dimension
import org.koitharu.kotatsu.local.data.input.pdf.PdfAddress
import org.koitharu.kotatsu.local.data.input.pdf.PdfPageRenderer
import javax.inject.Inject
import coil3.Uri as CoilUri

/** Draws a page of a PDF, by its [PdfAddress], for covers and thumbnails: smaller than for reading. */
class PdfPageFetcher(
	private val address: String,
	private val options: Options,
	private val renderer: PdfPageRenderer,
) : Fetcher {

	override suspend fun fetch(): FetchResult {
		val (file, page) = requireNotNull(PdfAddress.parse(address)) { "Bad PDF address $address" }
		val requested = (options.size.width as? Dimension.Pixels)?.px
		val width = (requested ?: DEFAULT_WIDTH).coerceIn(MIN_WIDTH, MAX_WIDTH)
		val bitmap = renderer.render(file, page, width)
		return ImageFetchResult(
			image = bitmap.asImage(),
			isSampled = false,
			dataSource = DataSource.DISK,
		)
	}

	class Factory @Inject constructor(
		private val renderer: PdfPageRenderer,
	) : Fetcher.Factory<CoilUri> {

		override fun create(data: CoilUri, options: Options, imageLoader: ImageLoader): Fetcher? {
			val address = data.toString()
			return if (PdfAddress.isPdfAddress(address)) {
				PdfPageFetcher(address, options, renderer)
			} else {
				null
			}
		}
	}

	private companion object {

		const val DEFAULT_WIDTH = 600
		const val MIN_WIDTH = 100
		const val MAX_WIDTH = 1200
	}
}
