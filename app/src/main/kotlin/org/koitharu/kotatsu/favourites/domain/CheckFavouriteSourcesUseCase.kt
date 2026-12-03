package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.koitharu.kotatsu.core.model.UnknownMangaSource
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.parser.MangaRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.isContentNotFound
import org.koitharu.kotatsu.core.util.ext.isSourceUnreachable
import org.koitharu.kotatsu.core.util.ext.isUserActionRequired
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import java.io.InterruptedIOException
import javax.inject.Inject

/**
 * Tries every source the favourites are from, by loading its favourites, and remembers those that fail, so
 * "Hide broken sources" can leave their favourites out, and the feed skips them. A source is otherwise taken as
 * broken only once it is marked so, or the feed failed on it, and neither happens for a site that went down
 * yesterday.
 *
 * Judged as the feed does: a source that can not be reached is broken at once; one whose manga fails otherwise is
 * tried with a second, as that one manga may be gone from a source that works. A captcha or a sign-in to do in the
 * browser is not broken: the source works once it is done.
 */
class CheckFavouriteSourcesUseCase @Inject constructor(
	private val favouritesRepository: FavouritesRepository,
	private val repositoryFactory: MangaRepository.Factory,
	private val settings: AppSettings,
	private val networkState: NetworkState,
) {

	suspend operator fun invoke(): SourcesCheck {
		if (!networkState.value) {
			// Every source would fail, and all be hidden
			return SourcesCheck(checked = 0, broken = emptyList(), needAction = emptyList(), isSaved = false)
		}
		val samples = favouritesRepository
			.observeAll(ListSortOrder.ALPHABETIC, emptySet(), Int.MAX_VALUE)
			.first()
			// Local ones need no site; sources no longer in the app are hidden as missing already
			.filterNot { it.isLocal || it.source == UnknownMangaSource }
			.groupBy { it.source }
			.mapValues { (_, manga) -> manga.take(SAMPLES_PER_SOURCE) }
		val results = coroutineScope {
			val semaphore = Semaphore(MAX_PARALLEL)
			samples.map { (source, manga) ->
				async {
					semaphore.withPermit { source to check(manga) }
				}
			}.awaitAll()
		}
		val broken = results.filter { it.second == SourceState.BROKEN }.map { it.first }
		val needAction = results.filter { it.second == SourceState.NEEDS_ACTION }.map { it.first }
		// As the feed: when most fail at once, the connection is the likelier cause than all of them
		val isSaved = results.size < MIN_SOURCES_FOR_SANITY || broken.size * 2 <= results.size
		if (isSaved) {
			settings.favoritesBrokenSources = broken.mapTo(HashSet()) { it.name }
		}
		return SourcesCheck(checked = results.size, broken = broken, needAction = needAction, isSaved = isSaved)
	}

	/** [samples] of a source, tried in turn until one tells whether the source works. */
	private suspend fun check(samples: List<Manga>): SourceState {
		for ((index, manga) in samples.withIndex()) {
			val error = tryLoad(manga) ?: return SourceState.WORKING
			when {
				error.isUserActionRequired() -> return SourceState.NEEDS_ACTION
				error.isSourceUnreachable() -> return SourceState.BROKEN
				// The site answered that this one is gone: the source works
				error.isContentNotFound() -> return SourceState.WORKING
				index == samples.lastIndex -> return SourceState.BROKEN
				// Else maybe only this manga: try the next
			}
		}
		return SourceState.BROKEN
	}

	/** Why [manga] could not be loaded, or null if it was. */
	private suspend fun tryLoad(manga: Manga): Throwable? = runCatchingCancellable {
		// OrNull: a timeout must fail this source, not cancel the whole check
		withTimeoutOrNull(TIMEOUT_MS) {
			repositoryFactory.create(manga.source).getDetails(manga)
		} ?: throw SourceTimeoutException()
	}.exceptionOrNull()

	private class SourceTimeoutException : InterruptedIOException("No answer in ${TIMEOUT_MS / 1000} s")

	private enum class SourceState { WORKING, BROKEN, NEEDS_ACTION }

	private companion object {

		const val MAX_PARALLEL = 4
		const val SAMPLES_PER_SOURCE = 2
		const val TIMEOUT_MS = 30_000L
		const val MIN_SOURCES_FOR_SANITY = 4
	}
}

/**
 * [checked] sources were tried: [broken] failed and are now hidden with broken sources, unless not [isSaved] (the
 * device offline, or most failing at once); [needAction] ask for a captcha or another step, and are not.
 */
data class SourcesCheck(
	val checked: Int,
	val broken: List<MangaSource>,
	val needAction: List<MangaSource>,
	val isSaved: Boolean,
)
