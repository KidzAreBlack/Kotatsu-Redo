package org.koitharu.kotatsu.favourites.ui.container

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewStub
import androidx.appcompat.view.ActionMode
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayoutMediator
import dagger.hilt.android.AndroidEntryPoint
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.getTitle
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.ui.BaseFragment
import org.koitharu.kotatsu.core.ui.dialog.buildAlertDialog
import org.koitharu.kotatsu.core.ui.util.ActionModeListener
import org.koitharu.kotatsu.core.ui.util.RecyclerViewOwner
import org.koitharu.kotatsu.core.ui.util.ReversibleActionObserver
import org.koitharu.kotatsu.core.util.ext.addMenuProvider
import org.koitharu.kotatsu.core.util.ext.findCurrentPagerFragment
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.recyclerView
import org.koitharu.kotatsu.core.util.ext.setTabsEnabled
import org.koitharu.kotatsu.core.util.ext.setTextAndVisible
import org.koitharu.kotatsu.databinding.FragmentFavouritesContainerBinding
import org.koitharu.kotatsu.databinding.ItemEmptyStateBinding
import org.koitharu.kotatsu.favourites.domain.SourcesCheck
import javax.inject.Inject

@AndroidEntryPoint
class FavouritesContainerFragment : BaseFragment<FragmentFavouritesContainerBinding>(),
	ActionModeListener,
	RecyclerViewOwner,
	ViewStub.OnInflateListener,
	View.OnClickListener {

	private val viewModel: FavouritesContainerViewModel by viewModels()

	@Inject
	lateinit var settings: AppSettings

	private var checkingSnackbar: Snackbar? = null

	override val recyclerView: RecyclerView?
		get() = (findCurrentFragment() as? RecyclerViewOwner)?.recyclerView

	override fun onCreateViewBinding(
		inflater: LayoutInflater,
		container: ViewGroup?,
	) = FragmentFavouritesContainerBinding.inflate(inflater, container, false)

	override fun onViewBindingCreated(binding: FragmentFavouritesContainerBinding, savedInstanceState: Bundle?) {
		super.onViewBindingCreated(binding, savedInstanceState)
		val pagerAdapter = FavouritesContainerAdapter(this)
		binding.pager.adapter = pagerAdapter
		binding.pager.offscreenPageLimit = 1
		binding.pager.recyclerView?.isNestedScrollingEnabled = false
		TabLayoutMediator(
			binding.tabs,
			binding.pager,
			FavouritesTabConfigurationStrategy(pagerAdapter, viewModel, router),
		).attach()
		binding.stubEmpty.setOnInflateListener(this)
		actionModeDelegate.addListener(this)
		viewModel.categories.observe(viewLifecycleOwner, pagerAdapter)
		viewModel.isEmpty.observe(viewLifecycleOwner, ::onEmptyStateChanged)
		addMenuProvider(FavouritesContainerMenuProvider(router, settings, viewModel::checkSources))
		viewModel.onActionDone.observeEvent(viewLifecycleOwner, ReversibleActionObserver(binding.pager))
		viewModel.onSourcesChecked.observeEvent(viewLifecycleOwner, ::showSourcesCheck)
		viewModel.isLoading.observe(viewLifecycleOwner, ::onCheckingSourcesChanged)
	}

	override fun onDestroyView() {
		checkingSnackbar = null
		actionModeDelegate.removeListener(this)
		super.onDestroyView()
	}

	private fun onCheckingSourcesChanged(isChecking: Boolean) {
		if (isChecking) {
			if (checkingSnackbar == null) {
				checkingSnackbar = Snackbar.make(
					requireViewBinding().pager,
					R.string.checking_sources,
					Snackbar.LENGTH_INDEFINITE,
				).also { it.show() }
			}
		} else {
			checkingSnackbar?.dismiss()
			checkingSnackbar = null
		}
	}

	/** Which sources failed, and the choice to hide their favourites, or that all work. */
	private fun showSourcesCheck(check: SourcesCheck) {
		val context = context ?: return
		if (check.checked == 0 && !check.isSaved) {
			// Offline: nothing was tried
			buildAlertDialog(context) {
				setTitle(R.string.check_sources)
				setMessage(R.string.network_unavailable)
				setPositiveButton(android.R.string.ok, null)
			}.show()
			return
		}
		val message = buildString {
			if (!check.isSaved) {
				append(getString(R.string.sources_check_not_saved)).append("\n\n")
			}
			if (check.broken.isEmpty()) {
				append(getString(R.string.sources_check_all_working, check.checked))
			} else {
				append(getString(R.string.sources_check_broken, check.broken.size, check.checked))
				check.broken.forEach { append("\n• ").append(it.getTitle(context)) }
			}
			if (check.needAction.isNotEmpty()) {
				append("\n\n").append(getString(R.string.sources_check_need_action))
				check.needAction.forEach { append("\n• ").append(it.getTitle(context)) }
			}
		}
		buildAlertDialog(context) {
			setTitle(R.string.check_sources)
			setMessage(message)
			if (check.isSaved && check.broken.isNotEmpty() && !settings.isFavoritesUnavailableSourcesHidden) {
				setPositiveButton(R.string.hide_them) { _, _ -> viewModel.hideBrokenSources() }
				setNegativeButton(android.R.string.cancel, null)
			} else {
				setPositiveButton(android.R.string.ok, null)
			}
			if (check.broken.isNotEmpty()) {
				// Their favourites can be moved to sources that work, keeping how far they were read
				setNeutralButton(R.string.fix_broken_sources) { _, _ -> router.openFavouriteBrokenSources() }
			}
		}.show()
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat = insets

	override fun onActionModeStarted(mode: ActionMode) {
		viewBinding?.run {
			pager.isUserInputEnabled = false
			tabs.setTabsEnabled(false)
		}
	}

	override fun onActionModeFinished(mode: ActionMode) {
		viewBinding?.run {
			pager.isUserInputEnabled = true
			tabs.setTabsEnabled(true)
		}
	}

	override fun onInflate(stub: ViewStub?, inflated: View) {
		val stubBinding = ItemEmptyStateBinding.bind(inflated)
		stubBinding.icon.setImageAsync(R.drawable.ic_empty_favourites)
		stubBinding.textPrimary.setText(R.string.text_empty_holder_primary)
		stubBinding.textSecondary.setTextAndVisible(R.string.empty_favourite_categories)
		stubBinding.buttonRetry.setTextAndVisible(R.string.manage)
		stubBinding.buttonRetry.setOnClickListener(this)
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.button_retry -> router.openFavoriteCategories()
		}
	}

	private fun onEmptyStateChanged(isEmpty: Boolean) {
		viewBinding?.run {
			pager.isGone = isEmpty
			tabs.isGone = isEmpty
			stubEmpty.isVisible = isEmpty
		}
	}

	private fun findCurrentFragment(): Fragment? {
		return childFragmentManager.findCurrentPagerFragment(
			viewBinding?.pager ?: return null,
		)
	}
}
