package org.koitharu.kotatsu.main.ui

import android.Manifest
import android.app.BackgroundServiceStartNotAllowedException
import android.app.ServiceStartNotAllowedException
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import androidx.activity.viewModels
import androidx.appcompat.view.ActionMode
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.Insets
import androidx.core.view.MenuProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.view.marginBottom
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.ItemTouchHelper
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_ENTER_ALWAYS
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_NO_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SCROLL
import com.google.android.material.appbar.AppBarLayout.LayoutParams.SCROLL_FLAG_SNAP
import com.google.android.material.search.SearchView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.ui.periodical.PeriodicalBackupService
import org.koitharu.kotatsu.core.exceptions.resolve.SnackbarErrorObserver
import org.koitharu.kotatsu.core.nav.router
import org.koitharu.kotatsu.core.os.VoiceInputContract
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.NavItem
import org.koitharu.kotatsu.core.ui.BaseActivity
import org.koitharu.kotatsu.core.ui.util.FadingAppbarMediator
import org.koitharu.kotatsu.core.ui.util.MenuInvalidator
import org.koitharu.kotatsu.core.ui.util.OptionsMenuBadgeHelper
import org.koitharu.kotatsu.core.ui.widgets.FloatingBottomNavigationView
import org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationView
import org.koitharu.kotatsu.core.util.ext.consume
import org.koitharu.kotatsu.core.util.ext.end
import org.koitharu.kotatsu.core.util.ext.observe
import org.koitharu.kotatsu.core.util.ext.observeEvent
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.core.util.ext.start
import org.koitharu.kotatsu.databinding.ActivityMainBinding
import org.koitharu.kotatsu.details.service.MangaPrefetchService
import org.koitharu.kotatsu.favourites.ui.container.FavouritesContainerFragment
import org.koitharu.kotatsu.history.ui.HistoryListFragment
import org.koitharu.kotatsu.local.ui.LocalIndexUpdateService
import org.koitharu.kotatsu.local.ui.LocalStorageCleanupWorker
import org.koitharu.kotatsu.main.ui.owners.AppBarOwner
import org.koitharu.kotatsu.main.ui.owners.BottomNavOwner
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.remotelist.ui.MangaSearchMenuProvider
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionItemCallback
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionListenerImpl
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionMenuProvider
import org.koitharu.kotatsu.search.domain.ScreenSearchQuery
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionScope
import org.koitharu.kotatsu.search.ui.suggestion.SearchSuggestionViewModel
import org.koitharu.kotatsu.search.ui.suggestion.adapter.SearchSuggestionAdapter
import javax.inject.Inject
import com.google.android.material.R as materialR
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.sourcescore.data.CommunityApi
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import org.koitharu.kotatsu.sourcescore.ui.CommunityCommentsSheet
import org.koitharu.kotatsu.sourcescore.ui.CommunityOnboardingDialog
import org.koitharu.kotatsu.sourcescore.ui.avatar.CommunityAvatarSheet
import org.koitharu.kotatsu.sourcescore.domain.CommunityCommentHistoryRepository
import org.koitharu.kotatsu.sourcescore.domain.CommunityReplyNotifier
import org.koitharu.kotatsu.sourcescore.domain.DonationReminder
import org.koitharu.kotatsu.sourcescore.ui.DonationReminderDialog
import org.koitharu.kotatsu.sourcescore.ui.SourceScoreSyncWorker
import org.koitharu.kotatsu.scrobbling.common.domain.Scrobbler
import org.koitharu.kotatsu.scrobbling.common.domain.TrackerBackfillPlanner
import org.koitharu.kotatsu.scrobbling.common.ui.backfill.TrackerBackfillPromptDialog
import org.koitharu.kotatsu.wrap.domain.WrapAvailability
import org.koitharu.kotatsu.wrap.ui.WrapPromoDialogFragment

