package org.koitharu.kotatsu.reader.text

import android.webkit.JavascriptInterface

/**
 * What the chapter's script can call, as `window.KRBridge`. These run on a WebView thread; the callbacks are expected to
 * hop to the main thread themselves. The page is untrusted, so the callbacks must not trust the values blindly.
 */
class TextReaderBridge(
	private val onReady: () -> Unit,
	private val onReport: (block: Int, offset: Int, atEnd: Boolean) -> Unit,
	private val onPrev: () -> Unit,
	private val onPrevAtEnd: () -> Unit,
	private val onNext: () -> Unit,
	private val onTap: (fraction: Float) -> Unit,
	private val onAutoscrollEnded: () -> Unit,
	private val onLink: (facts: String) -> Unit,
	private val onHighlightTapped: (id: String) -> Unit,
) {

	/** Called as soon as the chapter DOM and script are parsed, without waiting for image subresources. */
	@JavascriptInterface
	fun ready() = onReady()

	@JavascriptInterface
	fun report(block: Int, offset: Int, atEnd: Boolean) = onReport(block, offset, atEnd)

	@JavascriptInterface
	fun prev() = onPrev()

	/** Turning back past the first page: the previous chapter, at its last page. */
	@JavascriptInterface
	fun prevAtEnd() = onPrevAtEnd()

	@JavascriptInterface
	fun next() = onNext()

	@JavascriptInterface
	fun tap(fraction: Double) = onTap(fraction.toFloat())

	/** The script stopped autoscrolling by itself, as the end of the chapter was reached. */
	@JavascriptInterface
	fun autoscrollEnded() = onAutoscrollEnded()

	/** A link of the page was tapped; [facts] is a JSON text about it, see `linkFacts` in the script. */
	@JavascriptInterface
	fun link(facts: String) = onLink(facts)

	/** A highlight was tapped; [id] is the one the script was given for it. */
	@JavascriptInterface
	fun highlightTapped(id: String) = onHighlightTapped(id)

	companion object {
		const val NAME = "KRBridge"
	}
}
