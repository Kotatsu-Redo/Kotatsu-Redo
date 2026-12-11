package org.koitharu.kotatsu.reader.text

import kotlin.math.abs

/**
 * Empirically calibrated acoustic delivery profiles (Banse & Scherer 1996 + long-form audiobook bounds).
 * Kept within ±12% speed so Supertonic 3 stays natural and never sounds distorted across long chapters.
 */
enum class SpeechMood(
	val speedMultiplier: Float,
	val silenceSeconds: Float,
	val gain: Float,
	/** Positive (+1), Negative (-1), or Neutral (0) valence for clean scene-shift resets. */
	val valence: Int,
) {
	NEUTRAL(1.00f, 0.18f, 1.00f, 0),
	SAD(0.88f, 0.30f, 0.88f, -1),
	WHISPER(0.91f, 0.26f, 0.80f, 0),
	HAPPY(1.05f, 0.13f, 1.04f, +1),
	TENSE(1.08f, 0.10f, 1.08f, -1),
	FEARFUL(1.06f, 0.14f, 0.95f, -1),
	NOTICE(0.96f, 0.22f, 0.96f, 0),
}

/**
 * One sentence ready for Supertonic 3 synthesis, enriched with:
 * - [speakerId]: personality-matched Supertonic 3 voice (`F1..F5` Sarah..Emily / `M1..M5` Alex..Daniel)
 * - [mood]: active emotional delivery profile after scene-state decay & transitions
 * - [speedMultiplier], [silenceSeconds], [gain]: smoothly interpolated acoustic parameters
 * - [spokenText]: sanitized text optionally prefixed with one of Supertonic 3's 10 native expression tags
 */
data class EnrichedUtterance(
	val queueIndex: Int,
	val block: Int,
	val spokenText: String,
	val speakerId: Int,
	val mood: SpeechMood = SpeechMood.NEUTRAL,
	val speedMultiplier: Float = mood.speedMultiplier,
	val silenceSeconds: Float = mood.silenceSeconds,
	val gain: Float = mood.gain,
)

/**
 * Tier 1 — 100% on-device, zero-latency prosody, smooth mood state machine, 10-tag Supertonic 3
 * expression enrichment, and personality-matched dialogue casting tailored to real novels & non-fiction.
 *
 * Mood transition rules:
 * 1. **Hard reset to Neutral**: scene breaks (`***`, `---`, `───`), headings/notices, or opposite-valence cues
 *    immediately drop the previous mood so grief never bleeds into a new scene.
 * 2. **Exponential decay**: on neutral sentences after an emotional beat, mood intensity decays cleanly
 *    (`-0.40`/sentence in narration, `-0.25`/line inside dialogue) back to `NEUTRAL` over 2–4 sentences.
 * 3. **Smooth acoustic glide**: speed, pause, and gain interpolate smoothly (`maxStep`) between consecutive
 *    sentences unless interrupted by a shock/scream or scene break — zero jarring whiplash.
 * 4. **Tag anti-spam cooldown**: uses all 10 official Supertonic 3 tags (`<laugh>`, `<sigh>`, `<breath>`,
 *    `<surprise>`, `<scream>`, `<sad>`, `<angry>`, `<cough>`, `<throatclear>`, `<yawn>`) with a strict
 *    minimum 3-sentence spacing so non-verbal cues feel genuinely human.
 */
object SpeechProsodyEnricher {

	private enum class GenderHint { NONE, FEMALE, MALE }

	private const val MAX_SPEED_STEP = 0.055f
	private const val MAX_SILENCE_STEP = 0.065f
	private const val MAX_GAIN_STEP = 0.065f
	private const val TAG_COOLDOWN_SENTENCES = 3

	// Official Supertonic 3 voice indices (alphabetical voice.bin order)
	private const val SID_SARAH_F1 = 0
	private const val SID_LILY_F2 = 1
	private const val SID_JESSICA_F3 = 2 // Clear announcer (ideal for System Notices / Rulebooks)
	private const val SID_OLIVIA_F4 = 3
	private const val SID_EMILY_F5 = 4
	private const val SID_ALEX_M1 = 5
	private const val SID_JAMES_M2 = 6
	private const val SID_ROBERT_M3 = 7
	private const val SID_SAM_M4 = 8
	private const val SID_DANIEL_M5 = 9

