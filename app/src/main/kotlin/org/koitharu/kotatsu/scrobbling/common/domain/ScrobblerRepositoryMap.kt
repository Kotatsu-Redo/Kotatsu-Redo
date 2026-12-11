package org.koitharu.kotatsu.scrobbling.common.domain

import org.koitharu.kotatsu.scrobbling.anilist.data.AniListRepository
import org.koitharu.kotatsu.scrobbling.comick.data.ComickRepository
import org.koitharu.kotatsu.scrobbling.common.data.ScrobblerRepository
import org.koitharu.kotatsu.scrobbling.common.domain.model.ScrobblerService
import org.koitharu.kotatsu.scrobbling.hardcover.data.HardcoverRepository
import org.koitharu.kotatsu.scrobbling.kitsu.data.KitsuRepository
import org.koitharu.kotatsu.scrobbling.mal.data.MALRepository
import org.koitharu.kotatsu.scrobbling.mangabaka.data.MangaBakaRepository
import org.koitharu.kotatsu.scrobbling.mock.data.MockScrobblerRepository
import org.koitharu.kotatsu.scrobbling.shikimori.data.ShikimoriRepository
import javax.inject.Inject
import javax.inject.Provider

class ScrobblerRepositoryMap @Inject constructor(
	private val shikimoriRepository: Provider<ShikimoriRepository>,
	private val aniListRepository: Provider<AniListRepository>,
	private val malRepository: Provider<MALRepository>,
	private val kitsuRepository: Provider<KitsuRepository>,
	private val comickRepository: Provider<ComickRepository>,
	private val mangaBakaRepository: Provider<MangaBakaRepository>,
	private val hardcoverRepository: Provider<HardcoverRepository>,
	private val mockRepository: Provider<MockScrobblerRepository>,
) {

	operator fun get(scrobblerService: ScrobblerService): ScrobblerRepository = when (scrobblerService) {
		ScrobblerService.SHIKIMORI -> shikimoriRepository
		ScrobblerService.ANILIST -> aniListRepository
		ScrobblerService.MAL -> malRepository
		ScrobblerService.KITSU -> kitsuRepository
		ScrobblerService.COMICK -> comickRepository
		ScrobblerService.MANGABAKA -> mangaBakaRepository
		ScrobblerService.HARDCOVER -> hardcoverRepository
		ScrobblerService.MOCK -> mockRepository
	}.get()
}
