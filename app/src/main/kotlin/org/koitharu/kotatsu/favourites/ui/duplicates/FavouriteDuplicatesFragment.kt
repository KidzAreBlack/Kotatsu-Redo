package org.koitharu.kotatsu.favourites.ui.duplicates

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.ui.dialog.RememberSelectionDialogListener
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.list.ListSelectionController
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.databinding.FragmentListBinding
import org.koitharu.kotatsu.favourites.domain.MergePlan
import org.koitharu.kotatsu.list.ui.MangaListFragment
import org.koitharu.kotatsu.list.ui.model.ListHeader
import org.koitharu.kotatsu.parsers.model.Manga

@AndroidEntryPoint
class FavouriteDuplicatesFragment : MangaListFragment() {

	override val viewModel by viewModels<FavouriteDuplicatesViewModel>()
	override val isSwipeRefreshEnabled = false

	private var mergingSnackbar: Snackbar? = null

	override fun onViewBindingCreated(binding: FragmentListBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		addMenuProvider(MergeAllMenuProvider())
		viewModel.onMergeAllPlanned.observeEvent(viewLifecycleOwner, ::confirmMergeAll)
	}

	override fun onDestroyView() {
		mergingSnackbar = null
		super.onDestroyView()
	}

	override fun onScrolledToEnd() = Unit

	override fun onCreateActionMode(
		controller: ListSelectionController,
		menuInflater: MenuInflater,
		menu: Menu,
	): Boolean {
		menuInflater.inflate(R.menu.mode_remote, menu)
		return super.onCreateActionMode(controller, menuInflater, menu)
	}

	/** The Merge button of a series: which copy to keep, then the others go into it. */
	override fun onListHeaderClick(item: ListHeader, view: View) {
		val copies = (item.payload as? List<*>)?.filterIsInstance<Manga>()
		if (copies == null || copies.size < 2) {
			return
		}
		viewLifecycleOwner.lifecycleScope.launch {
			val labels = viewModel.describeCopies(copies)
			val context = context ?: return@launch
			val selection = RememberSelectionDialogListener(0)
			buildAlertDialog(context, isCentered = true) {
				setTitle(R.string.merge_keep_which)
				setSingleChoiceItems(labels.toTypedArray(), selection.selection, selection)
				setNegativeButton(android.R.string.cancel, null)
				setPositiveButton(R.string.merge) { _, _ ->
					val keep = copies[selection.selection]
					viewModel.merge(keep, copies - keep)
				}
			}.show()
		}
	}

	override fun onLoadingStateChanged(isLoading: Boolean) {
		super.onLoadingStateChanged(isLoading)
		// Merging can take a while: each copy may need its chapters loaded from the source
		if (isLoading) {
			if (mergingSnackbar == null) {
				mergingSnackbar = Snackbar.make(
					requireViewBinding().recyclerView,
					R.string.merging,
					Snackbar.LENGTH_INDEFINITE,
				).also { it.show() }
			}
		} else {
			mergingSnackbar?.dismiss()
			mergingSnackbar = null
		}
	}

	private fun confirmMergeAll(plans: List<MergePlan>) {
		val context = context ?: return
		if (plans.isEmpty()) {
			Toast.makeText(context, R.string.no_duplicates_found, Toast.LENGTH_SHORT).show()
			return
		}
		val extraCopies = plans.sumOf { it.others.size }
		// Each series with the source it will be kept on, to check before anything is merged
		val titles = plans.joinToString(separator = "\n") { "• ${it.keep.title} → ${it.keep.source.getTitle(context)}" }
		buildAlertDialog(context) {
			setTitle(R.string.merge_all_duplicates)
			setMessage(context.getString(R.string.merge_all_duplicates_summary, extraCopies, plans.size) + "\n\n" + titles)
			setNegativeButton(android.R.string.cancel, null)
			setPositiveButton(R.string.merge) { _, _ ->
				viewModel.mergeAll(plans)
			}
		}.show()
	}

	private inner class MergeAllMenuProvider : MenuProvider {

		override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
			menu.add(Menu.NONE, R.id.action_merge_all, Menu.NONE, R.string.merge_all_duplicates)
		}

		override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
			R.id.action_merge_all -> {
				viewModel.planMergeAll()
				true
			}

			else -> false
		}
	}
}