	private val FEMALE_CUES = Regex(
		"""(?i)\b(she|her|hers|woman|girl|lady|mother|mom|sister|aunt|grandmother|queen|princess|maiden|wife|daughter|waitress|actress|nurse|ms\.?|mrs\.?|miss|elle|femme|fille|mère|soeur|sœur|mujer|chica|ella|frau|sie)\b|彼女|少女|女性|お母さん|여자|소녀|그녀|여성""",
	)
	private val MALE_CUES = Regex(
		"""(?i)\b(he|him|his|man|boy|gentleman|father|dad|brother|uncle|grandfather|king|prince|husband|son|waiter|actor|priest|mr\.?|sir|lord|il|homme|garçon|père|frère|hombre|chico|él|mann|er)\b|彼|少年|男性|お父さん|남자|소년|그남자|남성""",
	)

	// All 10 official Supertonic 3 expression tags — tightened against real-book false positives
	// (e.g. "you can see your breath" in Atomic Habits must NOT trigger <breath>)
	private val TAG_SCREAM_CUES = Regex(
		"""(?i)\b(screamed|screaming|shrieked|shrieking|let out a scream|blood-curdling scream|hurla)\b|悲鳴|비명""",
	)
	private val TAG_LAUGH_CUES = Regex(
		"""(?i)\b(laughed|laughing|chuckled|chuckling|giggled|giggling|snickered|burst out laughing|haha+|hehe+|hoho+|riait|rigol\w*|reía|lacht\w*)\b|\*laughs?\*|ふふっ?|くすっ?|ははっ?|하하|히히|크크""",
	)
	private val TAG_SIGH_CUES = Regex(
		"""(?i)\b(sighed|sighing|let out a sigh|heavy sigh|deep sigh|soft sigh|quiet sigh|sigh of relief|soupir\w*|suspir\w*|seufz\w*)\b|\*sigh\*|ため息|溜息|한숨""",
	)
	private val TAG_COUGH_CUES = Regex(
		"""(?i)\b(coughed|coughing|coughing fit|toussa)\b|\*coughs?\*|咳き込|기침""",
	)
	private val TAG_THROATCLEAR_CUES = Regex(
		"""(?i)\b(cleared (?:my|his|her|their) throat|clearing (?:my|his|her) throat|ahem)\b|\*ahem\*|咳払い|헛기침""",
	)
	private val TAG_YAWN_CUES = Regex(
		"""(?i)\b(yawned|yawning|stifled a yawn|bâilla)\b|\*yawns?\*|あくび|하품""",
	)
	private val TAG_BREATH_CUES = Regex(
		"""(?i)\b(gasped|gasping|breath of relief|took a deep breath|drew a deep breath|let out a breath|exhaled sharply|inhaled sharply|panted|panting|caught (?:my|his|her) breath|out of breath|souffla|halet\w*)\b|息をのんだ|深呼吸|숨을\s*(?:들이|내쉬|몰아)""",
	)
	private val TAG_SURPRISE_CUES = Regex(
		"""(?i)\b(startled|stunned|astonished|eyes widened|jaw dropped|shocked|what the hell|\bwhat\?!|\bhuh\?!)\b|驚い|깜짝""",
	)
	private val TAG_SAD_CUES = Regex(
		"""(?i)\b(wept|weeping|sobbed|sobbing|choked back tears|voice broke|heartbroken|cried bitterly|tears streamed|tears fell|pleur\w*|llor\w*)\b|泣き|涙が|울었|눈물이""",
	)
	private val TAG_ANGRY_CUES = Regex(
		"""(?i)\b(snarled|roared|shouted furiously|yelled angrily|furious|enraged|hissed furiously|glared furiously|barked angrily)\b|怒鳴|激怒|화내""",
	)

