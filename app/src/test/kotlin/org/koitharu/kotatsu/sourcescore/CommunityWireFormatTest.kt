package org.koitharu.kotatsu.sourcescore

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koitharu.kotatsu.sourcescore.data.ApiErrorDto
import org.koitharu.kotatsu.sourcescore.data.AvatarRequest
import org.koitharu.kotatsu.sourcescore.data.CommentDto
import org.koitharu.kotatsu.sourcescore.data.CommentPageDto
import org.koitharu.kotatsu.sourcescore.data.FingerprintDto
import org.koitharu.kotatsu.sourcescore.data.IdentityResponse
import org.koitharu.kotatsu.sourcescore.data.NotificationsResponse
import org.koitharu.kotatsu.sourcescore.data.PassRequest
import org.koitharu.kotatsu.sourcescore.data.PassResponse
import org.koitharu.kotatsu.sourcescore.data.communityJson
import org.koitharu.kotatsu.sourcescore.data.ScoresResponse
import org.koitharu.kotatsu.sourcescore.data.SimilarWorksResponse
import org.koitharu.kotatsu.sourcescore.data.VoteRequest
import org.koitharu.kotatsu.sourcescore.ui.threadOrdered

/**
 * The contract with the community server, pinned against its actual output.
 *
 * These payloads are copied verbatim from a live `kotatsuredo-server`. The two repositories are
 * built and deployed separately, so nothing but a test like this notices when a field is renamed on
 * one side - and the failure mode without it is silent: `ignoreUnknownKeys` turns a renamed field
 * into a default value and the feature quietly shows nothing.
 */
class CommunityWireFormatTest {

	private val json = Json { ignoreUnknownKeys = true }

	@Test
	fun `a page from a server too old to send rules still decodes`() {
		val page = json.decodeFromString<CommentPageDto>("""{"comments":[],"total":0}""")
		assertEquals(10, page.rules.minLength)
	}

	@Test
	fun `a comment page decodes`() {
		val payload = """
			{"comments":[{"id":"277","work_id":"309","depth":0,"author":"anon#jlsm",
			"body":"The art in this chapter is genuinely spectacular.","is_spoiler":false,"lang":"en",
			"created_at":"2026-09-10T20:26:02.727388Z","up":1,"down":0,"score":0.2065433,"my_vote":1,
			"is_mine":false,"deleted":false},{"id":"278","work_id":"309","parent_id":"277","depth":1,
			"author":"anon#ze3r","body":"Agreed.","is_spoiler":false,"lang":"fr",
			"created_at":"2026-09-10T20:26:02.748189Z","up":0,"down":0,"score":0.0,"my_vote":0,
			"is_mine":true,"deleted":false}],"total":2,"by_language":{"en":1,"fr":1},
			"rules":{"min_length":10,"max_length":4000}}
		""".trimIndent().replace("\n", "")

		val page = json.decodeFromString<CommentPageDto>(payload)
		assertEquals(2, page.total)
		assertEquals(mapOf("en" to 1, "fr" to 1), page.byLanguage)
		// The server owns the limits. If this stops decoding the app silently falls back to its own
		// number and starts refusing comments the server would have accepted.
		assertEquals(10, page.rules.minLength)
		assertEquals(4000, page.rules.maxLength)

		val root = page.comments.first()
		assertEquals("277", root.id)
		assertEquals(1, root.myVote)
		assertFalse(root.isMine)
		assertNull(root.parentId)

		val reply = page.comments.last()
		assertEquals("277", reply.parentId)
		assertEquals(1, reply.depth)
		assertTrue(reply.isMine)
	}

