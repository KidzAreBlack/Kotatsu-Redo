package org.koitharu.kotatsu.favourites.ui.container

import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.core.view.MenuProvider
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.prefs.AppSettings

class FavouritesContainerMenuProvider(
	private val router: AppRouter,
	private val settings: AppSettings,
	private val onCheckSources: () -> Unit,
) : MenuProvider {

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_favourites_container, menu)
	}

	override fun onPrepareMenu(menu: Menu) {
		menu.findItem(R.id.action_hide_unavailable)?.isChecked = settings.isFavoritesUnavailableSourcesHidden
		menu.findItem(R.id.action_show_last_read)?.isChecked = settings.isFavoritesLastReadChapterShown
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
		when (menuItem.itemId) {
			R.id.action_manage -> {
				router.openFavoriteCategories()
			}

			R.id.action_duplicates -> {
				router.openFavouriteDuplicates()
			}

			R.id.action_show_last_read -> {
				settings.isFavoritesLastReadChapterShown = !settings.isFavoritesLastReadChapterShown
			}

			R.id.action_fix_broken -> {
				router.openFavouriteBrokenSources()
			}

			R.id.action_check_sources -> {
				onCheckSources()
			}

			R.id.action_hide_unavailable -> {
				// The favourites lists follow the setting, and the menu is prepared from it again when opened
				settings.isFavoritesUnavailableSourcesHidden = !settings.isFavoritesUnavailableSourcesHidden
			}

			else -> return false
		}
		return true
	}
}