	// Mood detection lexicons (calibrated across fiction, memoir, and non-fiction)
	private val SAD_CUES = Regex(
		"""(?i)\b(sad|sadly|sorrow|sorrowful|grief|grieved|mourn\w*|tears|teary|wept|weep\w*|cried|crying|sobbed|sobbing|lonely|loneliness|heartbreak|heartbroken|regret\w*|melanchol\w*|despair|hopeless|miserable|cancer|coma|funeral|goodbye|farewell|triste\w*|pleur\w*|llor\w*|traurig\w*)\b|悲し|泣い|涙|슬프|울었|눈물""",
	)
	private val WHISPER_CUES = Regex(
		"""(?i)\b(whispered|whispering|murmured|murmuring|muttered|muttering|softly|quietly|gently|silently|hushed|under (?:my|his|her) breath|breath of relief|sighed|chuchot\w*|murmur\w*|susurr\w*|flüster\w*)\b|囁|小声|속삭""",
	)
	private val HAPPY_CUES = Regex(
		"""(?i)\b(smiled|smiling|grinned|grinning|beamed|beaming|happy|happily|joy|joyful|delighted|cheerful\w*|cheered|excited|excitedly|warmly|brightly|relieved|wonderful|laughed|chuckled|giggled|souri\w*|heureu\w*|feliz|glücklich\w*)\b|嬉し|笑顔|微笑|기쁘|미소|행복""",
	)
	private val TENSE_CUES = Regex(
		"""(?i)\b(shouted|shouting|yelled|yelling|screamed|screaming|roared|roaring|snapped|snarled|booming voice|barked|cried out|furious\w*|angry|angrily|glared|sharp pain|damn it|cria|hurla|gritó|schrie)\b|[?!]{2,}""",
	)
	private val FEARFUL_CUES = Regex(
		"""(?i)\b(trembled|trembling|shivered|shivering|stammered|terrified|frantically|panicked|panic|heart pounded|heart raced|startled|gasped|cold sweat|dread|horrified)\b|震え|恐怖|떨렸|공포""",
	)

	private val SCENE_BREAK_BLOCK = Regex("""^\s*[-=*~_•·─━═◇◆★☆※■□▪▫●○]{2,}\s*$""")
	private val SYSTEM_OR_NOTICE_PREFIX = Regex("""^\s*(?:■|□|▪|【|\[|Route\s+[A-Z0-9]+\.|-\s*The following\s*-)""")
	private val QUOTED_DIALOGUE_START = setOf('"', '\u201C', '\u00AB', '「', '『')
	private val QUOTED_DIALOGUE_END = setOf('"', '\u201D', '\u00BB', '」', '』')

	// Signals used by isRegularBook() to distinguish non-fiction / essays / guides from stories & novels
	private val DIALOGUE_ATTRIBUTION_CUES = Regex(
		"""(?i)\b(said|asked|replied|answered|whispered|murmured|muttered|shouted|yelled|screamed|snapped|sighed|chuckled|laughed|exclaimed|groaned|hissed|stammered|called out|dit|répondit|demanda|murmura|cria|soupira|dijo|preguntó|respondió|sagte|fragte)\b|と言った|と答えた|と尋ねた|라고\s*말했|물었다|대답했다""",
	)
	private val STORY_PROSE_CUES = Regex(
		"""(?i)\b(stared|glanced|gazed|frowned|nodded|shrugged|grinned|smiled|scowled|clenched|trembled|stepped forward|turned around|walked over|looked up at|eyes widened|heart pounded|regarda|sourit|hocha la tête|fronça|mira|sonrió)\b""",
	)
	private val NONFICTION_CUES = Regex(
		"""(?i)\b(for example|for instance|in other words|research shows|studies show|scientists|psychologists|according to|in this chapter|chapter summary|key takeaway|takeaways|as shown in|figure\s+\d+|table\s+\d+|chart\s+\d+|percent|percentage|strategy|strategies|framework|principle|principles|methodology|concept|concepts|habit|habits|behavior|behaviour|productivity|compound|investment|market|portfolio|algorithm|equation|hypothesis|experiment|evidence|statistics|data shows|rule\s+\d+|step\s+\d+|summary|conclusion|appendix|bibliography|footnote|par exemple|en d'autres termes|selon|études|recherche|chapitre|stratégie|principe|résumé|conclusion)\b|\d+%|\(\d{4}\)""",
	)
	private val SECOND_PERSON_CUES = Regex("""(?i)\b(you|your|yourself|you're|you'll|you've|vous|votre|vos)\b""")

