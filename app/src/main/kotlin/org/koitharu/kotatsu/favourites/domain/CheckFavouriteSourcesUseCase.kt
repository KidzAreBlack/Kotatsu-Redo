package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.exceptions.CloudFlareException
import org.koitharu.kotatsu.core.exceptions.InteractiveActionRequiredException
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

/**
 * Tries every source the favourites are from, by loading one of its favourites, and remembers those that fail, so
 * "Hide broken sources" can leave their favourites out. A source is otherwise taken as broken only once it is
 * marked so, or the feed failed on its manga, and neither happens for a site that went down yesterday.
 *
 * A source asking for a captcha or another step in a browser is not broken: it works again once the user does it.
 */
class CheckFavouriteSourcesUseCase @Inject constructor(
	private val favouritesRepository: FavouritesRepository,
	private val repositoryFactory: MangaRepository.Factory,
	private val settings: AppSettings,
) {

	suspend operator fun invoke(): SourcesCheck = coroutineScope {
		val samples = favouritesRepository
			.observeAll(ListSortOrder.ALPHABETIC, emptySet(), Int.MAX_VALUE)
			.first()
			.filterNot { it.isLocal }
			.distinctBy { it.source }
		val semaphore = Semaphore(MAX_PARALLEL)
		val results = samples.map { manga ->
			async {
				semaphore.withPermit { manga.source to check(manga) }
			}
		}.awaitAll()
		val broken = results.filter { it.second == SourceState.BROKEN }.map { it.first }
		val needAction = results.filter { it.second == SourceState.NEEDS_ACTION }.map { it.first }
		settings.favoritesBrokenSources = broken.mapTo(HashSet()) { it.name }
		SourcesCheck(checked = results.size, broken = broken, needAction = needAction)
	}

	private suspend fun check(manga: Manga): SourceState = runCatchingCancellable {
		// OrNull: a timeout must fail this source, not cancel the whole check
		withTimeoutOrNull(TIMEOUT_MS) {
			repositoryFactory.create(manga.source).getDetails(manga)
		} != null
	}.fold(
		onSuccess = { loaded -> if (loaded) SourceState.WORKING else SourceState.BROKEN },
		onFailure = { e ->
			if (e is CloudFlareException || e is InteractiveActionRequiredException) {
				SourceState.NEEDS_ACTION
			} else {
				SourceState.BROKEN
			}
		},
	)

	private enum class SourceState { WORKING, BROKEN, NEEDS_ACTION }

	private companion object {

		const val MAX_PARALLEL = 4
		const val TIMEOUT_MS = 30_000L
	}
}

/**
 * [checked] sources were tried: [broken] failed and are now hidden with broken sources; [needAction] ask for a captcha
 * or another step, and are not.
 */
data class SourcesCheck(
	val checked: Int,
	val broken: List<MangaSource>,
	val needAction: List<MangaSource>,
)
