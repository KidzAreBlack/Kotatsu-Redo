package org.koitharu.kotatsu.favourites.ui.duplicates

import android.content.Context
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.MutableEventFlow
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.favourites.domain.FindFavouriteDuplicatesUseCase
import org.koitharu.kotatsu.favourites.domain.MergeFavouriteDuplicatesUseCase
import org.koitharu.kotatsu.favourites.domain.MergePlan
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject
import kotlin.math.roundToInt

/** Favourites that are the same series more than once, a header per series, each copy labelled with its source. */
@HiltViewModel
class FavouriteDuplicatesViewModel @Inject constructor(
	@ApplicationContext private val context: Context,
	settings: AppSettings,
	findDuplicates: FindFavouriteDuplicatesUseCase,
	private val mergeDuplicates: MergeFavouriteDuplicatesUseCase,
	private val historyRepository: HistoryRepository,
	private val mangaListMapper: MangaListMapper,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges) {

	// Always as a list with a subtitle: the source is what tells the copies apart, and grid cards have no room for it
	override val listMode: StateFlow<ListMode> = MutableStateFlow(ListMode.DETAILED_LIST)

	/** The series favourited more than once, null until loaded. */
	private val groups: StateFlow<List<List<Manga>>?> = findDuplicates.observe()
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	/** A second tap on Merge while one runs waits for it, rather than merging the same copies at once. */
	private val mergeLock = Mutex()

	/** The merges "merge all" would make, waiting for the user to confirm them. */
	val onMergeAllPlanned = MutableEventFlow<List<MergePlan>>()

	override val content = combine(
		groups.filterNotNull(),
		observeListModeWithTriggers(),
	) { groups, _ ->
		if (groups.isEmpty()) {
			listOf<ListModel>(createEmptyState())
		} else {
			groups.toListModels()
		}
	}.catch {
		emit(listOf(it.toErrorState(canRetry = false)))
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState()))

	// Kept up to date with the favourites already, removing or migrating a copy included
	override fun onRefresh() = Unit

	override fun onRetry() = Unit

	private suspend fun List<List<Manga>>.toListModels(): List<ListModel> {
		val groups = this
		return buildList {
			for (group in groups) {
				add(
					ListHeader(
						text = group.first().title,
						buttonTextRes = R.string.merge,
						payload = group,
						badge = group.size.toString(),
					),
				)
				mangaListMapper.toListModelList(group, ListMode.DETAILED_LIST).mapTo(this) { item ->
					if (item is MangaDetailedListModel) {
						item.copy(subtitle = item.manga.source.getTitle(context))
					} else {
						item
					}
				}
			}
		}
	}

	/** For picking the copy to keep: each one's source and how far it was read. */
	suspend fun describeCopies(copies: List<Manga>): List<String> = copies.map { manga ->
		val source = manga.source.getTitle(context)
		val history = historyRepository.observeOne(manga.id).first()
		when {
			history == null -> context.getString(R.string.duplicate_copy_unread, source)
			history.percent in 0f..1f -> context.getString(
				R.string.duplicate_copy_read_percent,
				source,
				(history.percent * 100).roundToInt(),
			)

			else -> context.getString(R.string.duplicate_copy_read, source)
		}
	}

	fun merge(keep: Manga, others: List<Manga>) {
		launchLoadingJob(Dispatchers.Default) {
			mergeLock.withLock {
				report(mergeDuplicates.merge(keep, others))
			}
		}
	}

	/** Works out what merging every duplicate would do, for the user to confirm with [mergeAll]. */
	fun planMergeAll() {
		launchJob(Dispatchers.Default) {
			val current = groups.value ?: return@launchJob
			onMergeAllPlanned.call(mergeDuplicates.planAll(current))
		}
	}

	fun mergeAll(plans: List<MergePlan>) {
		launchLoadingJob(Dispatchers.Default) {
			mergeLock.withLock {
				var error: Throwable? = null
				for (plan in plans) {
					error = mergeDuplicates.merge(plan.keep, plan.others) ?: error
				}
				report(error)
			}
		}
	}

	private fun report(error: Throwable?) {
		if (error != null) {
			// The ones that could be merged are; the list shows what is left
			errorEvent.call(error)
		} else {
			onActionDone.call(ReversibleAction(R.string.duplicates_merged, null))
		}
	}

	private fun createEmptyState() = EmptyState(
		icon = R.drawable.ic_empty_favourites,
		textPrimary = R.string.no_duplicates_found,
		textSecondary = 0,
		actionStringRes = 0,
	)
}