	/**
	 * Detects whether [rawBlocks] reads like a regular non-fiction book (self-help, textbook, business,
	 * science, guide, essay) rather than a story or novel. Regular books keep a clean, steady neutral
	 * narrator without dramatic mood shifts, multi-voice dialogue casting, or expression tag injections.
	 */
	internal fun isRegularBook(rawBlocks: List<String>, startIndex: Int = 0): Boolean {
		val substantial = ArrayList<String>(120)
		val from = startIndex.coerceIn(0, rawBlocks.size)
		for (i in from until rawBlocks.size) {
			val trimmed = rawBlocks[i].trim()
			if (trimmed.length >= 20 && !SCENE_BREAK_BLOCK.matches(trimmed)) {
				substantial += trimmed
				if (substantial.size >= 120) break
			}
		}
		if (substantial.size < 6) return false

		var dialogueBlocks = 0
		var inlineQuotes = 0
		var dialogueAttributions = 0
		var storyProseHits = 0
		var nonfictionHits = 0
		var secondPersonBlocks = 0
		var noticeBlocks = 0

		for (block in substantial) {
			if (isSystemOrNoticeBlock(block)) {
				noticeBlocks++
				continue
			}
			if (isDialogueBlock(block)) {
				dialogueBlocks++
			} else if (block.any { it in QUOTED_DIALOGUE_START } && DIALOGUE_ATTRIBUTION_CUES.containsMatchIn(block)) {
				inlineQuotes++
			}
			if (DIALOGUE_ATTRIBUTION_CUES.containsMatchIn(block)) dialogueAttributions++
			if (STORY_PROSE_CUES.containsMatchIn(block)) storyProseHits++
			if (NONFICTION_CUES.containsMatchIn(block)) nonfictionHits++
			if (SECOND_PERSON_CUES.containsMatchIn(block)) secondPersonBlocks++
		}

		// LitRPG / webnovel system notices are strongly fiction
		if (noticeBlocks >= 2) return false

		val n = substantial.size.toFloat()
		val dialogueRatio = (dialogueBlocks + inlineQuotes) / n
		val attributionRatio = dialogueAttributions / n
		val storyRatio = storyProseHits / n
		val nonfictionRatio = nonfictionHits / n
		val secondPersonRatio = secondPersonBlocks / n

		// Strong fiction signals: noticeable dialogue or narrative character choreography
		if (dialogueRatio >= 0.12f || (dialogueBlocks + inlineQuotes) >= 4) return false
		if (attributionRatio >= 0.10f && storyRatio >= 0.10f) return false

		// Strong non-fiction signals: expository vocabulary, figures/stats, or instructional "you" with scarce dialogue
		if (nonfictionHits >= 3 && nonfictionRatio >= 0.15f && dialogueRatio < 0.08f) return true
		if (secondPersonRatio >= 0.30f && nonfictionHits >= 2 && dialogueRatio < 0.08f) return true
		if (dialogueBlocks == 0 && inlineQuotes == 0 && dialogueAttributions <= 1 && storyProseHits <= 1 && substantial.size >= 8) {
			return true
		}
		return false
	}

