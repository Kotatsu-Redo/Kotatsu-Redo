package org.koitharu.kotatsu.wrap

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.BuildConfig
import org.koitharu.kotatsu.wrap.domain.SampleWrapStats
import org.koitharu.kotatsu.wrap.ui.share.ShareCardColors
import org.koitharu.kotatsu.wrap.ui.share.WrapShareCard
import org.koitharu.kotatsu.wrap.ui.share.WrapShareImage

/**
 * The Wrap share card is drawn on a real Canvas and handed out through the FileProvider, neither
 * of which the JVM tests can reach. Checked here: the bitmap is full size and actually painted in
 * the Wrap's vivid colours in both light and dark mode, and the written PNG can be read back through the content URI the share
 * intent carries.
 */
@RunWith(AndroidJUnit4::class)
class WrapShareCardTest {

	private val context = InstrumentationRegistry.getInstrumentation().targetContext
	private val stats = SampleWrapStats.build(2026)

	@Test
	fun cardIsFullSizeAndPaintedInTheVividColours() {
		assertNotEquals("dark mode has its own background", ShareCardColors.vivid(false).primary, ShareCardColors.vivid(true).primary)
		for (dark in listOf(false, true)) {
			val colors = ShareCardColors.vivid(dark)
			val bitmap = WrapShareCard.render(context, stats, colors)
			assertEquals(WrapShareCard.WIDTH, bitmap.width)
			assertEquals(WrapShareCard.HEIGHT, bitmap.height)
			assertEquals("background is the card colour", colors.primary, bitmap.getPixel(4, WrapShareCard.HEIGHT / 2))

			var painted = 0
			var samples = 0
			val seen = HashSet<Int>()
			for (y in 0 until bitmap.height step 9) {
				for (x in 0 until bitmap.width step 9) {
					val px = bitmap.getPixel(x, y)
					seen += px
					if (px != colors.primary) painted++
					samples++
				}
			}
			assertTrue("only ${painted * 100 / samples}% of the card is painted", painted * 100 / samples >= 25)
			assertTrue("only ${seen.size} colours", seen.size >= 50)
			// The tiles and the badge really are in the accent colours, not just the background.
			assertTrue(colors.primaryContainer in seen)
			assertTrue(colors.secondaryContainer in seen)
			assertTrue(colors.tertiaryContainer in seen)
			assertTrue(colors.tertiary in seen)
		}
	}

	@Test
	fun topCoverReplacesTheInitials() {
		// A flat colour nothing else on the card uses, so its pixels can only come from the cover.
		val coverColor = 0xFF13F7A1.toInt()
		val cover = Bitmap.createBitmap(480, 720, Bitmap.Config.ARGB_8888).apply { eraseColor(coverColor) }
		val colors = ShareCardColors.vivid(dark = false)
		val withCover = WrapShareCard.render(context, stats, colors, cover)
		val without = WrapShareCard.render(context, stats, colors)

		// Centre of the "Most read" row's cover slot.
		assertEquals("cover drawn in the slot", coverColor, withCover.getPixel(128, 1060))
		assertNotEquals("no cover without one", coverColor, without.getPixel(128, 1060))
		// Rounded: the slot's very corner shows the row behind, not the cover.
		assertNotEquals("corners are rounded", coverColor, withCover.getPixel(87, 1007))
		// The placeholder squircle is gone when the cover is there.
		assertTrue(colors.tertiary !in pixelsOf(withCover))
		assertTrue(colors.tertiary in pixelsOf(without))
	}

	private fun pixelsOf(bitmap: Bitmap): Set<Int> {
		val seen = HashSet<Int>()
		for (y in 0 until bitmap.height step 3) {
			for (x in 0 until bitmap.width step 3) {
				seen += bitmap.getPixel(x, y)
			}
		}
		return seen
	}

	@Test
	fun pngIsReadableThroughTheShareUri() {
		val bitmap = WrapShareCard.render(context, stats, ShareCardColors.vivid(dark = false))
		val file = WrapShareImage.writePng(context, stats.year, bitmap)
		assertEquals("wrap_2026.png", file.name)
		assertTrue(file.length() > 10_000)

		val chooser = WrapShareImage.shareIntent(context, file, stats.year)
		@Suppress("DEPRECATION")
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
		assertNotNull(send)
		assertEquals(Intent.ACTION_SEND, send!!.action)
		assertEquals("image/png", send.type)
		assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
		@Suppress("DEPRECATION")
		val uri = send.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
		assertNotNull(uri)
		assertEquals("${BuildConfig.APPLICATION_ID}.files", uri!!.authority)
		assertEquals(uri, send.clipData?.getItemAt(0)?.uri)

		val decoded = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
		assertEquals(WrapShareCard.WIDTH, decoded.width)
		assertEquals(WrapShareCard.HEIGHT, decoded.height)
	}
}
