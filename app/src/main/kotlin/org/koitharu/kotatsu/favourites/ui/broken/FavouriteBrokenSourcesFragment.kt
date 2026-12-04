package org.koitharu.kotatsu.favourites.ui.broken

import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.fragment.app.viewModels
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.parsers.model.Manga

/**
 * Favourites whose source no longer works, a header per source. Tapping one finds it on other sources (Find similar),
 * where Migrate moves it there with its reading progress; a source's Replace all goes through all of them at once.
 */
@AndroidEntryPoint
class FavouriteBrokenSourcesFragment : MangaListFragment() {

	override val viewModel by viewModels<FavouriteBrokenSourcesViewModel>()
	override val isSwipeRefreshEnabled = false

	override fun onScrolledToEnd() = Unit

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_remote, menu)
		return super.onCreateActionMode(controller, menuInflater, menu)
	}

	override fun onItemClick(item: MangaListModel, view: View) {
		if (selectedItemsIds.isEmpty()) {
			router.openAlternatives(item.toMangaWithOverride())
		} else {
			super.onItemClick(item, view) // picking items for a bulk action
		}
	}

	override fun onListHeaderClick(item: ListHeader, view: View) {
		val manga = (item.payload as? List<*>)?.filterIsInstance<Manga>()
		if (!manga.isNullOrEmpty()) {
			router.openSourceReplacement(manga)
		}
	}
}
