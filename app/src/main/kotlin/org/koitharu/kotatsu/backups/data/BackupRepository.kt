package org.koitharu.kotatsu.backups.data

import android.content.Context
import androidx.collection.ArrayMap
import androidx.room.withTransaction
import dagger.Reusable
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.serializer
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.backups.data.model.BackupIndex
import org.koitharu.kotatsu.backups.data.model.BookmarkBackup
import org.koitharu.kotatsu.backups.data.model.CategoryBackup
import org.koitharu.kotatsu.backups.data.model.FavouriteBackup
import org.koitharu.kotatsu.backups.data.model.DismissedBackup
import org.koitharu.kotatsu.backups.data.model.HiddenImageBackup
import org.koitharu.kotatsu.backups.data.model.HistoryBackup
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backups.data.model.SourceBackup
import org.koitharu.kotatsu.backups.data.model.TagBackup
import org.koitharu.kotatsu.backups.data.model.StatisticBackup
import org.koitharu.kotatsu.backups.data.model.TextBookSettingsBackup
import org.koitharu.kotatsu.backups.data.model.TextHighlightBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestoreProgress
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.filter.data.SavedFiltersRepository
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.discover.data.DiscoverDismissals
import org.koitharu.kotatsu.reader.data.erase.HiddenImagesRepository
import org.koitharu.kotatsu.reader.text.CustomFont
import org.koitharu.kotatsu.reader.text.FontCheck
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@Reusable
class BackupRepository @Inject constructor(
    private val database: MangaDatabase,
    private val settings: AppSettings,
    private val tapGridSettings: TapGridSettings,
    private val mangaSourcesRepository: MangaSourcesRepository,
    private val savedFiltersRepository: SavedFiltersRepository,
    /**
     * Nullable so [org.koitharu.kotatsu.backups.domain.AppBackupAgent] can keep constructing this by
     * hand: a backup agent runs in its own process with no Hilt graph. Dagger ignores the default and
     * injects the real instance; the agent simply omits the identity section.
     */
    private val communitySettings: CommunitySettings? = null,
    /** Nullable for the same reason: a backup agent's has no Hilt graph, and writes an empty section. */
    private val hiddenImages: HiddenImagesRepository? = null,
    /** Nullable for the same reason: a backup agent writes an empty section and restores nothing. */
    private val dismissals: DiscoverDismissals? = null,
    /** Nullable for the same reason: without it the reader's font is neither written nor restored. */
    @ApplicationContext private val context: Context? = null,
) {

    internal companion object {
        private const val KEY_IDENTITY_SECRET = "secret"
        private const val KEY_IDENTITY_NICKNAME = "nickname"
        internal const val RESTORE_BATCH_SIZE = 50

        internal suspend fun <T> Sequence<T>.restoreBatched(
            batchSize: Int = RESTORE_BATCH_SIZE,
            runTransaction: suspend (suspend () -> Unit) -> Unit,
            onItemsProcessed: (suspend (Int) -> Unit)? = null,
            block: suspend (T) -> Unit,
        ): CompositeResult {
            require(batchSize > 0) { "batchSize must be positive: $batchSize" }
            var result = CompositeResult.EMPTY
            var processed = 0
            val batch = ArrayList<T>(batchSize)

            suspend fun flush() {
                if (batch.isEmpty()) return
                val batchResult = runCatchingCancellable {
                    runTransaction {
                        for (item in batch) {
                            block(item)
                        }
                    }
                }
                result += if (batchResult.isSuccess) {
                    CompositeResult.success(batch.size)
                } else if (batch.size == 1) {
                    CompositeResult.failure(batchResult.exceptionOrNull()!!)
                } else {
                    var fallback = CompositeResult.EMPTY
                    for (item in batch) {
                        fallback += runCatchingCancellable {
                            runTransaction {
                                block(item)
                            }
                        }
                    }
                    fallback
                }
                processed += batch.size
                batch.clear()
                onItemsProcessed?.invoke(processed)
            }

            for (item in this) {
                batch.add(item)
                if (batch.size >= batchSize) {
                    flush()
                }
            }
            flush()
            return result
        }

        internal suspend fun <T> Sequence<T>.restoreUnbatched(
            progressInterval: Int = RESTORE_BATCH_SIZE,
            onItemsProcessed: (suspend (Int) -> Unit)? = null,
            block: suspend (T) -> Unit,
        ): CompositeResult {
            require(progressInterval > 0) { "progressInterval must be positive: $progressInterval" }
            var result = CompositeResult.EMPTY
            var processed = 0
            for (item in this) {
                result += runCatchingCancellable {
                    block(item)
                }
                processed++
                if (processed % progressInterval == 0) {
                    onItemsProcessed?.invoke(processed)
                }
            }
            if (processed > 0 && processed % progressInterval != 0) {
                onItemsProcessed?.invoke(processed)
            }
            return result
        }
    }

    private val json = Json {
        allowSpecialFloatingPointValues = true
        coerceInputValues = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        useAlternativeNames = false
    }

    suspend fun createBackup(
        output: ZipOutputStream,
        progress: FlowCollector<Progress>?,
    ) {
        progress?.emit(Progress.INDETERMINATE)
        var commonProgress = Progress(0, BackupSection.entries.size)
        for (section in BackupSection.entries) {
            when (section) {
                BackupSection.INDEX -> output.writeJsonArray(
                    section = BackupSection.INDEX,
                    data = flowOf(BackupIndex()),
                    serializer = serializer(),
                )

                BackupSection.HISTORY -> output.writeJsonArray(
                    section = BackupSection.HISTORY,
                    data = database.getHistoryDao().dump().map { HistoryBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.CATEGORIES -> output.writeJsonArray(
                    section = BackupSection.CATEGORIES,
                    data = database.getFavouriteCategoriesDao().findAll().asFlow().map { CategoryBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.FAVOURITES -> output.writeJsonArray(
                    section = BackupSection.FAVOURITES,
                    data = database.getFavouritesDao().dump().map { FavouriteBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.SETTINGS -> output.writeString(
                    section = BackupSection.SETTINGS,
                    data = dumpSettings(),
                )

                BackupSection.IDENTITY -> output.writeString(
                    section = BackupSection.IDENTITY,
                    data = dumpIdentity(),
                )

                BackupSection.SETTINGS_READER_GRID -> output.writeString(
                    section = BackupSection.SETTINGS_READER_GRID,
                    data = dumpReaderGridSettings(),
                )

                BackupSection.BOOKMARKS -> output.writeJsonArray(
                    section = BackupSection.BOOKMARKS,
                    data = database.getBookmarksDao().dump().map { BookmarkBackup(it.first, it.second) },
                    serializer = serializer(),
                )

                BackupSection.SOURCES -> output.writeJsonArray(
                    section = BackupSection.SOURCES,
                    data = database.getSourcesDao().dumpEnabled().map { SourceBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.SCROBBLING -> output.writeJsonArray(
                    section = BackupSection.SCROBBLING,
                    data = database.getScrobblingDao().dumpEnabled().map { ScrobblingBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.STATS -> output.writeJsonArray(
                    section = BackupSection.STATS,
                    data = database.getStatsDao().dumpEnabled().map { StatisticBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.HIDDEN_IMAGES -> output.writeJsonArray(
                    section = BackupSection.HIDDEN_IMAGES,
                    data = hiddenImages?.dump().orEmpty().asFlow().map { HiddenImageBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.DISMISSED -> output.writeJsonArray(
                    section = BackupSection.DISMISSED,
                    data = dismissals?.get()?.entries.orEmpty().entries.asFlow().map { DismissedBackup.of(it.key, it.value) },
                    serializer = serializer(),
                )

                BackupSection.TEXT_HIGHLIGHTS -> output.writeJsonArray(
                    section = BackupSection.TEXT_HIGHLIGHTS,
                    data = database.getTextHighlightDao().dump().map { TextHighlightBackup(it.first, it.second) },
                    serializer = serializer(),
                )

                BackupSection.TEXT_BOOK_SETTINGS -> output.writeJsonArray(
                    section = BackupSection.TEXT_BOOK_SETTINGS,
                    data = database.getTextBookSettingsDao().dump().map { TextBookSettingsBackup(it.first, it.second) },
                    serializer = serializer(),
                )

                // Only when there is a font: an entry for nothing would offer a restore that restores nothing
                BackupSection.READER_FONT -> context?.filesDir?.let { CustomFont.file(it) }
                    ?.takeIf { CustomFont.version(it) != null }
                    ?.let { output.writeFile(BackupSection.READER_FONT, it) }

                BackupSection.SAVED_FILTERS -> {
                    val sources = mangaSourcesRepository.getEnabledSources()
                    val filters = sources.flatMap { source ->
                        savedFiltersRepository.getAll(source)
                    }
                    output.writeJsonArray(
                        section = BackupSection.SAVED_FILTERS,
                        data = filters.asFlow(),
                        serializer = serializer(),
                    )
                }
            }
            progress?.emit(commonProgress)
            commonProgress++
        }
        progress?.emit(commonProgress)
    }

    suspend fun restoreBackup(
        input: ZipInputStream,
        sections: Set<BackupSection>,
        progress: FlowCollector<RestoreProgress>?,
    ): CompositeResult {
        progress?.emit(RestoreProgress.INDETERMINATE)
        var completedSections = 0
        val totalSections = sections.size
        var entry = input.nextEntry
        var result = CompositeResult.EMPTY
        while (entry != null) {
            val section = BackupSection.of(entry)
            if (section in sections) {
                progress?.emit(RestoreProgress(completedSections, totalSections, section, 0))
                val onItems: (suspend (Int) -> Unit)? = progress?.let { collector ->
                    { count ->
                        collector.emit(RestoreProgress(completedSections, totalSections, section, count))
                    }
                }
                result += when (section) {
                    BackupSection.INDEX -> CompositeResult.EMPTY // useless in our case
                    BackupSection.HISTORY -> input.readJsonArray<HistoryBackup>(serializer()).restoreToDb(onItems) {
                        upsertManga(it.manga)
                        getHistoryDao().upsert(it.toEntity())
                    }

                    BackupSection.CATEGORIES -> input.readJsonArray<CategoryBackup>(serializer()).restoreToDb(onItems) {
                        getFavouriteCategoriesDao().upsert(it.toEntity())
                    }

                    BackupSection.FAVOURITES -> input.readJsonArray<FavouriteBackup>(serializer()).restoreToDb(onItems) {
                        upsertManga(it.manga)
                        getFavouritesDao().upsert(it.toEntity())
                    }

                    BackupSection.SETTINGS -> input.readMap().let {
                        settings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.IDENTITY -> input.readMap().let {
                        restoreIdentity(it)
                        CompositeResult.success()
                    }

                    BackupSection.SETTINGS_READER_GRID -> input.readMap().let {
                        tapGridSettings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.BOOKMARKS -> input.readJsonArray<BookmarkBackup>(serializer()).restoreToDb(onItems) {
                        upsertManga(it.manga, it.tags)
                        getBookmarksDao().upsert(it.bookmarks.map { b -> b.toEntity() })
                    }

                    BackupSection.SOURCES -> input.readJsonArray<SourceBackup>(serializer()).restoreToDb(onItems) {
                        getSourcesDao().upsert(it.toEntity())
                    }

                    BackupSection.SCROBBLING -> input.readJsonArray<ScrobblingBackup>(serializer()).restoreToDb(onItems) {
                        getScrobblingDao().upsert(it.toEntity())
                    }

                    BackupSection.STATS -> input.readJsonArray<StatisticBackup>(serializer()).restoreToDb(onItems) {
                        getStatsDao().upsert(it.toEntity())
                    }

                    BackupSection.SAVED_FILTERS -> input.readJsonArray<PersistableFilter>(serializer())
                        .restoreWithoutTransaction(onItems) {
                            savedFiltersRepository.save(it)
                        }

                    BackupSection.HIDDEN_IMAGES -> input.readJsonArray<HiddenImageBackup>(serializer())
                        .restoreWithoutTransaction(onItems) {
                            hiddenImages?.restore(it.toEntity())
                        }

                    // Merged with what is here: a pass already on this device is kept as it is
                    BackupSection.DISMISSED -> input.readJsonArray<DismissedBackup>(serializer())
                        .restoreWithoutTransaction(onItems) {
                            dismissals?.store?.restore(listOf(it.key to it.entry))
                        }

                    // Merged: what is here already stays, and restoring twice adds nothing
                    BackupSection.TEXT_HIGHLIGHTS -> input.readJsonArray<TextHighlightBackup>(serializer()).restoreToDb(onItems) {
                        upsertManga(it.manga, it.tags)
                        val dao = getTextHighlightDao()
                        val mangaId = it.manga.id
                        val existing = it.highlights.map { h -> h.chapterId }.distinct()
                            .flatMap { chapterId -> dao.findInChapter(mangaId, chapterId) }
                        TextHighlightBackup.newOnes(mangaId, existing, it.highlights).forEach { h -> dao.insert(h) }
                    }

                    // A book's settings are replaced only by newer ones, so restoring twice changes nothing
                    BackupSection.TEXT_BOOK_SETTINGS -> input.readJsonArray<TextBookSettingsBackup>(serializer()).restoreToDb(onItems) {
                        val dao = getTextBookSettingsDao()
                        val mangaId = it.manga.id
                        if (TextBookSettingsBackup.isNewer(dao.find(mangaId)?.updatedAt, it.updatedAt)) {
                            // The tags travel beside the manga row, so they are saved from there
                            val tags = it.tags.map { tag -> tag.toEntity() }
                            getTagsDao().upsert(tags)
                            getMangaDao().upsert(it.manga.toEntity(), tags)
                            dao.upsert(it.toEntity())
                        }
                    }

                    BackupSection.READER_FONT -> restoreFont(input)

                    null -> CompositeResult.EMPTY // skip unknown entries
                }
                completedSections++
                progress?.emit(RestoreProgress(completedSections, totalSections, null, 0))
            }
            input.closeEntry()
            entry = input.nextEntry
        }
        progress?.emit(RestoreProgress(completedSections, totalSections, null, 0))
        return result
    }

    private suspend fun <T> ZipOutputStream.writeJsonArray(
        section: BackupSection,
        data: Flow<T>,
        serializer: SerializationStrategy<T>,
    ) {
        data.onStart {
            putNextEntry(ZipEntry(section.entryName))
            write("[")
        }.onCompletion { error ->
            if (error == null) {
                write("]")
            }
            closeEntry()
            flush()
        }.collectIndexed { index, value ->
            if (index > 0) {
                write(",")
            }
            json.encodeToStream(serializer, value, this)
        }
    }

    /** A raw entry: the file as it is, since a font is bytes and not something to wrap in JSON. */
    private fun ZipOutputStream.writeFile(section: BackupSection, file: File) {
        putNextEntry(ZipEntry(section.entryName))
        try {
            file.inputStream().use { it.copyTo(this) }
        } finally {
            closeEntry()
            flush()
        }
    }

    /**
     * Goes through the same check and temporary-file-then-rename as picking a font does, so that a damaged entry
     * is refused and leaves the font that is there. The install also moves the font's time forward, which is what
     * the reader takes as its version, so the restored font is the one it loads next.
     */
    private suspend fun restoreFont(input: InputStream): CompositeResult {
        val filesDir = context?.filesDir ?: return CompositeResult.EMPTY
        return withContext(Dispatchers.IO) {
            val verdict = try {
                CustomFont.install(input, filesDir)
            } catch (e: IOException) {
                FontCheck.UNREADABLE
            }
            if (verdict == FontCheck.OK) {
                CompositeResult.success()
            } else {
                CompositeResult.failure(IOException("The font in the backup was refused: $verdict"))
            }
        }
    }

    private fun <T> InputStream.readJsonArray(
        serializer: DeserializationStrategy<T>,
    ): Sequence<T> = json.decodeToSequence(this, serializer, DecodeSequenceMode.ARRAY_WRAPPED)

    private fun InputStream.readMap(): Map<String, Any?> {
        val jo = JSONArray(readString()).getJSONObject(0)
        val map = ArrayMap<String, Any?>(jo.length())
        val keys = jo.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = jo.get(key)
        }
        return map
    }

    private fun ZipOutputStream.writeString(
        section: BackupSection,
        data: String,
    ) {
        putNextEntry(ZipEntry(section.entryName))
        try {
            write("[")
            write(data)
            write("]")
        } finally {
            closeEntry()
            flush()
        }
    }

    private fun OutputStream.write(str: String) = write(str.toByteArray())

    private fun InputStream.readString(): String = readBytes().decodeToString()

    /**
     * Only the key and the nickname. Deliberately not `registered` or `nickname_synced`: those
     * describe this install's conversation with the server, and a restored device has to introduce
     * itself again.
     */
    private fun dumpIdentity(): String {
        val json = JSONObject()
        communitySettings?.peekSecret()?.let { json.put(KEY_IDENTITY_SECRET, it) }
        communitySettings?.nickname?.let { json.put(KEY_IDENTITY_NICKNAME, it) }
        return json.toString()
    }

    private fun restoreIdentity(values: Map<String, Any?>) {
        val secret = values[KEY_IDENTITY_SECRET] as? String
        if (secret.isNullOrEmpty()) return
        val community = communitySettings ?: return
        if (!community.adoptSecret(secret)) return
        (values[KEY_IDENTITY_NICKNAME] as? String)?.let { community.nickname = it }

        // A key in the backup is proof this person opted in already and has had a name for months.
        // Asking both questions again is the restore failing to restore: the account comes back but
        // the app behaves as though it had never met them. If the backup predates the nickname being
        // stored, the first sync takes it from the server rather than asking.
        community.isEnabled = true
        community.hasSeenOnboarding = true
    }

    private fun dumpSettings(): String {
        val map = settings.getAllValues().toMutableMap()
        map.remove(AppSettings.KEY_APP_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_LOGIN)
        map.remove(AppSettings.KEY_INCOGNITO_MODE)
        map.remove(AppSettings.KEY_OCR_AI_API_KEY)
        return JSONObject(map).toString()
    }

    private fun dumpReaderGridSettings(): String {
        return JSONObject(tapGridSettings.getAllValues()).toString()
    }

    /**
     * For a backup that keeps the tags beside the manga row. The row itself comes with an empty tag list, and saving
     * that list would clear the tags the title has; with no tags in the backup the ones here are left as they are.
     */
    private suspend fun MangaDatabase.upsertManga(manga: MangaBackup, tags: Set<TagBackup>) {
        if (tags.isEmpty()) {
            getMangaDao().upsert(manga.toEntity())
            return
        }
        val entities = tags.map { it.toEntity() }
        getTagsDao().upsert(entities)
        getMangaDao().upsert(manga.toEntity(), entities)
    }

    private suspend fun MangaDatabase.upsertManga(manga: MangaBackup) {
        val tags = manga.tags.map { it.toEntity() }
        getTagsDao().upsert(tags)
        getMangaDao().upsert(manga.toEntity(), tags)
    }

    private suspend fun <T> Sequence<T>.restoreToDb(
        onItemsProcessed: (suspend (Int) -> Unit)? = null,
        block: suspend MangaDatabase.(T) -> Unit,
    ): CompositeResult = restoreBatched(
        batchSize = RESTORE_BATCH_SIZE,
        runTransaction = { action -> database.withTransaction { action() } },
        onItemsProcessed = onItemsProcessed,
        block = { item -> database.block(item) },
    )

    private suspend fun <T> Sequence<T>.restoreWithoutTransaction(
        onItemsProcessed: (suspend (Int) -> Unit)? = null,
        block: suspend (T) -> Unit,
    ): CompositeResult = restoreUnbatched(
        progressInterval = RESTORE_BATCH_SIZE,
        onItemsProcessed = onItemsProcessed,
        block = block,
    )
}