	@Test
	fun `unordered recursive replies are grouped under ranked roots chronologically`() {
		fun comment(id: String, parent: String? = null, at: String) = CommentDto(
			id = id,
			workId = "1",
			parentId = parent,
			depth = if (parent == null) 0 else 1,
			createdAt = at,
		)

		val rankedSecond = comment("root-2", at = "2026-09-02T00:00:00Z")
		val rankedFirst = comment("root-1", at = "2026-09-01T00:00:00Z")
		val ordered = listOf(
			rankedSecond,
			rankedFirst,
			comment("late-1", "root-1", "2026-09-04T00:00:00Z"),
			comment("child-2", "root-2", "2026-09-05T00:00:00Z"),
			comment("early-1", "root-1", "2026-09-03T00:00:00Z"),
		).threadOrdered()

		assertEquals(
			listOf("root-2", "child-2", "root-1", "early-1", "late-1"),
			ordered.map(CommentDto::id),
		)
	}

	@Test
	fun `a tombstone decodes as empty rather than missing`() {
		// A deleted comment keeps its place in the thread so the replies under it still make sense,
		// and carries nothing else - the adapter relies on `deleted` rather than on an empty body.
		val payload = """
			{"id":"12","work_id":"9","depth":0,"author":"","body":"","is_spoiler":false,
			"created_at":"2026-09-10T20:26:02Z","up":0,"down":0,"score":0.0,"my_vote":0,
			"is_mine":false,"deleted":true}
		""".trimIndent().replace("\n", "")

		val comment = json.decodeFromString<CommentDto>(payload)
		assertTrue(comment.deleted)
		assertEquals("", comment.body)
	}

	/**
	 * The rejection the app has to explain.
	 *
	 * `term` is the user's own word, echoed back untranslated, and `block_id` is what the "this was
	 * wrong" button reports against. Losing either turns a helpful message into "something failed".
	 */
	@Test
	fun `a filter rejection carries the term, the rules link and the block id`() {
		val payload = """
			{"error":"filter_blocked","term":"shit","tier":"profanity",
			"rules_url":"https://example.invalid/rules","block_id":"42"}
		""".trimIndent().replace("\n", "")

		val error = json.decodeFromString<ApiErrorDto>(payload)
		assertEquals(ApiErrorDto.FILTER_BLOCKED, error.error)
		assertEquals("shit", error.term)
		assertEquals("42", error.blockId)
		assertEquals("https://example.invalid/rules", error.rulesUrl)
	}

	@Test
	fun `the other rejections the sheet switches on decode`() {
		assertEquals(20, json.decodeFromString<ApiErrorDto>("""{"error":"too_short","min":20}""").min)
		assertEquals(
			ApiErrorDto.CHAIN_DEPTH_EXCEEDED,
			json.decodeFromString<ApiErrorDto>("""{"error":"chain_depth_exceeded"}""").error,
		)
		assertEquals(
			900L,
			json.decodeFromString<ApiErrorDto>(
				"""{"error":"rate_limited","retry_after_s":900,"limit":"comments"}""",
			).retryAfterSeconds,
		)
		assertEquals(
			ApiErrorDto.BANNED,
			json.decodeFromString<ApiErrorDto>("""{"error":"banned"}""").error,
		)
	}

	@Test
	fun `notifications carry the cursor that stops a reply being announced twice`() {
		val payload = """
			{"replies":[{"comment_id":"278","work_id":"309","parent_id":"277","author":"anon#ze3r",
			"preview":"Agreed, the linework is superb.","created_at":"2026-09-10T20:26:02.748189Z"}],
			"cursor":"2026-09-10T20:26:02.748189Z"}
		""".trimIndent().replace("\n", "")

		val response = json.decodeFromString<NotificationsResponse>(payload)
		assertEquals(1, response.replies.size)
		assertEquals("277", response.replies.single().parentId)
		// UTC with a `Z`, never a numeric offset: the cursor goes straight back as a query parameter,
		// and `+02:00` would arrive decoded as a space.
		assertTrue(response.cursor.endsWith("Z"))
	}

