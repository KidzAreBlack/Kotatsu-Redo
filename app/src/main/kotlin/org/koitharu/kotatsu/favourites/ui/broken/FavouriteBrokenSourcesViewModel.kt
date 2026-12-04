package org.koitharu.kotatsu.favourites.ui.broken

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
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.ListMode
import org.koitharu.kotatsu.core.prefs.observeAsFlow
import org.koitharu.kotatsu.favourites.domain.FavouritesRepository
import org.koitharu.kotatsu.list.domain.LastReadChapterLabels
import org.koitharu.kotatsu.list.domain.ListFilterOption
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.list.domain.MangaListMapper
import org.koitharu.kotatsu.list.ui.MangaListViewModel
import org.koitharu.kotatsu.list.ui.model.EmptyState
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.LoadingState
import org.koitharu.kotatsu.list.ui.model.toErrorState
import org.koitharu.kotatsu.local.data.LocalStorageChanges
import org.koitharu.kotatsu.local.domain.model.LocalManga
import org.koitharu.kotatsu.parsers.model.Manga
import javax.inject.Inject

@HiltViewModel
class FavouriteBrokenSourcesViewModel @Inject constructor(
	@ApplicationContext private val context: Context,
	settings: AppSettings,
	repository: FavouritesRepository,
	private val mangaListMapper: MangaListMapper,
	private val lastReadChapterLabels: LastReadChapterLabels,
	mangaDataRepository: MangaDataRepository,
	@LocalStorageChanges localStorageChanges: SharedFlow<LocalManga?>,
) : MangaListViewModel(settings, mangaDataRepository, localStorageChanges) {

	// A list, each entry with the chapter it was read to under its title
	override val listMode: StateFlow<ListMode> = MutableStateFlow(ListMode.DETAILED_LIST)

	/** Follows the favourites: one migrated away leaves the list by itself. */
	override val content = settings.observeAsFlow(AppSettings.KEY_FAVORITES_BROKEN_SOURCES) { favoritesBrokenSources }
		.flatMapLatest { brokenSources ->
			repository.observeAll(
				order = ListSortOrder.ALPHABETIC,
				filterOptions = setOf(ListFilterOption.UnavailableSources(brokenSources)),
				limit = MAX_ITEMS,
			)
		}.combine(observeListModeWithTriggers()) { manga, _ ->
			if (manga.isEmpty()) {
				listOf<ListModel>(createEmptyState())
			} else {
				lastReadChapterLabels.applyTo(manga.toListModels())
			}
		}.catch {
			emit(listOf(it.toErrorState(canRetry = false)))
		}.stateIn(viewModelScope + Dispatchers.Default, SharingStarted.Eagerly, listOf(LoadingState()))

	override fun onRefresh() = Unit

	override fun onRetry() = Unit

	private suspend fun List<Manga>.toListModels(): List<ListModel> {
		val bySource = groupBy { it.source.name }.values.sortedByDescending { it.size }
		return buildList {
			for (group in bySource) {
				add(
					ListHeader(
						text = group.first().source.getTitle(context),
						buttonTextRes = R.string.replace_all,
						payload = group,
						badge = group.size.toString(),
					),
				)
				addAll(mangaListMapper.toListModelList(group, ListMode.DETAILED_LIST))
			}
		}
	}

	private fun createEmptyState() = EmptyState(
		icon = R.drawable.ic_empty_favourites,
		textPrimary = R.string.no_broken_sources_found,
		textSecondary = 0,
		actionStringRes = 0,
	)

	private companion object {

		const val MAX_ITEMS = 5000
	}
}