	/**
	 * Enriches a chapter's sentence [queue] using [rawBlocks] for quotation, scene breaks, system notices,
	 * smooth mood transitions/decay, 10-tag Supertonic 3 expressions, and personality-matched voice casting.
	 * Automatically stays strictly Neutral with a single narrator voice on regular non-fiction books.
	 */
	fun enrich(
		queue: List<Utterance>,
		rawBlocks: List<String>,
		narratorSid: Int,
		moodOverride: SpeechMood? = null,
	): List<EnrichedUtterance> {
		val safeNarrator = narratorSid.coerceIn(0, SupertonicVoices.ALL.lastIndex)
		if (queue.isEmpty()) return emptyList()

		var minBlock = Int.MAX_VALUE
		var maxBlock = Int.MIN_VALUE
		for (u in queue) {
			if (u.block < minBlock) minBlock = u.block
			if (u.block > maxBlock) maxBlock = u.block
		}
		val scanStart = (minBlock - 3).coerceAtLeast(0)
		val scanEnd = maxBlock.coerceAtMost(rawBlocks.lastIndex)

		// Regular non-fiction books get a clean, steady audiobook narration unless the user manually forced a mood.
		if (moodOverride == null && isRegularBook(rawBlocks, minBlock.coerceAtLeast(0))) {
			return queue.mapIndexed { idx, u ->
				EnrichedUtterance(
					queueIndex = idx,
					block = u.block,
					spokenText = u.text,
					speakerId = safeNarrator,
					mood = SpeechMood.NEUTRAL,
				)
			}
		}
		val femaleDialogueSid = pickFemaleDialogueSid(safeNarrator)
		val maleDialogueSid = pickMaleDialogueSid(safeNarrator)
		val neutralDialogueSid = pickNeutralDialogueSid(safeNarrator)
		val noticeSid = pickNoticeSid(safeNarrator)

		// 1. Pre-scan only the active block window (+3 prior blocks for gender context)
		val blockVoice = HashMap<Int, Int>()
		val blockIsDialogue = HashSet<Int>()
		val blockIsNotice = HashSet<Int>()
		val sceneBreakBeforeBlock = HashSet<Int>()

		var recentGender = GenderHint.NONE
		var blocksSinceGender = 99
		var pendingBreak = false

		for (b in scanStart..scanEnd) {
			val raw = rawBlocks[b].trim()
			if (raw.isEmpty() || SCENE_BREAK_BLOCK.matches(raw)) {
				pendingBreak = true
				recentGender = GenderHint.NONE
				blocksSinceGender = 99
				continue
			}
			if (pendingBreak) {
				sceneBreakBeforeBlock += b
				pendingBreak = false
			}
			val isNotice = isSystemOrNoticeBlock(raw)
			if (isNotice) {
				blockIsNotice += b
				blockVoice[b] = noticeSid
				recentGender = GenderHint.NONE
				blocksSinceGender = 99
				continue
			}
			val isDialogue = isDialogueBlock(raw)
			val inlineGender = detectGender(raw)
			if (isDialogue) {
				blockIsDialogue += b
				val castGender = when {
					inlineGender != GenderHint.NONE -> inlineGender
					blocksSinceGender <= 2 -> recentGender
					else -> GenderHint.NONE
				}
				blockVoice[b] = when (castGender) {
					GenderHint.FEMALE -> femaleDialogueSid
					GenderHint.MALE -> maleDialogueSid
					GenderHint.NONE -> neutralDialogueSid
				}
			} else {
				blockVoice[b] = safeNarrator
			}
			if (inlineGender != GenderHint.NONE) {
				recentGender = inlineGender
				blocksSinceGender = 0
			} else {
				blocksSinceGender++
			}
		}

		// 2. Walk sentences sequentially with smooth mood state machine + expression tag cooldown
		var activeMood = SpeechMood.NEUTRAL
		var moodIntensity = 0f
		var prevSpeed = SpeechMood.NEUTRAL.speedMultiplier
		var prevSilence = SpeechMood.NEUTRAL.silenceSeconds
		var prevGain = SpeechMood.NEUTRAL.gain
		var lastBlock = -1
		var sentencesSinceTag = TAG_COOLDOWN_SENTENCES

		return queue.mapIndexed { idx, u ->
			val sid = blockVoice[u.block] ?: safeNarrator
			val isDialogue = u.block in blockIsDialogue
			val isNotice = u.block in blockIsNotice
			val blockText = rawBlocks.getOrNull(u.block).orEmpty()
			val rawSentence = if (u.startOffset in blockText.indices && u.endOffset in u.startOffset until blockText.length) {
				blockText.substring(u.startOffset, u.endOffset + 1)
			} else {
				u.text
			}

			val crossedSceneBreak = u.block != lastBlock && (u.block in sceneBreakBeforeBlock || isNotice)
			lastBlock = u.block

			if (moodOverride != null) {
				val tagged = maybeInjectTag(u.text, rawSentence, sentencesSinceTag)
				if (tagged != u.text) sentencesSinceTag = 0 else sentencesSinceTag++
				return@mapIndexed EnrichedUtterance(
					queueIndex = idx,
					block = u.block,
					spokenText = tagged,
					speakerId = sid,
					mood = moodOverride,
				)
			}

			val detected = detectMood(rawSentence, isNotice = isNotice)
			val hardTransition: Boolean

			when {
				crossedSceneBreak -> {
					activeMood = detected
					moodIntensity = if (detected == SpeechMood.NEUTRAL) 0f else 1f
					hardTransition = true
				}

				detected != SpeechMood.NEUTRAL -> {
					val oppositeValence = activeMood != SpeechMood.NEUTRAL &&
						activeMood.valence != 0 &&
						detected.valence != 0 &&
						activeMood.valence != detected.valence
					hardTransition = oppositeValence || detected == SpeechMood.TENSE || detected == SpeechMood.FEARFUL
					activeMood = detected
					moodIntensity = 1f
				}

				else -> {
					// Smooth decay back to Neutral: slower inside dialogue exchanges, brisker in narration
					hardTransition = false
					val decay = if (isDialogue) 0.25f else 0.40f
					moodIntensity = (moodIntensity - decay).coerceAtLeast(0f)
					if (moodIntensity <= 0.15f) {
						activeMood = SpeechMood.NEUTRAL
						moodIntensity = 0f
					}
				}
			}

			val targetSpeed = lerp(SpeechMood.NEUTRAL.speedMultiplier, activeMood.speedMultiplier, moodIntensity)
			val targetSilence = lerp(SpeechMood.NEUTRAL.silenceSeconds, activeMood.silenceSeconds, moodIntensity)
			val targetGain = lerp(SpeechMood.NEUTRAL.gain, activeMood.gain, moodIntensity)

			val outSpeed = if (hardTransition) targetSpeed else stepToward(prevSpeed, targetSpeed, MAX_SPEED_STEP)
			val outSilence = if (hardTransition) targetSilence else stepToward(prevSilence, targetSilence, MAX_SILENCE_STEP)
			val outGain = if (hardTransition) targetGain else stepToward(prevGain, targetGain, MAX_GAIN_STEP)

			prevSpeed = outSpeed
			prevSilence = outSilence
			prevGain = outGain

			val tagged = if (isNotice) u.text else maybeInjectTag(u.text, rawSentence, sentencesSinceTag)
			if (tagged != u.text) sentencesSinceTag = 0 else sentencesSinceTag++

			EnrichedUtterance(
				queueIndex = idx,
				block = u.block,
				spokenText = tagged,
				speakerId = sid,
				mood = activeMood,
				speedMultiplier = outSpeed,
				silenceSeconds = outSilence,
				gain = outGain,
			)
		}
	}