	@Test
	fun `scores from a server with per-operation figures still decode`() {
		// Verbatim from community.kotatsuredo.app on 2026-10-16, after `ops` and
		// `median_stability_by_op` were added: an app that knows neither must read the rest unchanged.
		val response = json.decodeFromString<ScoresResponse>(
			"""{"region":"EU","generated_at":"2026-09-25T04:12:02.120968Z","median_composite":0.5060413,""" +
				""""median_stability":0.38847902,"median_stability_by_op":{},"sources":[{"source":"ATSUMOE",""" +
				""""stability":0.97463256,"popularity":0.9886357,"composite":0.97930026,"samples":1212,"ops":{}}]}""",
		)
		assertEquals("EU", response.region)
		assertEquals("ATSUMOE", response.sources.single().source)
		assertEquals(1212, response.sources.single().samples)
	}

	/**
	 * The similar-works answer, from both `/v1/works/{id}/similar` and the anonymous
	 * `/v1/public/similar`, in the server's encoding: defaults written out, nulls left out - so a
	 * work with no known year or type arrives without those keys at all.
	 */
	@Test
	fun `similar works decode, including a work the server knows little about`() {
		val payload = """
			{"work_id":"309","similar":[{"work_id":"412","title":"Solo Leveling","year":2018,
			"content_type":"manhwa","nsfw":false,"genres":["action","fantasy"],"shared_genres":2,
			"score":1.84,"sources":[{"source":"MANGADEX","key":"/title/7f3c","reporters":3,
			"last_seen":"2026-10-15","verified":true}]},{"work_id":"77","title":"Untitled","nsfw":false,
			"genres":[],"shared_genres":0,"score":0.4,"sources":[]}]}
		""".trimIndent().replace("\n", "")

		val response = json.decodeFromString<SimilarWorksResponse>(payload)
		assertEquals("309", response.workId)
		val first = response.similar.first()
		assertEquals("412", first.workId)
		assertEquals(listOf("action", "fantasy"), first.genres)
		// The key is what the app fetches the manga by, so it must survive exactly.
		assertEquals("/title/7f3c", first.sources.single().key)
		assertEquals("2026-10-15", first.sources.single().lastSeen)
		assertTrue(first.sources.single().verified)
		val sparse = response.similar.last()
		assertNull(sparse.year)
		assertNull(sparse.contentType)
		assertTrue(sparse.sources.isEmpty())
	}

	@Test
	fun `a vote says whether withdrawing it restores the one it replaced`() {
		// As CommunityApi encodes it: defaults written out, so the server never has to guess.
		val encoder = Json { encodeDefaults = true }
		assertEquals("""{"value":0,"restore_previous":true}""", encoder.encodeToString(VoteRequest(0, restorePrevious = true)))
		assertEquals("""{"value":1,"restore_previous":false}""", encoder.encodeToString(VoteRequest(1)))
	}

	@Test
	fun `source score response keeps the server generation timestamp`() {
		val response = json.decodeFromString<ScoresResponse>(
			"""{"region":"EU","generated_at":"2026-09-15T12:00:00Z","median_composite":0.6,"median_stability":0.7,"sources":[]}""",
		)

		assertEquals("2026-09-15T12:00:00Z", response.generatedAt)
	}

	@Test
	fun `a pass is encoded the way the server reads it`() {
		// As CommunityApi encodes it: defaults written out, except the work id, which is left out when not known
		val encoder = communityJson
		assertEquals(
			"""{"work_id":"309","source":"MANGADEX","key":"/title/abc","passed":true}""",
			encoder.encodeToString(PassRequest(workId = "309", source = "MANGADEX", key = "/title/abc", passed = true)),
		)
		assertEquals(
			"""{"source":"MANGADEX","key":"/title/abc","passed":false}""",
			encoder.encodeToString(PassRequest(source = "MANGADEX", key = "/title/abc", passed = false)),
		)
	}

	@Test
	fun `the answer to a pass decodes, with or without a work`() {
		val known = communityJson.decodeFromString<PassResponse>("""{"work_id":"309","recorded":true}""")
		assertEquals("309", known.workId)
		assertTrue(known.recorded)

		val unknown = communityJson.decodeFromString<PassResponse>("""{"work_id":null,"recorded":false}""")
		assertNull(unknown.workId)
		assertFalse(unknown.recorded)
	}

