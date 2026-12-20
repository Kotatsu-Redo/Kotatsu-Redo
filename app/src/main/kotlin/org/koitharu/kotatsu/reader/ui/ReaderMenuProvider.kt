package org.koitharu.kotatsu.reader.ui

import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.core.view.MenuProvider
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.reader.ocr.OcrModelManager

class ReaderMenuProvider(
	private val viewModel: ReaderViewModel,
	private val onHiddenImages: () -> Unit,
	private val onOcrTranslate: () -> Unit,
	private val onOcrTranslatePage: () -> Unit,
) : MenuProvider {

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_reader, menu)
		val supported = OcrModelManager.isSupportedOnDevice()
		menu.findItem(R.id.action_ocr_translate)?.isVisible = supported
		menu.findItem(R.id.action_ocr_translate_page)?.isVisible = supported
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		return when (menuItem.itemId) {
			R.id.action_info -> {
				// TODO
				true
			}

			R.id.action_ocr_translate -> {
				onOcrTranslate()
				true
			}

			R.id.action_ocr_translate_page -> {
				onOcrTranslatePage()
				true
			}

			// Right where a mistake is noticed: the page it went from is what brings it to mind
			R.id.action_hidden_images -> {
				onHiddenImages()
				true
			}

			else -> false
		}
	}
}