@AndroidEntryPoint
class MainActivity : BaseActivity<ActivityMainBinding>(), AppBarOwner, BottomNavOwner,
	View.OnClickListener,
	SearchSuggestionItemCallback.SuggestionItemListener,
	MainNavigationDelegate.OnFragmentChangedListener,
	View.OnLayoutChangeListener,
	SearchView.TransitionListener {

	@Inject
	lateinit var communitySettings: CommunitySettings

	@Inject
	lateinit var communityApi: CommunityApi

	@Inject
	lateinit var sourceScoreSyncScheduler: SourceScoreSyncWorker.Scheduler

	@Inject
	lateinit var communityReplyNotifier: CommunityReplyNotifier

	@Inject
	lateinit var commentHistoryRepository: CommunityCommentHistoryRepository

	@Inject
	lateinit var donationReminder: DonationReminder

	@Inject
	lateinit var db: MangaDatabase

	@Inject
	lateinit var settings: AppSettings

	@Inject
	lateinit var scrobblers: Set<@JvmSuppressWildcards Scrobbler>

	@Inject
	lateinit var backfillPlanner: TrackerBackfillPlanner

	private val viewModel by viewModels<MainViewModel>()
	private val searchSuggestionViewModel by viewModels<SearchSuggestionViewModel>()

	@Inject
	lateinit var screenSearchQuery: ScreenSearchQuery

	/** Mirrors the filter of the screen currently shown, so the menu can be prepared synchronously. */
	private var activeScreenFilter: String = ""
	private val voiceInputLauncher = registerForActivityResult(VoiceInputContract()) { result ->
		if (result != null) {
			viewBinding.searchView.setText(result)
		}
	}
	private lateinit var navigationDelegate: MainNavigationDelegate
	private lateinit var fadingAppbarMediator: FadingAppbarMediator
	private lateinit var myCommentsBadge: OptionsMenuBadgeHelper
	private var isCommunityEnabled: Boolean = false
	private var unreadRepliesCount: Int = 0
	private var lastSearchBarWidth: Int = 0

	/** How far up from the bottom the floating bar reaches, for the lists to keep clear of. */
	private var floatingNavCover = 0

	override val appBar: AppBarLayout
		get() = viewBinding.appbar

	override val bottomNav: SlidingBottomNavigationView?
		get() = viewBinding.bottomNav

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		setContentView(ActivityMainBinding.inflate(layoutInflater))
		setSupportActionBar(viewBinding.searchBar)
		// What the floating bar covers reaches the lists as part of the bottom inset. See updateContainerBottomMargin
		ViewCompat.setOnApplyWindowInsetsListener(viewBinding.container) { _, insets -> insets.withFloatingNavCover() }

		viewBinding.fab?.setOnClickListener(this)
		viewBinding.navRail?.headerView?.findViewById<View>(R.id.railFab)?.setOnClickListener(this)
		(viewBinding.bottomNav as? FloatingBottomNavigationView)?.setOnContinueClickListener {
			viewModel.openLastReader()
		}
		fadingAppbarMediator =
			FadingAppbarMediator(viewBinding.appbar, viewBinding.layoutSearch ?: viewBinding.searchBar)

		navigationDelegate = MainNavigationDelegate(
			navBar = checkNotNull(bottomNav ?: viewBinding.navRail),
			fragmentManager = supportFragmentManager,
			settings = settings,
		)
		navigationDelegate.addOnFragmentChangedListener(this)
		navigationDelegate.onCreate(this, savedInstanceState)
		viewBinding.textViewTitle?.let { tv ->
			navigationDelegate.observeTitle().observe(this) { tv.text = it }
		}

		myCommentsBadge = OptionsMenuBadgeHelper(viewBinding.searchBar, R.id.action_my_comments)
		isCommunityEnabled = communitySettings.isEnabled
		addMenuProvider(
			MainMenuProvider(
				context = this,
				router = router,
				viewModel = viewModel,
				isCommunityEnabled = { communitySettings.isEnabled },
				unreadRepliesCount = { unreadRepliesCount },
				canShowMyCommentsInBar = ::canShowMyCommentsInSearchBar,
				onMyCommentsMenuPrepared = { visible, shownInBar, unread ->
					viewBinding.searchBar.post {
						myCommentsBadge.setBadgeVisible(visible && shownInBar && unread > 0)
					}
				},
			),
		)
		communitySettings.observeEnabled().onEach { enabled ->
			if (isCommunityEnabled != enabled) {
				isCommunityEnabled = enabled
				invalidateOptionsMenu()
			}
		}.launchIn(lifecycleScope)
		commentHistoryRepository.observeUnreadRepliesCount().onEach { count ->
			if (unreadRepliesCount != count) {
				unreadRepliesCount = count
				invalidateOptionsMenu()
			}
		}.launchIn(lifecycleScope)
		viewBinding.searchBar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
			val w = v.width
			if (w != lastSearchBarWidth) {
				lastSearchBarWidth = w
				if (communitySettings.isEnabled) {
					invalidateOptionsMenu()
				}
			}
		}

		// The community features introduce themselves once, on the first launch that reaches the main
		// screen. Nothing is created before the user answers: the identity is generated lazily, so
		// declining means no request is ever made and no row exists anywhere.
		CommunityOnboardingDialog.showIfNeeded(this, communitySettings, supportFragmentManager)
		// Idempotent, and reads the toggles - so it also cancels the job when the feature is off.
		sourceScoreSyncScheduler.schedule()
		// Polled while the app is open rather than pushed: push would mean a device token and a third
		// party learning when this user opens a manga app, to save a request that costs nothing.
		communityReplyNotifier.watchWhileOpen(this)
		if (savedInstanceState == null) {
			// One thing at a time: not over the introduction, or a thread the reader came here to see
			if (!CommunityOnboardingDialog.isNeeded(communitySettings)
				&& intent?.action != CommunityReplyNotifier.ACTION_OPEN_COMMENTS
			) {
				showDonationReminderIfDue()
			}
			openCommentsFromNotification(intent)
		}

		val exitCallback = ExitCallback(this, viewBinding.container)
		onBackPressedDispatcher.addCallback(exitCallback)
		onBackPressedDispatcher.addCallback(navigationDelegate)

		if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !resources.getBoolean(R.bool.is_predictive_back_enabled)) {
			val legacySearchCallback = SearchViewLegacyBackCallback(viewBinding.searchView)
			viewBinding.searchView.addTransitionListener(legacySearchCallback)
			onBackPressedDispatcher.addCallback(legacySearchCallback)
		}

		if (savedInstanceState == null) {
			onFirstStart()
		}

		viewModel.onOpenReader.observeEvent(this, this::onOpenReader)
		viewModel.onError.observeEvent(this, SnackbarErrorObserver(viewBinding.container, null))
		viewModel.isLoading.observe(this, this::onLoadingStateChanged)
		viewModel.isResumeEnabled.observe(this, this::onResumeEnabledChanged)
		viewModel.feedCounter.observe(this, ::onFeedCounterChanged)
		viewModel.appUpdate.observe(this, MenuInvalidator(this))
		viewModel.onFirstStart.observeEvent(this) { router.showWelcomeSheet() }
		viewModel.isBottomNavPinned.observe(this, ::setNavbarPinned)
		settings.observe(AppSettings.KEY_FLOATING_NAV).onEach {
			viewBinding.root.requestApplyInsets()
			setNavbarPinned(settings.isNavBarPinned)
		}.launchIn(lifecycleScope)
		searchSuggestionViewModel.isIncognitoModeEnabled.observe(this, this::onIncognitoModeChanged)
		viewBinding.bottomNav?.addOnLayoutChangeListener(this)
		viewBinding.searchView.addTransitionListener(this)
		viewBinding.searchView.addTransitionListener(exitCallback)
		initSearch()
	}

	private fun showDonationReminderIfDue() {
		lifecycleScope.launch {
			if (shouldPromptExistingUserForAvatar()) {
				communitySettings.hasSeenAvatarPrompt = true
				withResumed {
					CommunityAvatarSheet.show(supportFragmentManager, CommunityAvatarSheet.MODE_PROMPT)
				}
			} else if (donationReminder.takeIfDue()) {
				withResumed { DonationReminderDialog.show(supportFragmentManager) }
			} else if (
				WrapAvailability.isAvailable() &&
				settings.wrapPopupSeenYear < WrapAvailability.WRAP_YEAR &&
				WrapAvailability.shouldShowPopup(
					settings.wrapPopupSeenYear,
					withContext(Dispatchers.IO) { db.getStatsDao().getEarliestSessionTimestamp() },
				)
			) {
				withResumed {
					settings.wrapPopupSeenYear = WrapAvailability.WRAP_YEAR
					WrapPromoDialogFragment.show(supportFragmentManager)
				}
			} else if (!settings.isBackfillPrompted) {
				val connected = scrobblers.filter { it.isConnected }
				if (connected.isNotEmpty()) {
					val count = withContext(Dispatchers.Default) {
						backfillPlanner.countUnlinkedLibraryItems(connected.map { it.scrobblerService })
					}
					if (count > 0) {
						withResumed {
							TrackerBackfillPromptDialog.show(
								supportFragmentManager,
								unlinkedCount = count,
								serviceId = if (connected.size == 1) connected.first().scrobblerService.id else -1,
							)
						}
					}
				}
			}
		}
	}

	override fun onResume() {
		super.onResume()
		val enabled = communitySettings.isEnabled
		if (isCommunityEnabled != enabled) {
			isCommunityEnabled = enabled
		}
		invalidateOptionsMenu()
	}

	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		openCommentsFromNotification(intent)
	}

	/**
	 * One-time avatar picker prompt for existing community users who already opted in before custom
	 * profile pictures existed. Checks the server first when registered so a restored account that
	 * already picked an avatar elsewhere is never prompted again.
	 */
	private suspend fun shouldPromptExistingUserForAvatar(): Boolean {
		if (!communitySettings.isEnabled) return false
		if (communitySettings.nickname.isNullOrEmpty()) return false
		if (communitySettings.avatar != null || communitySettings.hasSeenAvatarPrompt) return false
		if (communitySettings.isRegistered) {
			val remote = withContext(Dispatchers.Default) {
				runCatchingCancellable { communityApi.hello() }.getOrNull()
			}
			if (!remote?.effectiveAvatar.isNullOrEmpty()) {
				return false
			}
		}
		return communitySettings.avatar == null && !communitySettings.hasSeenAvatarPrompt
	}

	/** A tapped reply notification: open that thread over whatever screen is showing. */
	private fun openCommentsFromNotification(intent: Intent?) {
		if (intent?.action != CommunityReplyNotifier.ACTION_OPEN_COMMENTS) return
		if (!communitySettings.isEnabled) {
			intent.action = null
			return
		}
		val workId = intent.getStringExtra(CommunityReplyNotifier.EXTRA_WORK_ID) ?: return
		val chapterId = intent.getLongExtra(CommunityReplyNotifier.EXTRA_CHAPTER_ID, 0L).takeIf { it != 0L }
		CommunityCommentsSheet.show(
			fm = supportFragmentManager,
			workId = workId,
			chapterId = chapterId,
			focusCommentId = intent.getStringExtra(CommunityReplyNotifier.EXTRA_COMMENT_ID),
		)
		// Consumed: a configuration change re-delivers the same intent, which must not reopen the sheet.
		intent.action = null
	}

	private fun canShowMyCommentsInSearchBar(competingActionCount: Int): Boolean {
		val barWidth = viewBinding.searchBar.width
		if (barWidth <= 0) return competingActionCount <= 1
		val density = resources.displayMetrics.density
		// Reserve space for search icon (48dp), overflow (48dp), padding (16dp),
		// competing bar actions (48dp each), and the My comments button itself (48dp).
		val reservedDp = 48f + 48f + 16f + 48f + (competingActionCount * 48f)
		val remainingDp = (barWidth / density) - reservedDp
		return remainingDp >= 96f
	}

	override fun onRestoreInstanceState(savedInstanceState: Bundle) {
		super.onRestoreInstanceState(savedInstanceState)
		adjustSearchUI(viewBinding.searchView.isShowing)
		navigationDelegate.syncSelectedItem()
	}

	override fun onFragmentChanged(fragment: Fragment, fromUser: Boolean) {
		adjustFabVisibility(topFragment = fragment)
		adjustAppbar(topFragment = fragment)
		// The search bar is shared by every section, so tell it which one it now belongs to: on History
		// and Favourites it narrows to that screen instead of suggesting across the whole library.
		searchSuggestionViewModel.setScope(
			when (fragment) {
				is HistoryListFragment -> SearchSuggestionScope.HISTORY
				is FavouritesContainerFragment -> SearchSuggestionScope.FAVOURITES
				else -> SearchSuggestionScope.ALL
			},
		)
		if (fromUser) {
			actionModeDelegate.finishActionMode()
			viewBinding.appbar.setExpanded(true)
		}
	}

	override fun addMenuProvider(provider: MenuProvider, owner: LifecycleOwner, state: Lifecycle.State) {
		if (provider !is MangaSearchMenuProvider) { // do not duplicate search menu item
			super.addMenuProvider(provider, owner, state)
		}
	}

	override fun onClick(v: View) {
		when (v.id) {
			R.id.fab, R.id.railFab -> viewModel.openLastReader()
		}
	}

	override fun onApplyWindowInsets(v: View, insets: WindowInsetsCompat): WindowInsetsCompat {
		val typeMask = WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		val searchBarDefaultMargin = resources.getDimensionPixelOffset(materialR.dimen.m3_searchbar_margin_horizontal)
		viewBinding.searchBar.updateLayoutParams<MarginLayoutParams> {
			marginEnd = searchBarDefaultMargin + barsInsets.end(v)
			marginStart = if (viewBinding.navRail != null) {
				searchBarDefaultMargin
			} else {
				searchBarDefaultMargin + barsInsets.start(v)
			}
		}
		viewBinding.bottomNav?.let { nav ->
			val isFloating = settings.isFloatingNavBar
			if (isFloating) {
				// The Compose face draws and centres its own pill, including its horizontal padding,
				// so this view only has to span the width and clear the system bars.
				nav.updatePadding(left = barsInsets.left, right = barsInsets.right, bottom = 0)
				nav.updateLayoutParams<MarginLayoutParams> {
					marginStart = 0
					marginEnd = 0
					bottomMargin = barsInsets.bottom + resources.getDimensionPixelOffset(R.dimen.margin_small)
				}
				nav.elevation = 0f
			} else {
				nav.updatePadding(left = barsInsets.left, right = barsInsets.right, bottom = barsInsets.bottom)
				nav.updateLayoutParams<MarginLayoutParams> {
					marginStart = 0
					marginEnd = 0
					bottomMargin = 0
				}
				nav.elevation = 0f
			}
		}
		viewBinding.navRail?.updateLayoutParams<MarginLayoutParams> {
			marginStart = barsInsets.start(v)
			topMargin = barsInsets.top
			bottomMargin = barsInsets.bottom
		}
		updateContainerBottomMargin()
		return insets.consume(v, typeMask, start = viewBinding.navRail != null).also {
			handleSearchSuggestionsInsets(it)
		}
	}

	override fun onLayoutChange(
		v: View?,
		left: Int,
		top: Int,
		right: Int,
		bottom: Int,
		oldLeft: Int,
		oldTop: Int,
		oldRight: Int,
		oldBottom: Int
	) {
		if (top != oldTop || bottom != oldBottom) {
			updateContainerBottomMargin()
		}
	}

	override fun onStateChanged(
		searchView: SearchView,
		previousState: SearchView.TransitionState,
		newState: SearchView.TransitionState,
	) {
		val wasOpened = previousState >= SearchView.TransitionState.SHOWING
		val isOpened = newState >= SearchView.TransitionState.SHOWING
		if (isOpened != wasOpened) {
			adjustSearchUI(isOpened)
		}
	}

	override fun onRemoveQuery(query: String) {
		searchSuggestionViewModel.deleteQuery(query)
	}

	override fun onSupportActionModeStarted(mode: ActionMode) {
		super.onSupportActionModeStarted(mode)
		adjustFabVisibility()
		bottomNav?.hide()
		(viewBinding.layoutSearch ?: viewBinding.searchBar).isInvisible = true
		updateContainerBottomMargin()
	}

	override fun onSupportActionModeFinished(mode: ActionMode) {
		super.onSupportActionModeFinished(mode)
		adjustFabVisibility()
		bottomNav?.show()
		(viewBinding.layoutSearch ?: viewBinding.searchBar).isInvisible = false
		updateContainerBottomMargin()
	}

	private fun onOpenReader(manga: Manga) {
		val fab = viewBinding.fab ?: viewBinding.navRail?.headerView
		router.openReader(manga, fab)
	}

	private fun onFeedCounterChanged(counter: Int) {
		navigationDelegate.setCounter(NavItem.FEED, counter)
	}

	private fun onIncognitoModeChanged(isIncognito: Boolean) {
		var options = viewBinding.searchView.getEditText().imeOptions
		options = if (isIncognito) {
			options or EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
		} else {
			options and EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING.inv()
		}
		viewBinding.searchView.getEditText().imeOptions = options
		invalidateOptionsMenu()
	}

	private fun onLoadingStateChanged(isLoading: Boolean) {
		val fab = viewBinding.fab ?: viewBinding.navRail?.headerView ?: return
		fab.isEnabled = !isLoading
	}

	private fun onResumeEnabledChanged(isEnabled: Boolean) {
		adjustFabVisibility(isResumeEnabled = isEnabled)
	}

	private fun onFirstStart() = try {
		lifecycleScope.launch(Dispatchers.Main) { // not a default `Main.immediate` dispatcher
			withContext(Dispatchers.Default) {
				LocalStorageCleanupWorker.enqueue(applicationContext)
			}
			withResumed {
				MangaPrefetchService.prefetchLast(this@MainActivity)
				requestNotificationsPermission()
				startService(Intent(this@MainActivity, LocalIndexUpdateService::class.java))
				startService(Intent(this@MainActivity, PeriodicalBackupService::class.java))
			}
		}
	} catch (e: IllegalStateException) {
		e.printStackTraceDebug()
	}

	private fun adjustAppbar(topFragment: Fragment) {
		if (topFragment is FavouritesContainerFragment) {
			viewBinding.appbar.fitsSystemWindows = true
			fadingAppbarMediator.bind()
		} else {
			viewBinding.appbar.fitsSystemWindows = false
			fadingAppbarMediator.unbind()
		}
	}

	private fun adjustFabVisibility(
		isResumeEnabled: Boolean = viewModel.isResumeEnabled.value,
		topFragment: Fragment? = navigationDelegate.primaryFragment,
		isSearchOpened: Boolean = viewBinding.searchView.isShowing,
	) {
		navigationDelegate.navRailHeader?.railFab?.isVisible = isResumeEnabled
		val shouldShowResume = isResumeEnabled &&
			!actionModeDelegate.isActionModeStarted &&
			!isSearchOpened &&
			topFragment is HistoryListFragment
		// The floating bar carries its own round continue button beside the pill, so the layout's
		// extended FAB stays hidden while that face is in use.
		val floatingNav = viewBinding.bottomNav as? FloatingBottomNavigationView
		val isComposeNav = floatingNav != null && settings.isFloatingNavBar
		floatingNav?.setContinueVisible(shouldShowResume && isComposeNav)
		val fab = viewBinding.fab ?: return
		if (shouldShowResume && !isComposeNav) {
			if (!fab.isVisible) {
				fab.show()
			}
		} else {
			if (fab.isVisible) {
				fab.hide()
			}
		}
	}

	private fun adjustSearchUI(isOpened: Boolean) {
		val appBarScrollFlags = if (isOpened) {
			SCROLL_FLAG_NO_SCROLL
		} else {
			SCROLL_FLAG_SCROLL or SCROLL_FLAG_ENTER_ALWAYS or SCROLL_FLAG_SNAP
		}
		viewBinding.insetsHolder.updateLayoutParams<AppBarLayout.LayoutParams> {
			scrollFlags = appBarScrollFlags
		}
		adjustFabVisibility(isSearchOpened = isOpened)
		bottomNav?.showOrHide(!isOpened)
		updateContainerBottomMargin()
	}

	private fun requestNotificationsPermission() {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ContextCompat.checkSelfPermission(
				this,
				Manifest.permission.POST_NOTIFICATIONS,
			) != PERMISSION_GRANTED
		) {
			ActivityCompat.requestPermissions(
				this,
				arrayOf(Manifest.permission.POST_NOTIFICATIONS),
				1,
			)
		}
	}

	private fun handleSearchSuggestionsInsets(insets: WindowInsetsCompat) {
		val typeMask = WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars()
		val barsInsets = insets.getInsets(typeMask)
		viewBinding.recyclerViewSearch.setPadding(barsInsets.left, 0, barsInsets.right, barsInsets.bottom)
	}

	private fun initSearch() {
		val listener = SearchSuggestionListenerImpl(router, viewBinding.searchView, searchSuggestionViewModel)
		// Keep the collapsed bar showing the active filter, and offer a way out of it. The SearchView and
		// SearchBar hold their own text, so hiding the overlay does not carry the query across by itself.
		addMenuProvider(
			ScreenFilterMenuProvider(
				isFilterActive = { activeScreenFilter.isNotEmpty() },
				onClear = {
					viewBinding.searchView.setText("")
					// Dropping the mode clears that screen's filter, so this is the only call needed.
					searchSuggestionViewModel.setScoped(false)
				},
			),
		)
		screenSearchQuery.activeQuery.observe(this) { query ->
			activeScreenFilter = query
			viewBinding.searchBar.setText(query)
			invalidateOptionsMenu()
		}
		val adapter = SearchSuggestionAdapter(listener)
		viewBinding.searchView.toolbar.addMenuProvider(
			SearchSuggestionMenuProvider(this, voiceInputLauncher, searchSuggestionViewModel),
		)
		viewBinding.searchView.editText.addTextChangedListener(listener)
		viewBinding.recyclerViewSearch.adapter = adapter
		viewBinding.searchView.editText.setOnEditorActionListener(listener)

		viewBinding.searchView.observeState()
			.map { it >= SearchView.TransitionState.SHOWING }
			.distinctUntilChanged()
			.flatMapLatest { isShowing ->
				if (isShowing) {
					searchSuggestionViewModel.suggestion
				} else {
					emptyFlow()
				}
			}.observe(this, adapter)
		searchSuggestionViewModel.onError.observeEvent(
			this,
			SnackbarErrorObserver(viewBinding.recyclerViewSearch, null),
		)
		ItemTouchHelper(SearchSuggestionItemCallback(this))
			.attachToRecyclerView(viewBinding.recyclerViewSearch)
	}

	private fun setNavbarPinned(isPinned: Boolean) {
		val bottomNavBar = viewBinding.bottomNav
		bottomNavBar?.isPinned = isPinned || settings.isFloatingNavBar
		for (view in viewBinding.appbar.children) {
			val lp = view.layoutParams as? AppBarLayout.LayoutParams ?: continue
			val scrollFlags = if (isPinned) {
				lp.scrollFlags and SCROLL_FLAG_SCROLL.inv()
			} else {
				lp.scrollFlags or SCROLL_FLAG_SCROLL
			}
			if (scrollFlags != lp.scrollFlags) {
				lp.scrollFlags = scrollFlags
				view.layoutParams = lp
			}
		}
		updateContainerBottomMargin()
	}

	/**
	 * Keeps what is under a bar that stays up within reach. The old full-width bar takes its own strip, and the content stops
	 * above it. The floating one is over the content instead: the content moves up when the search bar scrolls away, and a
	 * margin would then open a blank strip right where the old bar used to be. There the room the bar covers goes to the
	 * lists as part of the bottom inset, so they go on under it and still stop above it at the end.
	 */
	private fun updateContainerBottomMargin() {
		val bottomNavBar = viewBinding.bottomNav ?: return
		val isFloating = settings.isFloatingNavBar
		val isUp = bottomNavBar.isPinned && bottomNavBar.isShownOrShowing
		val newMargin = if (isUp && !isFloating) bottomNavBar.height else 0
		with(viewBinding.container) {
			val params = layoutParams as MarginLayoutParams
			if (params.bottomMargin != newMargin) {
				params.bottomMargin = newMargin
				layoutParams = params
			}
		}
		val cover = if (isUp && isFloating) bottomNavBar.height + bottomNavBar.marginBottom else 0
		if (cover != floatingNavCover) {
			floatingNavCover = cover
			viewBinding.container.requestApplyInsets()
		}
	}

	/** See [updateContainerBottomMargin]. */
	private fun WindowInsetsCompat.withFloatingNavCover(): WindowInsetsCompat {
		val cover = floatingNavCover
		val navigationBars = getInsets(WindowInsetsCompat.Type.navigationBars())
		if (navigationBars.bottom >= cover) {
			return this
		}
		return WindowInsetsCompat.Builder(this)
			.setInsets(
				WindowInsetsCompat.Type.navigationBars(),
				Insets.of(navigationBars.left, navigationBars.top, navigationBars.right, cover),
			)
			.build()
	}

	private fun SearchView.observeState() = callbackFlow {
		val listener = SearchView.TransitionListener { _, _, state ->
			trySendBlocking(state)
		}
		addTransitionListener(listener)
		awaitClose { removeTransitionListener(listener) }
	}
}