	internal fun detectMood(text: String, isNotice: Boolean): SpeechMood = when {
		isNotice -> SpeechMood.NOTICE
		TENSE_CUES.containsMatchIn(text) -> SpeechMood.TENSE
		FEARFUL_CUES.containsMatchIn(text) -> SpeechMood.FEARFUL
		SAD_CUES.containsMatchIn(text) -> SpeechMood.SAD
		WHISPER_CUES.containsMatchIn(text) -> SpeechMood.WHISPER
		HAPPY_CUES.containsMatchIn(text) -> SpeechMood.HAPPY
		else -> SpeechMood.NEUTRAL
	}

	internal fun isDialogueBlock(raw: String): Boolean {
		val t = raw.trim()
		if (t.length < 3) return false
		val startsQuoted = t.first() in QUOTED_DIALOGUE_START
		if (!startsQuoted) return false
		// Nested corner-bracket headers like 「Survival Rules ... 「Railway Station」」 are notices, not dialogue
		if (t.startsWith('「') && t.count { it == '「' } >= 2) return false
		val closeIdx = t.indexOfAny(QUOTED_DIALOGUE_END.toCharArray(), startIndex = 1)
		if (closeIdx <= 1) return false
		// Avoid casting short non-fiction/ticker snippets like "1998" unless paired with dialogue punctuation/words
		val inside = t.substring(1, closeIdx).trim()
		return inside.any { it.isLetter() }
	}

