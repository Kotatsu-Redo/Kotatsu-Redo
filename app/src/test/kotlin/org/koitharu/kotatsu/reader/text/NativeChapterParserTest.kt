package org.koitharu.kotatsu.reader.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeChapterParserTest {

	@Test
	fun `parses blocks, headings, formatting spans, and strips scripts`() {
		val html = """
			<html lang="en"><body>
				<h1>Chapter One</h1>
				<p>Hello   <b>bold</b> and <i>italic</i><br/>next line.</p>
				<blockquote><p>Quoted <code>code</code></p></blockquote>
				<pre>  keep   spaces
			line2</pre>
				<ul><li>First</li><li>Second</li></ul>
				<hr/>
				<script>alert(1)</script>
			</body></html>
		""".trimIndent()

		val chapter = NativeChapterParser.parse(html)
		assertEquals("en", chapter.language)
		assertEquals(7, chapter.blocks.size)
		assertEquals(BlockKind.HEADING_1, chapter.blocks[0].kind)
		assertEquals("Chapter One", chapter.blocks[0].text)
		assertTrue(chapter.blocks[0].centered)

		val p = chapter.blocks[1]
		assertEquals(BlockKind.PARAGRAPH, p.kind)
		assertEquals("Hello bold and italic\nnext line.", p.text)
		assertTrue(p.spans.any { it.kind == InlineStyleSpan.Kind.BOLD && p.text.substring(it.start, it.end) == "bold" })
		assertTrue(p.spans.any { it.kind == InlineStyleSpan.Kind.ITALIC && p.text.substring(it.start, it.end) == "italic" })

		assertEquals(BlockKind.BLOCKQUOTE, chapter.blocks[2].kind)
		assertEquals(BlockKind.PREFORMATTED, chapter.blocks[3].kind)
		assertTrue(chapter.blocks[3].text.contains("  keep   spaces"))
		assertEquals(BlockKind.LIST_ITEM, chapter.blocks[4].kind)
		assertEquals("First", chapter.blocks[4].text)
		assertEquals(BlockKind.HR, chapter.blocks[6].kind)
	}

	@Test
	fun `resolves remote and epub images and rejects script urls`() {
		val remoteHtml = """
			<html><body>
				<p>Intro <a href="javascript:alert(1)">bad</a> <a href="/next">good</a></p>
				<div><img data-src="/img/pic.jpg"/></div>
			</body></html>
		""".trimIndent()
		val remote = NativeChapterParser.parse(remoteHtml, remotePageUrl = "https://site.example/book/ch1")
		assertEquals(2, remote.blocks.size)
		val links = remote.blocks[0].spans.filter { it.kind == InlineStyleSpan.Kind.LINK }
		assertEquals(1, links.size)
		assertEquals("https://site.example/next", links[0].href)
		assertEquals(BlockKind.IMAGE, remote.blocks[1].kind)
		assertEquals(listOf("https://site.example/img/pic.jpg"), remote.blocks[1].images)

		val epubHtml = """<html><body><div><img src="../images/cover.png"/></div></body></html>"""
		val epub = NativeChapterParser.parse(epubHtml, entryPath = "OEBPS/text/ch01.xhtml")
		assertEquals(listOf("OEBPS/images/cover.png"), epub.blocks[0].images)
	}

	@Test
	fun `extracts same-page footnotes and anchor map`() {
		val html = """
			<html><body>
				<p>See note <a href="#fn1" epub:type="noteref">1</a>.</p>
				<p id="fn1" epub:type="footnote">This is the footnote explanation.</p>
			</body></html>
		""".trimIndent()
		val chapter = NativeChapterParser.parse(html, remotePageUrl = "https://site.example/ch1")
		assertEquals(1, chapter.anchorToBlock["fn1"])
		val note = chapter.footnotesById["fn1"]
		assertNotNull(note)
		assertEquals(1, note!!.blockIndex)
		assertTrue(Footnotes.isFootnoteLink("noteref", null, note.target))
		assertEquals("This is the footnote explanation.", note.text)
		assertFalse(chapter.blocks[0].spans.isEmpty())
	}

	@Test
	fun `paginator findPageIndex maps block and offset to the right page`() {
		val b0 = NativeBlock(0, BlockKind.PARAGRAPH, "0123456789")
		val b1 = NativeBlock(1, BlockKind.PARAGRAPH, "abcdefghij")
		val pages = listOf(
			NativePage(listOf(NativePageSlice(b0, 0, 5, false))),
			NativePage(listOf(NativePageSlice(b0, 5, 10, false), NativePageSlice(b1, 0, 10, false))),
		)
		assertEquals(0, NativeTextPaginator.findPageIndex(pages, 0, 2))
		assertEquals(1, NativeTextPaginator.findPageIndex(pages, 0, 7))
		assertEquals(1, NativeTextPaginator.findPageIndex(pages, 1, 3))
	}

	@Test
	fun `parses ruby furigana annotations cleanly without polluting base text`() {
		val html = """
			<html><body>
				<p><ruby>漢<rp>(</rp><rt>かん</rt><rp>)</rp>字<rp>(</rp><rt>じ</rt><rp>)</rp></ruby>と<ruby>魔法<rt>まほう</rt></ruby></p>
			</body></html>
		""".trimIndent()
		val chapter = NativeChapterParser.parse(html)
		val block = chapter.blocks.single()
		assertEquals("漢字と魔法", block.text)
		val rubies = block.spans.filter { it.kind == InlineStyleSpan.Kind.RUBY }
		assertEquals(3, rubies.size)
		assertEquals("漢" to "かん", block.text.substring(rubies[0].start, rubies[0].end) to rubies[0].rubyText)
		assertEquals("字" to "じ", block.text.substring(rubies[1].start, rubies[1].end) to rubies[1].rubyText)
		assertEquals("魔法" to "まほう", block.text.substring(rubies[2].start, rubies[2].end) to rubies[2].rubyText)
	}

	@Test
	fun `sentence speech queue splits blocks with exact highlight ranges`() {
		val text = "First sentence. Second one! Third?"
		val queue = SpeechQueue.buildBySentence(listOf(text), startBlock = 0)
		assertEquals(3, queue.size)
		assertEquals("First sentence.", text.substring(queue[0].startOffset, queue[0].endOffset + 1))
		assertEquals("Second one!", text.substring(queue[1].startOffset, queue[1].endOffset + 1))
		assertEquals("Third?", text.substring(queue[2].startOffset, queue[2].endOffset + 1))

		val jp = "春が来た。花も咲いた。"
		val jpQueue = SpeechQueue.buildBySentence(listOf(jp), startBlock = 0)
		assertEquals(2, jpQueue.size)
		assertEquals("春が来た。", jp.substring(jpQueue[0].startOffset, jpQueue[0].endOffset + 1))
		assertEquals("花も咲いた。", jp.substring(jpQueue[1].startOffset, jpQueue[1].endOffset + 1))
	}

	@Test
	fun `dictionary and translation parsers handle valid and malformed json`() {
		val dictJson = """[{"word":"ephemeral","phonetic":"/ɪˈfɛmərəl/","meanings":[{"partOfSpeech":"adjective","definitions":[{"definition":"Lasting for a very short time.","example":"Fashions are ephemeral."}]}]}]"""
		val parsedDict = TextLookupHelper.parseDictionaryJson(dictJson)
		assertNotNull(parsedDict)
		assertTrue(parsedDict!!.contains("ephemeral"))
		assertTrue(parsedDict.contains("Lasting for a very short time."))

		val transJson = """[[["Hello world","Bonjour le monde",null,null,10]],null,"fr"]"""
		val parsedTrans = TextLookupHelper.parseTranslateJson(transJson)
		assertNotNull(parsedTrans)
		assertTrue(parsedTrans!!.startsWith("Hello world"))
		assertTrue(parsedTrans.contains("FR →"))
	}

	@Test
	fun `typography and reader behavior settings round-trip through codec`() {
		val custom = TextReaderSettings(
			paragraphSpacingDp = 18,
			firstLineIndent = true,
			showFooter = false,
			showTtsButton = false,
			seamlessChapters = false,
			pageAnimation = TextPageAnimation.FADE,
		)
		val decoded = TextBookSettingsCodec.decode(TextBookSettingsCodec.encode(custom), TextReaderSettings())
		assertEquals(18, decoded.paragraphSpacingDp)
		assertTrue(decoded.firstLineIndent)
		assertFalse(decoded.showFooter)
		assertFalse(decoded.showTtsButton)
		assertFalse(decoded.seamlessChapters)
		assertEquals(TextPageAnimation.FADE, decoded.pageAnimation)
	}

	@Test
	fun speechSanitizerStripsBracketsFootnotesAndSceneBreaks() {
		assertEquals("System: Level Up!", SpeechQueue.sanitizeForSpeech("[System: Level Up!]"))
		assertEquals("He laughed softly.", SpeechQueue.sanitizeForSpeech("He laughed[1] softly[*]."))
		assertEquals("", SpeechQueue.sanitizeForSpeech("*** --- ─── ◇◇◇ ■■"))
		assertEquals("General Precautions", SpeechQueue.sanitizeForSpeech("■ General Precautions"))
		assertEquals("The following", SpeechQueue.sanitizeForSpeech("-The following-"))
		assertEquals("What is this place now?", SpeechQueue.sanitizeForSpeech("What is this place now......?"))
		assertEquals("Upward movement, Buy position", SpeechQueue.sanitizeForSpeech("Upward movement → Buy position"))
		assertEquals("Check the site", SpeechQueue.sanitizeForSpeech("Check the site https://example.com/a/b"))
		val queue = SpeechQueue.buildBySentence(
			listOf("───", "【Notice】 Skill acquired[12].", "***"),
			startBlock = 0,
		)
		assertEquals(1, queue.size)
		assertEquals(1, queue[0].block)
		assertEquals("Notice Skill acquired.", queue[0].text)
	}

	@Test
	fun supertonicVoicesAndLanguageResolution() {
		assertEquals(10, SupertonicVoices.ALL.size)
		assertEquals("supertonic:0", SupertonicVoices.voiceId(0))
		assertEquals("supertonic:9", SupertonicVoices.voiceId(99))
		assertEquals(6, SupertonicVoices.parseSpeakerId("supertonic:6"))
		assertNull(SupertonicVoices.parseSpeakerId("en-us-x-sfg-local"))
		assertEquals("en", SupertonicVoices.resolveLanguage("en-US"))
		assertEquals("fr", SupertonicVoices.resolveLanguage("fr_FR"))
		assertEquals("ja", SupertonicVoices.resolveLanguage("ja-JP"))
		assertEquals("na", SupertonicVoices.resolveLanguage("zh-CN"))
		assertEquals("na", SupertonicVoices.resolveLanguage(null))
	}

	@Test
	fun prosodyEnricherCastsDialogueAndInjectsExpressionTags() {
		val blocks = listOf(
			"I sent the final email and let out a breath of relief.",
			"A middle-aged woman stood in front of the transparent partition, making a scene.",
			"“I’ve been wandering around forever! Why aren’t you answering me?!”",
			"A moment later, I sighed as my fingers swept through empty air.",
			"■ General Precautions",
		)
		val queue = SpeechQueue.buildBySentence(blocks, startBlock = 0)
		// Narrator = Daniel (M5, sid = 9)
		val enriched = SpeechProsodyEnricher.enrich(queue, blocks, narratorSid = 9)
		// Block 0: breath of relief -> <breath>, calm pace, narrator voice (9)
		val b0 = enriched.first { it.block == 0 }
		assertEquals(9, b0.speakerId)
		assertTrue(b0.spokenText.startsWith("<breath> "))
		assertTrue(b0.speedMultiplier < 1.0f)
		// Block 2: quoted dialogue right after "middle-aged woman" -> cast to Olivia (F4, sid = 3), urgent pace on "?!"
		val b2 = enriched.filter { it.block == 2 }
		assertTrue(b2.isNotEmpty())
		assertTrue(b2.all { it.speakerId == 3 })
		assertTrue(b2.any { it.speedMultiplier > 1.0f })
		// Block 3: sighed -> <sigh> (past 3-sentence cooldown!), narrator voice
		val b3 = enriched.first { it.block == 3 }
		assertEquals(9, b3.speakerId)
		assertTrue(b3.spokenText.startsWith("<sigh> "))
		// Block 4: rulebook header -> Jessica announcer (F3, sid = 2), deliberate notice pace
		val b4 = enriched.first { it.block == 4 }
		assertEquals(2, b4.speakerId)
		assertEquals(SpeechMood.NOTICE, b4.mood)
		assertEquals(0.96f, b4.speedMultiplier)

		// False positive guard from Atomic Habits: "see your breath" must NOT trigger <breath>
		assertNull(SpeechProsodyEnricher.detectExpressionTag("The room is cold and you can see your breath."))
		// All 10 official Supertonic 3 tags recognized
		assertEquals("<sad>", SpeechProsodyEnricher.detectExpressionTag("She wept bitterly."))
		assertEquals("<angry>", SpeechProsodyEnricher.detectExpressionTag("He snarled at them."))
		assertEquals("<scream>", SpeechProsodyEnricher.detectExpressionTag("Someone shrieked in the dark."))
		assertEquals("<cough>", SpeechProsodyEnricher.detectExpressionTag("He coughed loudly."))
		assertEquals("<throatclear>", SpeechProsodyEnricher.detectExpressionTag("She cleared her throat."))
		assertEquals("<yawn>", SpeechProsodyEnricher.detectExpressionTag("I stifled a yawn."))

		// Mood decay & hard scene-break reset
		val transitionBlocks = listOf(
			"She wept quietly in the empty room, heartbroken.",
			"“I’m sorry I couldn’t save you.”",
			"The clock ticked on the wall.",
			"Rain tapped against the glass.",
			"The street outside was quiet.",
			"***",
			"The next morning he grinned brightly.",
		)
		val trans = SpeechProsodyEnricher.enrich(SpeechQueue.buildBySentence(transitionBlocks, 0), transitionBlocks, narratorSid = 9)
		assertEquals(SpeechMood.SAD, trans.first { it.block == 0 }.mood)
		assertEquals(SpeechMood.SAD, trans.first { it.block == 1 }.mood) // dialogue inherits SAD cleanly
		assertEquals(SpeechMood.NEUTRAL, trans.first { it.block == 4 }.mood) // decayed cleanly back to NEUTRAL
		assertEquals(SpeechMood.HAPPY, trans.first { it.block == 6 }.mood) // hard reset after *** scene break
	}

	@Test
	fun regularNonFictionBookStaysNeutralWithSingleNarrator() {
		val bookBlocks = listOf(
			"Chapter 1: The Surprising Power of Small Habits",
			"If you can get 1 percent better each day for one year, you will end up thirty-seven times better by the time you are done.",
			"Research shows that habits are the compound interest of self-improvement, and your outcomes are a lagging measure of your habits.",
			"For example, many people feel sad or discouraged when they do not see immediate results after a few weeks of effort.",
			"According to psychologists (2014), behavior change follows a predictable framework built around four clear principles.",
			"FIGURE 1: The Plateau of Latent Potential shows how daily strategy compounds over time.",
			"In other words, you do not rise to the level of your goals; you fall to the level of your systems.",
			"Chapter Summary: Focus on small, repeatable habits rather than dramatic breakthroughs.",
		)
		assertTrue(SpeechProsodyEnricher.isRegularBook(bookBlocks))
		val enriched = SpeechProsodyEnricher.enrich(SpeechQueue.buildBySentence(bookBlocks, 0), bookBlocks, narratorSid = 9)
		assertTrue(enriched.isNotEmpty())
		assertTrue(enriched.all { it.mood == SpeechMood.NEUTRAL })
		assertTrue(enriched.all { it.speakerId == 9 })
		assertTrue(enriched.none { it.spokenText.contains('<') })
	}
}
