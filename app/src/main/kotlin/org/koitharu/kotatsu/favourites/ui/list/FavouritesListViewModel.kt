package org.koitharu.kotatsu.favourites.ui.list

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.core.ui.util.ReversibleAction
import org.koitharu.kotatsu.core.util.ext.call
import org.koitharu.kotatsu.core.util.ext.flattenLatest
import org.koitharu.kotatsu.favourites.domain.FavoritesListQuickFilter
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.favourites.ui.list.FavouritesListFragment.Companion.NO_ID
import org.koitharu.kotatsu.history.domain.MarkAsReadUseCase
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.LastReadChapterLabels
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.domain.QuickFilterListener
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.search.domain.ScreenSearchQuery
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionScope
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.parsers.model.Manga
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import kotlinx.coroutines.flow.SharedFlow
import org.koitharu.kotatsu.history.data.HistoryRepository

/**
 * Favourites are on the device and their badges are looked up a query for the whole page, so a page can hold most
 * libraries whole: scrolling through them does not stop every couple of screens to load more, and each load (which
 * builds the list again from the start) is rarely needed.
 */
private const val PAGE_SIZE = 500
private const val GENRES_PICKER_LIMIT = 200

@HiltViewModel
class FavouritesListViewModel @Inject constructor(
	savedStateHandle: SavedStateHandle,
	private val repository: FavouritesRepository,
	private val mangaListMapper: MangaListMapper,
	private val markAsReadUseCase: MarkAsReadUseCase,
	quickFilterFactory: FavoritesListQuickFilter.Factory,
	private val screenSearchQuery: ScreenSearchQuery,
	private val settings: AppSettings,
	private val lastReadChapterLabels: LastReadChapterLabels,
	private val historyRepository: HistoryRepository,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges), QuickFilterListener {

	val categoryId: Long = savedStateHandle[AppRouter.KEY_ID] ?: NO_ID
	private val quickFilter = quickFilterFactory.create(categoryId)
	private val refreshTrigger = MutableStateFlow(Any())
	private val limit = MutableStateFlow(PAGE_SIZE)
	private val isPaginationReady = AtomicBoolean(false)

	override val listMode = settings.observeAsFlow(AppSettings.KEY_LIST_MODE_FAVORITES) { favoritesListMode }
		.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, settings.favoritesListMode)

	val sortOrder: StateFlow<ListSortOrder?> = if (categoryId == NO_ID) {
		settings.observeAsFlow(AppSettings.KEY_FAVORITES_ORDER) {
			allFavoritesSortOrder
		}
	} else {
		repository.observeCategory(categoryId)
			.withErrorHandling()
			.map { it?.order }
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, null)

	override val content = combine(
		observeFavorites(),
		quickFilter.appliedOptions,
		observeListModeWithTriggers(),
		refreshTrigger,
		settings.observeAsFlow(AppSettings.KEY_FAVORITES_SHOW_LAST_READ) { isFavoritesLastReadChapterShown },
	) { list, filters, mode, _, showLastRead ->
		list.mapList(mode, filters).let { if (showLastRead) lastReadChapterLabels.applyTo(it) else it }
	}.distinctUntilChanged().onEach {
		isPaginationReady.set(true)
	}.catch {
		emit(listOf(it.toErrorState(canRetry = false)))
	}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState()))

	override fun onRefresh() {
		refreshTrigger.value = Any()
	}

	/**
	 * Progress and last-read chapters are looked up again: reading, or opening a manga whose new chapters lower its
	 * progress, changes them, and nothing else tells the list.
	 */
	fun onReturned() {
		val mark = historyMark ?: return onRefresh()
		launchJob(Dispatchers.Default) {
			// Re-reading the whole list is skipped when nothing was read while away (switching tabs, say)
			if (historyRepository.getLastUpdate() != mark) {
				onRefresh()
			}
		}
	}

	/** Called when the list is left: remembers how the history stood, for [onReturned]. */
	fun onLeft() {
		launchJob(Dispatchers.Default) {
			historyMark = historyRepository.getLastUpdate()
		}
	}

	@Volatile
	private var historyMark: Long? = null

	override fun onRetry() = Unit

	override fun setFilterOption(option: ListFilterOption, isApplied: Boolean) =
		quickFilter.setFilterOption(option, isApplied)

	override fun toggleFilterOption(option: ListFilterOption) = quickFilter.toggleFilterOption(option)

	override fun clearFilter() {
		screenSearchQuery.clear(SearchSuggestionScope.FAVOURITES)
		quickFilter.clearFilter()
	}

	suspend fun getAvailableGenres(): List<String> = repository.findPopularTagTitles(categoryId, GENRES_PICKER_LIMIT)

	fun getSelectedGenres(): Set<String> = quickFilter.selectedTagTitles()

	fun setSelectedGenres(genres: Set<String>) = quickFilter.setTagTitles(genres)

	fun markAsRead(items: Set<Manga>) {
		launchLoadingJob(Dispatchers.Default) {
			markAsReadUseCase(items)
			onRefresh()
		}
	}

	fun setPinned(ids: Set<Long>, isPinned: Boolean) {
		launchJob(Dispatchers.Default) {
			repository.setPinned(ids, categoryId, isPinned)
			onRefresh()
		}
	}

	fun removeFromFavourites(ids: Set<Long>) {
		if (ids.isEmpty()) {
			return
		}
		launchJob(Dispatchers.Default) {
			val handle = if (categoryId == NO_ID) {
				repository.removeFromFavourites(ids)
			} else {
				repository.removeFromCategory(categoryId, ids)
			}
			onActionDone.call(ReversibleAction(R.string.removed_from_favourites, handle))
		}
	}

	fun setSortOrder(order: ListSortOrder) {
		if (categoryId == NO_ID) {
			return
		}
		launchJob {
			repository.setCategoryOrder(categoryId, order)
		}
	}

	fun requestMoreItems() {
		if (isPaginationReady.compareAndSet(true, false)) {
			limit.value += PAGE_SIZE
		}
	}

	private suspend fun List<Manga>.mapList(mode: ListMode, filters: Set<ListFilterOption>): List<ListModel> {
		if (isEmpty()) {
			// A text filter counts as a filter: the "no favourites yet" copy would otherwise suggest the
			// list is empty rather than that nothing matched.
			val hasFilters = filters.isNotEmpty() || screenSearchQuery.query(SearchSuggestionScope.FAVOURITES).value.isNotEmpty()
			return if (!hasFilters) {
				listOf(getEmptyState(hasFilters = false))
			} else {
				listOfNotNull(quickFilter.filterItem(filters), getEmptyState(hasFilters = true))
			}
		}
		val pinnedIds = repository.getPinnedIds(categoryId)
		val result = ArrayList<ListModel>(size + 1)
		quickFilter.filterItem(filters)?.let(result::add)
		mangaListMapper.toListModelList(result, this, mode, MangaListMapper.NO_FAVORITE, pinnedIds)
		return result
	}

	private fun observeFavorites() = if (categoryId == NO_ID) {
		combine(
			sortOrder.filterNotNull(),
			quickFilter.appliedOptions.combineWithSettings().withUnavailableSourcesHidden(),
			limit,
			screenSearchQuery.query(SearchSuggestionScope.FAVOURITES),
		) { order, filters, limit, searchQuery ->
			isPaginationReady.set(false)
			repository.observeAll(order, filters, limit, searchQuery)
		}.flattenLatest()
	} else {
		combine(
			quickFilter.appliedOptions.combineWithSettings().withUnavailableSourcesHidden(),
			limit,
			screenSearchQuery.query(SearchSuggestionScope.FAVOURITES),
		) { filters, limit, searchQuery ->
			repository.observeAll(categoryId, filters, limit, searchQuery)
		}.flattenLatest()
	}

	/** Adds [ListFilterOption.AvailableSources] while the setting to hide the other favourites is on. */
	private fun Flow<Set<ListFilterOption>>.withUnavailableSourcesHidden(): Flow<Set<ListFilterOption>> = combine(
		this,
		settings.observeAsFlow(AppSettings.KEY_FAVORITES_HIDE_UNAVAILABLE) { isFavoritesUnavailableSourcesHidden },
		settings.observeAsFlow(AppSettings.KEY_FAVORITES_BROKEN_SOURCES) { favoritesBrokenSources },
	) { filters, hide, brokenSources ->
		if (hide) filters + ListFilterOption.AvailableSources(brokenSources) else filters
	}

	private fun getEmptyState(hasFilters: Boolean) = if (hasFilters) {
		EmptyState(
			icon = R.drawable.ic_empty_favourites,
			textPrimary = R.string.nothing_found,
			textSecondary = R.string.text_empty_holder_secondary_filtered,
			actionStringRes = R.string.reset_filter,
		)
	} else {
		EmptyState(
			icon = R.drawable.ic_empty_favourites,
			textPrimary = R.string.text_empty_holder_primary,
			textSecondary = if (categoryId == NO_ID) {
				R.string.you_have_not_favourites_yet
			} else {
				R.string.favourites_category_empty
			},
			actionStringRes = 0,
		)
	}
}
