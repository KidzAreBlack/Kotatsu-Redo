package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.flow.first
import org.koitharu.kotatsu.alternatives.domain.MigrateUseCase
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

/**
 * Merges favourites that are the same series into one of them, the way Migrate moves a manga: favourites (every
 * category of every copy), history, feed tracking, stats and scrobbling go to the copy kept, and the others leave
 * the favourites. Where the kept copy was read more recently than another, its own reading position stays.
 */
class MergeFavouriteDuplicatesUseCase @Inject constructor(
	private val migrateUseCase: MigrateUseCase,
	private val mangaDataRepository: MangaDataRepository,
	private val historyRepository: HistoryRepository,
) {

	/**
	 * Merges [others] into [keep], one by one; one that fails (offline, say) is left as it is and the rest go on.
	 * @return how many could not be merged, and the first error, if any
	 */
	suspend fun merge(keep: Manga, others: Collection<Manga>): MergeResult {
		// Stored chapters, when there are: the ids history points at, and no request needed to know them
		val target = mangaDataRepository.findMangaById(keep.id, withChapters = true) ?: keep
		var failed = 0
		var firstError: Throwable? = null
		for (other in others) {
			if (other.id == keep.id) {
				continue
			}
			runCatchingCancellable {
				val old = mangaDataRepository.findMangaById(other.id, withChapters = true) ?: other
				migrateUseCase(old, target, keepNewerTargetHistory = true)
			}.onFailure { e ->
				failed++
				if (firstError == null) {
					firstError = e
				}
			}
		}
		return MergeResult(failed, firstError)
	}

	/**
	 * For every series favourited more than once, from one source or several, the copy to keep and the others to
	 * merge into it. The copy kept is the one read most recently, as the source being read now; or the first, if
	 * none was read.
	 */
	suspend fun planAll(groups: List<List<Manga>>): List<MergePlan> = groups
		.filter { it.size > 1 }
		.map { copies ->
			val keep = copies.maxByOrNull { lastReadAt(it) } ?: copies.first()
			MergePlan(keep, copies - keep)
		}

	private suspend fun lastReadAt(manga: Manga): Long =
		historyRepository.observeOne(manga.id).first()?.updatedAt?.toEpochMilli() ?: 0L
}

/** [others] to merge into [keep]. */
data class MergePlan(
	val keep: Manga,
	val others: List<Manga>,
)

/** [failed] copies could not be merged; [error] is why the first of them could not. */
data class MergeResult(
	val failed: Int,
	val error: Throwable?,
)
