package org.koitharu.kotatsu.details.domain

import android.text.Html
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.core.text.getSpans
import androidx.core.text.parseAsHtml
import coil3.request.CachePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.runInterruptible
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.nav.MangaIntent
import org.koitharu.kotatsu.core.network.OfflineInterceptor
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.parser.CachingMangaRepository
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.parser.ParserMangaRepository
import org.koitharu.kotatsu.core.parser.bundle.ParsersUpdater
import org.koitharu.kotatsu.core.ui.model.MangaOverride
import org.koitharu.kotatsu.core.util.ext.sanitize
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.explore.domain.RecoverMangaUseCase
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.exception.NotFoundException
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.parsers.util.recoverNotNull
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.net.UnknownHostException
import javax.inject.Inject

class DetailsLoadUseCase @Inject constructor(
    private val mangaDataRepository: MangaDataRepository,
    private val localMangaRepository: LocalMangaRepository,
    private val mangaRepositoryFactory: MangaRepository.Factory,
    private val recoverUseCase: RecoverMangaUseCase,
    private val imageGetter: Html.ImageGetter,
    private val networkState: NetworkState,
    private val parsersUpdater: ParsersUpdater,
) {

    operator fun invoke(intent: MangaIntent, force: Boolean): Flow<MangaDetails> = flow {
        // A manga being opened, to look at or to read, is one of the moments newer parsers are looked for
        parsersUpdater.onMangaOpened()
        val manga = requireNotNull(mangaDataRepository.resolveIntent(intent, withChapters = true)) {
            "Cannot resolve intent $intent"
        }
        val override = mangaDataRepository.getOverride(manga.id)
        if (manga.isLocal) {
            emit(
                MangaDetails(
                    manga = manga,
                    localManga = null,
                    override = override,
                    description = manga.description?.parseAsHtml(withImages = false),
                    isLoaded = false,
                ),
            )
            loadLocal(manga, override, force)
        } else {
            loadRemote(manga, override, force)
        }
    }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    /**
     * Load local manga + try to load the linked remote one if network is not restricted
     * Suppress any network errors
     */
    private suspend fun FlowCollector<MangaDetails>.loadLocal(manga: Manga, override: MangaOverride?, force: Boolean) {
        val skipNetworkLoad = !force && networkState.isOfflineOrRestricted()
        val localDetails = localMangaRepository.getDetails(manga)
        emit(
            MangaDetails(
                manga = localDetails,
                localManga = null,
                override = override,
                description = localDetails.description?.parseAsHtml(withImages = false),
                isLoaded = skipNetworkLoad,
            ),
        )
        if (skipNetworkLoad) {
            return
        }
        val remoteManga = localMangaRepository.getRemoteManga(manga)
        if (remoteManga == null) {
            emit(
                MangaDetails(
                    manga = localDetails,
                    localManga = null,
                    override = override,
                    description = localDetails.description?.parseAsHtml(withImages = true),
                    isLoaded = true,
                ),
            )
        } else {
            val remoteDetails = getDetails(remoteManga, force).getOrNull()
            val mangaDetails = MangaDetails(
                manga = remoteDetails ?: remoteManga,
                localManga = LocalManga(localDetails),
                override = override,
                description = (remoteDetails ?: localDetails).description?.parseAsHtml(withImages = true),
                isLoaded = true,
            )
            emit(mangaDetails)
            if (remoteDetails != null) {
                mangaDataRepository.updateChapters(mangaDetails.toManga())
                mangaDataRepository.updateCover(remoteDetails)
            }
        }
    }

    /**
     * Load remote manga + saved one if available.
     * Local downloaded copies are checked before the first emission so the reader always opens
     * downloaded chapters from device storage instead of re-fetching pages over the network.
     * Throw network errors after emitting local/cached manga only.
     */
    private suspend fun FlowCollector<MangaDetails>.loadRemote(
        manga: Manga,
        override: MangaOverride?,
        force: Boolean
    ) = coroutineScope {
        val repository = mangaRepositoryFactory.create(manga.source)
        val isPrivateHost = (repository as? ParserMangaRepository)?.domain
            ?.let(OfflineInterceptor::isLocalOrPrivateHost) == true
        if (!force && !isPrivateHost && !networkState.isOnline()) {
            val localManga = localMangaRepository.findSavedManga(manga, withDetails = true)
            val cachedDetails = (repository as? CachingMangaRepository)?.peekDetails(manga)
            val baseManga = cachedDetails ?: manga
            val hasChapters = !baseManga.chapters.isNullOrEmpty() || !localManga?.manga?.chapters.isNullOrEmpty()
            emit(
                MangaDetails(
                    manga = baseManga,
                    localManga = localManga,
                    override = override,
                    description = (baseManga.description ?: localManga?.manga?.description)
                        ?.parseAsHtml(withImages = false),
                    isLoaded = hasChapters,
                ),
            )
            if (!hasChapters) {
                throw UnknownHostException("No internet connection")
            }
            return@coroutineScope
        }
        val remoteDeferred = async {
            getDetails(manga, force)
        }
        val localManga = localMangaRepository.findSavedManga(manga, withDetails = true)
        emit(
            MangaDetails(
                manga = manga,
                localManga = localManga,
                override = override,
                description = (localManga?.manga?.description ?: manga.description)?.parseAsHtml(withImages = false),
                isLoaded = false,
            ),
        )
        val remoteDetails = remoteDeferred.await().getOrThrow()
        val mangaDetails = MangaDetails(
            manga = remoteDetails,
            localManga = localManga,
            override = override,
            description = (remoteDetails.description
                ?: localManga?.manga?.description)?.parseAsHtml(withImages = true),
            isLoaded = true,
        )
        emit(mangaDetails)
        mangaDataRepository.updateChapters(mangaDetails.toManga())
        mangaDataRepository.updateCover(remoteDetails)
    }

    private suspend fun getDetails(seed: Manga, force: Boolean) = runCatchingCancellable {
        val repository = mangaRepositoryFactory.create(seed.source)
        if (repository is CachingMangaRepository) {
            repository.getDetails(seed, if (force) CachePolicy.WRITE_ONLY else CachePolicy.ENABLED)
        } else {
            repository.getDetails(seed)
        }
    }.recoverNotNull { e ->
        if (e is NotFoundException) {
            recoverUseCase(seed)
        } else {
            null
        }
    }

    private suspend fun String.parseAsHtml(withImages: Boolean): CharSequence? = if (withImages) {
        runInterruptible(Dispatchers.IO) {
            parseAsHtml(imageGetter = imageGetter)
        }.filterSpans()
    } else {
        runInterruptible(Dispatchers.Default) {
            parseAsHtml()
        }.filterSpans().sanitize()
    }.trim().nullIfEmpty()

    private fun Spanned.filterSpans(): Spanned {
        val spannable = SpannableString.valueOf(this)
        val spans = spannable.getSpans<ForegroundColorSpan>()
        for (span in spans) {
            spannable.removeSpan(span)
        }
        return spannable
    }
}
