package org.koitharu.kotatsu.wrap.ui.share

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.wrap.domain.WrapStats
import java.io.File
import java.io.IOException

/**
 * Renders the share card once per story (the summary slide shows it, both share buttons send it)
 * and hands it to other apps as a PNG through the app's FileProvider. [cover] fetches the #1
 * series' cover; the card waits for it at most [COVER_WAIT_MILLIS] and otherwise shows initials.
 * A card without its cover is not kept, so a later share tries the cover again.
 */
class WrapShareImage(
	private val context: Context,
	private val stats: WrapStats,
	private val colors: ShareCardColors,
	private val cover: (suspend () -> Bitmap?)? = null,
) {

	private val mutex = Mutex()
	private var bitmap: Bitmap? = null

	suspend fun bitmap(): Bitmap = mutex.withLock {
		bitmap ?: run {
			val art = cover?.let { withTimeoutOrNull(COVER_WAIT_MILLIS) { it() } }
			val rendered = withContext(Dispatchers.Default) {
				WrapShareCard.render(context, stats, colors, art)
			}
			if (art != null || cover == null) {
				bitmap = rendered
			}
			rendered
		}
	}

	/**
	 * Writes the PNG to `cache/share/` and opens the system share sheet on it. A failure (no app to
	 * share to, cache not writable) shows a short message instead of crashing the story.
	 */
	suspend fun share() {
		try {
			val image = bitmap()
			val file = withContext(Dispatchers.IO) { writePng(context, stats.year, image) }
			context.startActivity(shareIntent(context, file, stats.year))
		} catch (e: ActivityNotFoundException) {
			Toast.makeText(context, R.string.operation_not_supported, Toast.LENGTH_SHORT).show()
		} catch (e: IOException) {
			Toast.makeText(context, R.string.error_occurred, Toast.LENGTH_SHORT).show()
		}
	}

	companion object {

		const val COVER_WAIT_MILLIS = 6_000L

		fun writePng(context: Context, year: Int, bitmap: Bitmap): File {
			val dir = File(context.cacheDir, "share").apply { mkdirs() }
			val file = File(dir, "wrap_$year.png")
			file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
			return file
		}

		fun uriFor(context: Context, file: File): Uri =
			FileProvider.getUriForFile(context, "${BuildConfig.APPLICATION_ID}.files", file)

		fun shareIntent(context: Context, file: File, year: Int): Intent {
			val uri = uriFor(context, file)
			val title = "My $year Reading Wrap"
			val send = Intent(Intent.ACTION_SEND)
				.setType("image/png")
				.putExtra(Intent.EXTRA_STREAM, uri)
				.putExtra(Intent.EXTRA_TITLE, title)
				.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			// ClipData gives the share sheet its preview and carries the read grant to the target.
			send.clipData = ClipData.newRawUri(title, uri)
			return Intent.createChooser(send, title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		}
	}
}