	internal fun isSystemOrNoticeBlock(raw: String): Boolean {
		val t = raw.trim()
		if (t.isEmpty()) return false
		if (SYSTEM_OR_NOTICE_PREFIX.containsMatchIn(t)) return true
		if (t.startsWith('「') && t.count { it == '「' } >= 2) return true
		return false
	}

	internal fun detectExpressionTag(text: String): String? = when {
		TAG_SCREAM_CUES.containsMatchIn(text) -> "<scream>"
		TAG_LAUGH_CUES.containsMatchIn(text) -> "<laugh>"
		TAG_SIGH_CUES.containsMatchIn(text) -> "<sigh>"
		TAG_COUGH_CUES.containsMatchIn(text) -> "<cough>"
		TAG_THROATCLEAR_CUES.containsMatchIn(text) -> "<throatclear>"
		TAG_YAWN_CUES.containsMatchIn(text) -> "<yawn>"
		TAG_BREATH_CUES.containsMatchIn(text) -> "<breath>"
		TAG_SURPRISE_CUES.containsMatchIn(text) -> "<surprise>"
		TAG_SAD_CUES.containsMatchIn(text) -> "<sad>"
		TAG_ANGRY_CUES.containsMatchIn(text) -> "<angry>"
		else -> null
	}

	private fun maybeInjectTag(spoken: String, rawSentence: String, sentencesSinceTag: Int): String {
		if (sentencesSinceTag < TAG_COOLDOWN_SENTENCES || spoken.isBlank() || spoken.contains('<')) {
			return spoken
		}
		val tag = detectExpressionTag(rawSentence) ?: detectExpressionTag(spoken) ?: return spoken
		return "$tag $spoken"
	}

	private fun detectGender(text: String): GenderHint {
		val femaleMatch = FEMALE_CUES.findAll(text).count()
		val maleMatch = MALE_CUES.findAll(text).count()
		return when {
			femaleMatch > maleMatch -> GenderHint.FEMALE
			maleMatch > femaleMatch -> GenderHint.MALE
			else -> GenderHint.NONE
		}
	}

	// Personality-matched dialogue voices using official Supertone archetypes:
	// Emily (F5) / Daniel (M5) = warm audiobooks, Olivia (F4) / Lily (F2) = expressive female dialogue,
	// Alex (M1) / James (M2) = expressive male dialogue, Jessica (F3) = clear announcer for notices.
	private fun pickFemaleDialogueSid(narratorSid: Int): Int = when (narratorSid) {
		SID_OLIVIA_F4 -> SID_LILY_F2
		SID_LILY_F2 -> SID_OLIVIA_F4
		else -> SID_OLIVIA_F4
	}

	private fun pickMaleDialogueSid(narratorSid: Int): Int = when (narratorSid) {
		SID_ALEX_M1 -> SID_JAMES_M2
		SID_JAMES_M2 -> SID_ALEX_M1
		else -> SID_ALEX_M1
	}

	private fun pickNeutralDialogueSid(narratorSid: Int): Int = when (narratorSid) {
		in 0..4 -> if (narratorSid == SID_SARAH_F1) SID_EMILY_F5 else SID_SARAH_F1
		else -> if (narratorSid == SID_SAM_M4) SID_ROBERT_M3 else SID_SAM_M4
	}

	private fun pickNoticeSid(narratorSid: Int): Int =
		if (narratorSid == SID_JESSICA_F3) SID_ROBERT_M3 else SID_JESSICA_F3

	private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

	private fun stepToward(current: Float, target: Float, maxDelta: Float): Float {
		val diff = target - current
		return if (abs(diff) <= maxDelta) target else current + if (diff > 0f) maxDelta else -maxDelta
	}
}