	@Test
	fun `similar works decode optional Stage 2 reasons, relation and creators with legacy defaults`() {
		val payload = """
			{"work_id":"100","similar":[
				{"work_id":"201","title":"Sequel Work","score":2.9,"sources":[],
				"reasons":["co_read","same_creator"],"relation":"sequel","creators":["a1b2c3d4"]},
				{"work_id":"202","title":"Legacy Work","score":1.1,"sources":[]}
			]}
		""".trimIndent().replace("\n", "")
		val response = communityJson.decodeFromString<SimilarWorksResponse>(payload)
		val rich = response.similar.first()
		assertEquals(listOf("co_read", "same_creator"), rich.reasons)
		assertEquals("sequel", rich.relation)
		assertEquals(listOf("a1b2c3d4"), rich.creators)

		val legacy = response.similar.last()
		assertTrue(legacy.reasons.isEmpty())
		assertNull(legacy.relation)
		assertTrue(legacy.creators.isEmpty())
	}

	@Test
	fun `fingerprint encodes alt_titles and authors`() {
		val encoded = communityJson.encodeToString(
			FingerprintDto(
				source = "MANGADEX",
				key = "/title/1",
				title = "Main",
				altTitles = listOf("Alt 1", "Alt 2"),
				authors = listOf("Author A", "Author B"),
			),
		)
		assertTrue(encoded.contains(""""alt_titles":["Alt 1","Alt 2"]"""))
		assertTrue(encoded.contains(""""authors":["Author A","Author B"]"""))
	}

	@Test
	fun `avatar fields decode from identity, comments, and notifications with legacy null defaults`() {
		val identity = communityJson.decodeFromString<IdentityResponse>(
			"""{"user_id":"u1","nickname":"raph","display_name":"raph#u1","tier":1,"is_supporter":true,"avatar":"koto1:00000"}""",
		)
		assertEquals("koto1:00000", identity.avatar)

		val legacyIdentity = communityJson.decodeFromString<IdentityResponse>(
			"""{"user_id":"u1","nickname":"raph","display_name":"raph#u1","tier":1}""",
		)
		assertNull(legacyIdentity.avatar)

		val comment = communityJson.decodeFromString<CommentDto>(
			"""{"id":"1","work_id":"2","author":"raph#u1","body":"hello world","avatar":"gfolk1:1120310"}""",
		)
		assertEquals("gfolk1:1120310", comment.avatar)

		assertEquals("""{"avatar":"gcat1:1001000"}""", communityJson.encodeToString(AvatarRequest("gcat1:1001000")))

		val supporterIdentity = communityJson.decodeFromString<IdentityResponse>(
			"""{"user_id":"u2","nickname":"king","display_name":"king#u2","tier":2,"is_supporter":true,"avatar":"koto1:50031","avatar_v2":"koto1:70034+c1+f2"}""",
		)
		assertEquals("koto1:50031", supporterIdentity.avatar)
		assertEquals("koto1:70034+c1+f2", supporterIdentity.avatarV2)
		assertEquals("koto1:70034+c1+f2", supporterIdentity.effectiveAvatar)

		val supporterComment = communityJson.decodeFromString<CommentDto>(
			"""{"id":"2","work_id":"2","author":"king#u2","body":"hello world","is_supporter":false,"avatar":"koto1:10012","avatar_v2":"koto1:60012+c1+f1"}""",
		)
		assertEquals("koto1:60012+c1+f1", supporterComment.effectiveAvatar)

		val forbidden = communityJson.decodeFromString<ApiErrorDto>(
			"""{"error":"forbidden","required":"supporter"}""",
		)
		assertEquals(ApiErrorDto.FORBIDDEN, forbidden.error)
		assertEquals("supporter", forbidden.required)
	}
}
