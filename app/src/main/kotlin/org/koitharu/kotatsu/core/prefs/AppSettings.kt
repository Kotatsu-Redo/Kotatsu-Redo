package org.koitharu.kotatsu.core.prefs

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.FloatRange
import androidx.appcompat.app.AppCompatDelegate
import androidx.collection.ArraySet
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.model.ZoomMode
import org.koitharu.kotatsu.core.network.DoHProvider
import org.koitharu.kotatsu.core.util.ext.connectivityManager
import org.koitharu.kotatsu.core.util.ext.getEnumValue
import org.koitharu.kotatsu.core.util.ext.observeChanges
import org.koitharu.kotatsu.core.util.ext.putAll
import org.koitharu.kotatsu.core.util.ext.putEnumValue
import org.koitharu.kotatsu.core.util.ext.takeIfReadable
import org.koitharu.kotatsu.core.util.ext.toUriOrNull
import org.koitharu.kotatsu.explore.data.SourcesSortOrder
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.util.find
import org.koitharu.kotatsu.parsers.util.mapNotNullToSet
import org.koitharu.kotatsu.parsers.util.mapToSet
import org.koitharu.kotatsu.parsers.util.nullIfEmpty
import org.koitharu.kotatsu.reader.domain.ReaderColorFilter
import org.koitharu.kotatsu.reader.text.TextDirection
import org.koitharu.kotatsu.reader.text.TextFlow
import org.koitharu.kotatsu.reader.text.TextFont
import org.koitharu.kotatsu.reader.text.TextPageAnimation
import org.koitharu.kotatsu.reader.text.TextReaderSettings
import org.koitharu.kotatsu.reader.text.TextTheme
import java.io.File
import java.net.Proxy
import java.util.EnumSet
import java.util.HashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppSettings @Inject constructor(@ApplicationContext context: Context) {

	private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
	private val connectivityManager = context.connectivityManager
	private val mangaListBadgesDefault = ArraySet(context.resources.getStringArray(R.array.values_list_badges))

	init {
		if (!prefs.contains(KEY_COLOR_THEME)) {
			// Preserve the previous default for existing installs upgrading to this version,
			// while defaulting brand-new installs to Expressive (when Dynamic Colors are available).
			val isExistingInstall = prefs.all.isNotEmpty() || context.getDatabasePath("kotatsu-db").exists()
			val initialScheme = if (isExistingInstall) ColorScheme.legacyDefault else ColorScheme.default
			prefs.edit { putEnumValue(KEY_COLOR_THEME, initialScheme) }
		}
		if (prefs.contains(KEY_DISCORD_TOKEN_LEGACY)) {
			prefs.edit { remove(KEY_DISCORD_TOKEN_LEGACY) }
		}
	}

	var listMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE, ListMode.GRID)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE, value) }

	val theme: Int
		get() = prefs.getString(KEY_THEME, null)?.toIntOrNull()
			?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM

	val colorScheme: ColorScheme
		get() = prefs.getEnumValue(KEY_COLOR_THEME, ColorScheme.default)

	val isAmoledTheme: Boolean
		get() = prefs.getBoolean(KEY_THEME_AMOLED, false)

	var mainNavItems: List<NavItem>
		get() {
			val raw = prefs.getString(KEY_NAV_MAIN, null)?.split(',')
			return if (raw.isNullOrEmpty()) {
				listOf(NavItem.HISTORY, NavItem.FAVORITES, NavItem.EXPLORE, NavItem.STATS, NavItem.FEED)
			} else {
				withStatsTab(raw.mapNotNull { x -> NavItem.entries.find(x) }.ifEmpty { listOf(NavItem.EXPLORE) })
			}
		}
		set(value) {
			prefs.edit {
				putString(KEY_NAV_MAIN, value.joinToString(",") { it.name })
			}
		}

	val isNavLabelsVisible: Boolean
		get() = prefs.getBoolean(KEY_NAV_LABELS, true)

	val isNavBarPinned: Boolean
		get() = prefs.getBoolean(KEY_NAV_PINNED, false)

	val isFloatingNavBar: Boolean
		get() = if (prefs.contains(KEY_FLOATING_NAV)) {
			prefs.getBoolean(KEY_FLOATING_NAV, false)
		} else {
			colorScheme == ColorScheme.EXPRESSIVE
		}

	val isMainFabEnabled: Boolean
		get() = prefs.getBoolean(KEY_MAIN_FAB, true)

	var gridSize: Int
		get() = prefs.getInt(KEY_GRID_SIZE, 100)
		set(value) = prefs.edit { putInt(KEY_GRID_SIZE, value) }

	var gridSizePages: Int
		get() = prefs.getInt(KEY_GRID_SIZE_PAGES, 100)
		set(value) = prefs.edit { putInt(KEY_GRID_SIZE_PAGES, value) }

	/** The covers of the Explore tab, set apart from the library's: its charts are laid out closer together. */
	var gridSizeDiscover: Int
		get() = prefs.getInt(KEY_GRID_SIZE_DISCOVER, 100)
		set(value) = prefs.edit { putInt(KEY_GRID_SIZE_DISCOVER, value) }

	val isQuickFilterEnabled: Boolean
		get() = prefs.getBoolean(KEY_QUICK_FILTER, true)

	val isDescriptionExpanded: Boolean
		get() = !prefs.getBoolean(KEY_COLLAPSE_DESCRIPTION, true)

	var coverBackgroundStyle: CoverBackgroundStyle
		get() = prefs.getEnumValue(KEY_COVER_BG_STYLE, CoverBackgroundStyle.BALANCED_BLEED)
		set(value) = prefs.edit { putEnumValue(KEY_COVER_BG_STYLE, value) }

	var coverBackgroundBlur: Int
		get() = prefs.getInt(KEY_COVER_BG_BLUR, DEFAULT_COVER_BG_BLUR).coerceIn(0, 100)
		set(value) = prefs.edit { putInt(KEY_COVER_BG_BLUR, value.coerceIn(0, 100)) }

	var coverBackgroundBrightness: Int
		get() = prefs.getInt(KEY_COVER_BG_BRIGHTNESS, DEFAULT_COVER_BG_BRIGHTNESS).coerceIn(10, 70)
		set(value) = prefs.edit { putInt(KEY_COVER_BG_BRIGHTNESS, value.coerceIn(10, 70)) }

	var isCoverBackgroundBottomBleed: Boolean
		get() = prefs.getBoolean(KEY_COVER_BG_BOTTOM_BLEED, true)
		set(value) = prefs.edit { putBoolean(KEY_COVER_BG_BOTTOM_BLEED, value) }

	var historyListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_HISTORY, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_HISTORY, value) }

	var suggestionsListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_SUGGESTIONS, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_SUGGESTIONS, value) }

	var favoritesListMode: ListMode
		get() = prefs.getEnumValue(KEY_LIST_MODE_FAVORITES, listMode)
		set(value) = prefs.edit { putEnumValue(KEY_LIST_MODE_FAVORITES, value) }


	var isNsfwContentDisabled: Boolean
		get() = prefs.getBoolean(KEY_DISABLE_NSFW, false)
		set(value) = prefs.edit { putBoolean(KEY_DISABLE_NSFW, value) }

	var appLocales: LocaleListCompat
		get() {
			val raw = prefs.getString(KEY_APP_LOCALE, null)
			return LocaleListCompat.forLanguageTags(raw)
		}
		set(value) {
			prefs.edit {
				putString(KEY_APP_LOCALE, value.toLanguageTags())
			}
		}

	var isReaderDoubleOnLandscape: Boolean
		get() = prefs.getBoolean(KEY_READER_DOUBLE_PAGES, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_DOUBLE_PAGES, value) }

	var isReaderDoubleOnFoldable: Boolean
		get() = prefs.getBoolean(KEY_READER_DOUBLE_FOLDABLE, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_DOUBLE_FOLDABLE, value) }

	var isReaderDoubleCoverPage: Boolean
		get() = prefs.getBoolean(KEY_READER_DOUBLE_COVER_PAGE, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_DOUBLE_COVER_PAGE, value) }

	@get:FloatRange(0.0, 1.0)
	var readerDoublePagesSensitivity: Float
		get() = getFloatCompat(KEY_READER_DOUBLE_PAGES_SENSITIVITY, 0.5f).coerceIn(0f, 1f)
		set(@FloatRange(0.0, 1.0) value) = prefs.edit { putFloat(KEY_READER_DOUBLE_PAGES_SENSITIVITY, value) }

	val readerScreenOrientation: Int
		get() = prefs.getString(KEY_READER_ORIENTATION, null)?.toIntOrNull()
			?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

	val isReaderVolumeButtonsEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_VOLUME_BUTTONS, false)

	val isReaderZoomButtonsEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_ZOOM_BUTTONS, false)

	val isReaderControlAlwaysLTR: Boolean
		get() = prefs.getBoolean(KEY_READER_CONTROL_LTR, false)

	val isReaderNavigationInverted: Boolean
		get() = prefs.getBoolean(KEY_READER_NAVIGATION_INVERTED, false)

	val isReaderFullscreenEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_FULLSCREEN, true)

	val isReaderOptimizationEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_OPTIMIZE, false)

	val isEInkFlashEnabled: Boolean
		get() = prefs.getBoolean(KEY_EINK_FLASH, false)

	val eInkFlashDuration: Int
		get() = prefs.getInt(KEY_EINK_FLASH_DURATION, 300).coerceIn(100, 1000)

	val eInkFlashEvery: Int
		get() = prefs.getInt(KEY_EINK_FLASH_EVERY, 1).coerceAtLeast(1)

	val eInkFlashColor: EInkFlashColor
		get() = prefs.getEnumValue(KEY_EINK_FLASH_COLOR, EInkFlashColor.WHITE)

	val readerControls: Set<ReaderControl>
		get() = prefs.getStringSet(KEY_READER_CONTROLS, null)?.mapNotNullTo(EnumSet.noneOf(ReaderControl::class.java)) {
			ReaderControl.entries.find(it)
		} ?: ReaderControl.DEFAULT

	val isOfflineCheckDisabled: Boolean
		get() = prefs.getBoolean(KEY_OFFLINE_DISABLED, false)

	var isAllFavouritesVisible: Boolean
		get() = prefs.getBoolean(KEY_ALL_FAVOURITES_VISIBLE, true)
		set(value) = prefs.edit { putBoolean(KEY_ALL_FAVOURITES_VISIBLE, value) }

	val isTrackerEnabled: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_ENABLED, true)

	val isTrackerWifiOnly: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_WIFI_ONLY, false)

	val trackerFrequencyFactor: Float
		get() = prefs.getString(KEY_TRACKER_FREQUENCY, null)?.toFloatOrNull() ?: 1f

	/**
	 * How often to run a background sync, in hours, or `0` to only sync when local data changes.
	 * Applied by SyncController.updateSyncSchedule.
	 */
	val syncPeriodHours: Int
		get() = prefs.getString(KEY_SYNC_PERIOD, null)?.toIntOrNull() ?: SYNC_PERIOD_DEFAULT

	val isTrackerNotificationsEnabled: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_NOTIFICATIONS, true)

	val isTrackerNsfwDisabled: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_NO_NSFW, false)

	val trackerDownloadStrategy: TrackerDownloadStrategy
		get() = prefs.getEnumValue(KEY_TRACKER_DOWNLOAD, TrackerDownloadStrategy.DISABLED)

	var isTrackerUnstuckMigrationDone: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_UNSTUCK_MIGRATION_V4, false)
		set(value) = prefs.edit { putBoolean(KEY_TRACKER_UNSTUCK_MIGRATION_V4, value) }

	var isTrackerProgressRefreshDone: Boolean
		get() = prefs.getBoolean(KEY_TRACKER_PROGRESS_REFRESH_V1, false)
		set(value) = prefs.edit { putBoolean(KEY_TRACKER_PROGRESS_REFRESH_V1, value) }

	var notificationSound: Uri
		get() = prefs.getString(KEY_NOTIFICATIONS_SOUND, null)?.toUriOrNull()
			?: Settings.System.DEFAULT_NOTIFICATION_URI
		set(value) = prefs.edit { putString(KEY_NOTIFICATIONS_SOUND, value.toString()) }

	val notificationVibrate: Boolean
		get() = prefs.getBoolean(KEY_NOTIFICATIONS_VIBRATE, false)

	val notificationLight: Boolean
		get() = prefs.getBoolean(KEY_NOTIFICATIONS_LIGHT, true)

	val readerAnimation: ReaderAnimation
		get() = prefs.getEnumValue(KEY_READER_ANIMATION, ReaderAnimation.DEFAULT)

	val readerBackground: ReaderBackground
		get() = prefs.getEnumValue(KEY_READER_BACKGROUND, ReaderBackground.DEFAULT)

	val defaultReaderMode: ReaderMode
		get() = prefs.getEnumValue(KEY_READER_MODE, ReaderMode.STANDARD)

	val isReaderModeDetectionEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_MODE_DETECT, true)

	var isHistoryGroupingEnabled: Boolean
		get() = prefs.getBoolean(KEY_HISTORY_GROUPING, true)
		set(value) = prefs.edit { putBoolean(KEY_HISTORY_GROUPING, value) }

	var isUpdatedGroupingEnabled: Boolean
		get() = prefs.getBoolean(KEY_UPDATED_GROUPING, true)
		set(value) = prefs.edit { putBoolean(KEY_UPDATED_GROUPING, value) }

	var isFeedHeaderVisible: Boolean
		get() = prefs.getBoolean(KEY_FEED_HEADER, true)
		set(value) = prefs.edit { putBoolean(KEY_FEED_HEADER, value) }

	val progressIndicatorMode: ProgressIndicatorMode
		get() = prefs.getEnumValue(KEY_PROGRESS_INDICATORS, ProgressIndicatorMode.PERCENT_READ)

	var incognitoModeForNsfw: TriStateOption
		get() = prefs.getEnumValue(KEY_INCOGNITO_NSFW, TriStateOption.ASK)
		set(value) = prefs.edit { putEnumValue(KEY_INCOGNITO_NSFW, value) }

	fun isNsfwIncognitoDisabledFor(mangaId: Long): Boolean {
		val ids = prefs.getStringSet(KEY_INCOGNITO_NSFW_DISABLED_MANGA, null) ?: return false
		return mangaId.toString() in ids
	}

	fun disableNsfwIncognitoFor(mangaId: Long) {
		val updated = HashSet(prefs.getStringSet(KEY_INCOGNITO_NSFW_DISABLED_MANGA, null).orEmpty())
		if (updated.add(mangaId.toString())) {
			prefs.edit { putStringSet(KEY_INCOGNITO_NSFW_DISABLED_MANGA, updated) }
		}
	}

	var isIncognitoModeEnabled: Boolean
		get() = prefs.getBoolean(KEY_INCOGNITO_MODE, false)
		set(value) = prefs.edit { putBoolean(KEY_INCOGNITO_MODE, value) }

	val isReaderMultiTaskEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_MULTITASK, false)

	var isChaptersReverse: Boolean
		get() = prefs.getBoolean(KEY_REVERSE_CHAPTERS, false)
		set(value) = prefs.edit { putBoolean(KEY_REVERSE_CHAPTERS, value) }

	var isChaptersGridView: Boolean
		get() = prefs.getBoolean(KEY_GRID_VIEW_CHAPTERS, false)
		set(value) = prefs.edit { putBoolean(KEY_GRID_VIEW_CHAPTERS, value) }

	val zoomMode: ZoomMode
		get() = prefs.getEnumValue(KEY_ZOOM_MODE, ZoomMode.FIT_CENTER)

	val trackSources: Set<String>
		get() = prefs.getStringSet(KEY_TRACK_SOURCES, null) ?: setOf(TRACK_FAVOURITES)

	var appPassword: String?
		get() = prefs.getString(KEY_APP_PASSWORD, null)
		set(value) = prefs.edit {
			if (value != null) putString(KEY_APP_PASSWORD, value) else remove(KEY_APP_PASSWORD)
		}

	var isAppPasswordNumeric: Boolean
		get() = prefs.getBoolean(KEY_APP_PASSWORD_NUMERIC, false)
		set(value) = prefs.edit { putBoolean(KEY_APP_PASSWORD_NUMERIC, value) }

	val searchSuggestionTypes: Set<SearchSuggestionType>
		get() = prefs.getStringSet(KEY_SEARCH_SUGGESTION_TYPES, null)?.let { stringSet ->
			stringSet.mapNotNullTo(EnumSet.noneOf(SearchSuggestionType::class.java)) { x ->
				enumValueOf<SearchSuggestionType>(x)
			}
		} ?: EnumSet.allOf(SearchSuggestionType::class.java)

	var isBiometricProtectionEnabled: Boolean
		get() = prefs.getBoolean(KEY_PROTECT_APP_BIOMETRIC, true)
		set(value) = prefs.edit { putBoolean(KEY_PROTECT_APP_BIOMETRIC, value) }

	val isMirrorSwitchingEnabled: Boolean
		get() = prefs.getBoolean(KEY_MIRROR_SWITCHING, false)

	val isExitConfirmationEnabled: Boolean
		get() = prefs.getBoolean(KEY_EXIT_CONFIRM, false)

	val isDynamicShortcutsEnabled: Boolean
		get() = prefs.getBoolean(KEY_SHORTCUTS, true)

	/**
	 * Keep adult manga out of the launcher's long-press shortcuts.
	 *
	 * Defaults to `true`, unlike the other per-surface NSFW switches: the home screen is visible to
	 * anyone holding the phone, not just to whoever opened the app.
	 */
	val isShortcutsNsfwDisabled: Boolean
		get() = prefs.getBoolean(KEY_SHORTCUTS_NO_NSFW, true)

	val isUnstableUpdatesAllowed: Boolean
		get() = prefs.getBoolean(KEY_UPDATES_UNSTABLE, false)

	val isPagesTabEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_TAB, true)

	val defaultDetailsTab: Int
		get() = if (isPagesTabEnabled) {
			val raw = prefs.getString(KEY_DETAILS_TAB, null)?.toIntOrNull() ?: -1
			if (raw == -1) {
				lastDetailsTab
			} else {
				raw
			}.coerceIn(0, 2)
		} else {
			0
		}

	var lastDetailsTab: Int
		get() = prefs.getInt(KEY_DETAILS_LAST_TAB, 0)
		set(value) = prefs.edit { putInt(KEY_DETAILS_LAST_TAB, value) }

	val isContentPrefetchEnabled: Boolean
		get() {
			if (isBackgroundNetworkRestricted()) {
				return false
			}
			val policy =
				NetworkPolicy.from(prefs.getString(KEY_PREFETCH_CONTENT, null), NetworkPolicy.NEVER)
			return policy.isNetworkAllowed(connectivityManager)
		}

	var sourcesSortOrder: SourcesSortOrder
		get() = prefs.getEnumValue(KEY_SOURCES_ORDER, SourcesSortOrder.SCORE)
		set(value) = prefs.edit { putEnumValue(KEY_SOURCES_ORDER, value) }

	var isSourcesGridMode: Boolean
		get() = prefs.getBoolean(KEY_SOURCES_GRID, true)
		set(value) = prefs.edit { putBoolean(KEY_SOURCES_GRID, value) }

	var sourcesVersion: Int
		get() = prefs.getInt(KEY_SOURCES_VERSION, 0)
		set(value) = prefs.edit { putInt(KEY_SOURCES_VERSION, value) }

	/** Sources were added by parsers downloaded since the list of new ones was last looked at. */
	var hasNewDownloadedSources: Boolean
		get() = prefs.getBoolean(KEY_SOURCES_NEW_DOWNLOADED, false)
		set(value) = prefs.edit { putBoolean(KEY_SOURCES_NEW_DOWNLOADED, value) }

	/** Whether newer parsers than the app's own are looked for and taken in, see ParsersUpdater. */
	val isParsersAutoUpdateEnabled: Boolean
		get() = prefs.getBoolean(KEY_PARSERS_AUTO_UPDATE, true)

	var isAllSourcesEnabled: Boolean
		get() = prefs.getBoolean(KEY_SOURCES_ENABLED_ALL, false)
		set(value) = prefs.edit { putBoolean(KEY_SOURCES_ENABLED_ALL, value) }

	var activeSourcePresetId: Long
		get() = getLongCompat(KEY_ACTIVE_SOURCE_PRESET, 0L)
		set(value) = prefs.edit { putLong(KEY_ACTIVE_SOURCE_PRESET, value) }

	val isPagesNumbersEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_NUMBERS, false)

	val screenshotsPolicy: ScreenshotsPolicy
		get() = prefs.getEnumValue(KEY_SCREENSHOTS_POLICY, ScreenshotsPolicy.ALLOW)

	var userSpecifiedMangaDirectories: Set<File>
		get() {
			val set = prefs.getStringSet(KEY_LOCAL_MANGA_DIRS, emptySet()).orEmpty()
			return set.mapNotNullToSet { File(it).takeIfReadable() }
		}
		set(value) {
			val set = value.mapToSet { it.absolutePath }
			prefs.edit { putStringSet(KEY_LOCAL_MANGA_DIRS, set) }
		}

	var mangaStorageDir: File?
		get() = prefs.getString(KEY_LOCAL_STORAGE, null)?.let {
			File(it)
		}?.takeIf { it.exists() && it in userSpecifiedMangaDirectories }
		set(value) = prefs.edit {
			if (value == null) {
				remove(KEY_LOCAL_STORAGE)
			} else {
				val userDirs = userSpecifiedMangaDirectories
				if (value !in userDirs) {
					userSpecifiedMangaDirectories = userDirs + value
				}
				putString(KEY_LOCAL_STORAGE, value.path)
			}
		}

	var allowDownloadOnMeteredNetwork: TriStateOption
		get() = prefs.getEnumValue(KEY_DOWNLOADS_METERED_NETWORK, TriStateOption.ASK)
		set(value) = prefs.edit { putEnumValue(KEY_DOWNLOADS_METERED_NETWORK, value) }

	val preferredDownloadFormat: DownloadFormat
		get() = prefs.getEnumValue(KEY_DOWNLOADS_FORMAT, DownloadFormat.AUTOMATIC)

	var isSuggestionsEnabled: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS, true)
		set(value) = prefs.edit { putBoolean(KEY_SUGGESTIONS, value) }

	val isSuggestionsWiFiOnly: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_WIFI_ONLY, false)

	val isSuggestionsExcludeNsfw: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_EXCLUDE_NSFW, false)

	val isSuggestionsIncludeDisabledSources: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_DISABLED_SOURCES, false)

	val isSuggestionsNotificationAvailable: Boolean
		get() = prefs.getBoolean(KEY_SUGGESTIONS_NOTIFICATIONS, false)

	val suggestionsTagsBlacklist: Set<String>
		get() {
			val string = prefs.getString(KEY_SUGGESTIONS_EXCLUDE_TAGS, null)?.trimEnd(' ', ',')
			if (string.isNullOrEmpty()) {
				return emptySet()
			}
			return string.split(',').mapToSet { it.trim() }
		}

	val isReaderBarEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_BAR, true)

	val isReaderBarTransparent: Boolean
		get() = prefs.getBoolean(KEY_READER_BAR_TRANSPARENT, true)

	val isReaderChapterToastEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_CHAPTER_TOAST, true)

	val isReaderKeepScreenOn: Boolean
		get() = prefs.getBoolean(KEY_READER_SCREEN_ON, true)

	/** How books are shown in the text reader; the sheet that edits them writes through [textReaderSettings]. */
	var textReaderSettings: TextReaderSettings
		get() = TextReaderSettings(
			fontSizePercent = prefs.getInt(KEY_TEXT_READER_FONT_SIZE, TextReaderSettings.DEFAULT_FONT_SIZE),
			lineHeight = getFloatCompat(KEY_TEXT_READER_LINE_HEIGHT, TextReaderSettings.DEFAULT_LINE_HEIGHT),
			marginDp = prefs.getInt(KEY_TEXT_READER_MARGIN, TextReaderSettings.DEFAULT_MARGIN),
			paragraphSpacingDp = prefs.getInt(KEY_TEXT_READER_PARAGRAPH_SPACING, TextReaderSettings.DEFAULT_PARAGRAPH_SPACING),
			firstLineIndent = prefs.getBoolean(KEY_TEXT_READER_FIRST_LINE_INDENT, false),
			justify = prefs.getBoolean(KEY_TEXT_READER_JUSTIFY, false),
			showFooter = prefs.getBoolean(KEY_TEXT_READER_FOOTER, true),
			showTtsButton = prefs.getBoolean(KEY_TEXT_READER_TTS_BUTTON, true),
			seamlessChapters = prefs.getBoolean(KEY_TEXT_READER_SEAMLESS, true),
			pageAnimation = TextPageAnimation.fromName(prefs.getString(KEY_TEXT_READER_PAGE_ANIM, null)),
			font = prefs.getString(KEY_TEXT_READER_FONT, null)
				?.let { name -> TextFont.entries.firstOrNull { it.name == name } } ?: TextFont.BOOK,
			theme = prefs.getString(KEY_TEXT_READER_THEME, null)
				?.let { name -> TextTheme.entries.firstOrNull { it.name == name } } ?: TextTheme.APP,
			flow = TextFlow.fromName(prefs.getString(KEY_TEXT_READER_FLOW, null)),
			direction = TextDirection.fromName(prefs.getString(KEY_TEXT_READER_DIRECTION, null)),
			autoscrollSpeed = getFloatCompat(KEY_TEXT_READER_AUTOSCROLL, TextReaderSettings.DEFAULT_AUTOSCROLL_SPEED),
			speechRate = getFloatCompat(KEY_TEXT_READER_SPEECH_RATE, TextReaderSettings.DEFAULT_SPEECH_RATE),
			customFontName = prefs.getString(KEY_TEXT_READER_CUSTOM_FONT_NAME, null),
		).coerced()
		set(value) = prefs.edit {
			val v = value.coerced()
			putInt(KEY_TEXT_READER_FONT_SIZE, v.fontSizePercent)
			putFloat(KEY_TEXT_READER_LINE_HEIGHT, v.lineHeight)
			putInt(KEY_TEXT_READER_MARGIN, v.marginDp)
			putInt(KEY_TEXT_READER_PARAGRAPH_SPACING, v.paragraphSpacingDp)
			putBoolean(KEY_TEXT_READER_FIRST_LINE_INDENT, v.firstLineIndent)
			putBoolean(KEY_TEXT_READER_JUSTIFY, v.justify)
			putBoolean(KEY_TEXT_READER_FOOTER, v.showFooter)
			putBoolean(KEY_TEXT_READER_TTS_BUTTON, v.showTtsButton)
			putBoolean(KEY_TEXT_READER_SEAMLESS, v.seamlessChapters)
			putString(KEY_TEXT_READER_PAGE_ANIM, v.pageAnimation.name)
			putString(KEY_TEXT_READER_FONT, v.font.name)
			putString(KEY_TEXT_READER_THEME, v.theme.name)
			putString(KEY_TEXT_READER_FLOW, v.flow.name)
			putString(KEY_TEXT_READER_DIRECTION, v.direction.name)
			putFloat(KEY_TEXT_READER_AUTOSCROLL, v.autoscrollSpeed)
			putFloat(KEY_TEXT_READER_SPEECH_RATE, v.speechRate)
			putString(KEY_TEXT_READER_CUSTOM_FONT_NAME, v.customFontName)
		}

	/**
	 * How fast the reader reads, in characters a minute, as learned from their progress; null until something has been
	 * learned. Text in Chinese, Japanese and Korean has a speed of its own, as a character holds more there.
	 */
	fun getTextReadingSpeed(isCjk: Boolean): Float? {
		val key = if (isCjk) KEY_TEXT_READER_CPM_CJK else KEY_TEXT_READER_CPM
		return getFloatCompat(key, 0f).takeIf { it.isFinite() && it > 0f }
	}

	fun setTextReadingSpeed(isCjk: Boolean, cpm: Float) = prefs.edit {
		putFloat(if (isCjk) KEY_TEXT_READER_CPM_CJK else KEY_TEXT_READER_CPM, cpm)
	}

	/** The name of the speech voice the reader chose for a language (see SpeechVoices.languageKey), or null for none. */
	fun getTextVoice(languageKey: String): String? =
		prefs.getString(KEY_TEXT_READER_VOICE_PREFIX + languageKey, null)?.takeIf { it.isNotEmpty() }

	fun setTextVoice(languageKey: String, voiceName: String?) = prefs.edit {
		if (voiceName == null) remove(KEY_TEXT_READER_VOICE_PREFIX + languageKey)
		else putString(KEY_TEXT_READER_VOICE_PREFIX + languageKey, voiceName)
	}

	var readerColorFilter: ReaderColorFilter?
		get() = runCatching {
			ReaderColorFilter(
				brightness = getFloatCompat(KEY_CF_BRIGHTNESS, ReaderColorFilter.EMPTY.brightness),
				contrast = getFloatCompat(KEY_CF_CONTRAST, ReaderColorFilter.EMPTY.contrast),
				isInverted = prefs.getBoolean(KEY_CF_INVERTED, ReaderColorFilter.EMPTY.isInverted),
				isGrayscale = prefs.getBoolean(KEY_CF_GRAYSCALE, ReaderColorFilter.EMPTY.isGrayscale),
				isBookBackground = prefs.getBoolean(KEY_CF_BOOK, ReaderColorFilter.EMPTY.isBookBackground),
			).takeUnless { it.isEmpty }
		}.getOrNull()
		set(value) {
			prefs.edit {
				if (value != null) {
					putFloat(KEY_CF_BRIGHTNESS, value.brightness)
					putFloat(KEY_CF_CONTRAST, value.contrast)
					putBoolean(KEY_CF_INVERTED, value.isInverted)
					putBoolean(KEY_CF_GRAYSCALE, value.isGrayscale)
					putBoolean(KEY_CF_BOOK, value.isBookBackground)
				} else {
					remove(KEY_CF_BRIGHTNESS)
					remove(KEY_CF_CONTRAST)
					remove(KEY_CF_INVERTED)
					remove(KEY_CF_GRAYSCALE)
					remove(KEY_CF_BOOK)
				}
			}
		}

	val imagesProxy: Int
		get() {
			val raw = prefs.getString(KEY_IMAGES_PROXY, null)?.toIntOrNull()
			return raw ?: if (prefs.getBoolean(KEY_IMAGES_PROXY_OLD, false)) 0 else -1
		}

	val dnsOverHttps: DoHProvider
		get() = prefs.getEnumValue(KEY_DOH, DoHProvider.NONE)

	var isSSLBypassEnabled: Boolean
		get() = prefs.getBoolean(KEY_SSL_BYPASS, false)
		set(value) = prefs.edit { putBoolean(KEY_SSL_BYPASS, value) }

	val proxyType: Proxy.Type
		get() {
			val raw = prefs.getString(KEY_PROXY_TYPE, null) ?: return Proxy.Type.DIRECT
			return enumValues<Proxy.Type>().find { it.name == raw } ?: Proxy.Type.DIRECT
		}

	val proxyAddress: String?
		get() = prefs.getString(KEY_PROXY_ADDRESS, null)

	val proxyPort: Int
		get() = prefs.getString(KEY_PROXY_PORT, null)?.toIntOrNull() ?: 0

	val proxyLogin: String?
		get() = prefs.getString(KEY_PROXY_LOGIN, null)?.nullIfEmpty()

	val proxyPassword: String?
		get() = prefs.getString(KEY_PROXY_PASSWORD, null)?.nullIfEmpty()

	var localListOrder: SortOrder
		get() = prefs.getEnumValue(KEY_LOCAL_LIST_ORDER, SortOrder.NEWEST)
		set(value) = prefs.edit { putEnumValue(KEY_LOCAL_LIST_ORDER, value) }

	var historySortOrder: ListSortOrder
		get() = prefs.getEnumValue(KEY_HISTORY_ORDER, ListSortOrder.LAST_READ)
		set(value) = prefs.edit { putEnumValue(KEY_HISTORY_ORDER, value) }

	var allFavoritesSortOrder: ListSortOrder
		get() = prefs.getEnumValue(KEY_FAVORITES_ORDER, ListSortOrder.NEWEST)
		set(value) = prefs.edit { putEnumValue(KEY_FAVORITES_ORDER, value) }

	val isRelatedMangaEnabled: Boolean
		get() = prefs.getBoolean(KEY_RELATED_MANGA, true)

	val isWebtoonZoomEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_ZOOM, true)

	var isWebtoonGapsEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_GAPS, false)
		set(value) = prefs.edit { putBoolean(KEY_WEBTOON_GAPS, value) }

	var isWebtoonPullGestureEnabled: Boolean
		get() = prefs.getBoolean(KEY_WEBTOON_PULL_GESTURE, false)
		set(value) = prefs.edit { putBoolean(KEY_WEBTOON_PULL_GESTURE, value) }

	val isReaderEraseGestureEnabled: Boolean
		get() = prefs.getBoolean(KEY_READER_ERASE_GESTURE, true)

	var lookupTargetLanguage: String
		get() = prefs.getString(KEY_LOOKUP_TARGET_LANG, "").orEmpty()
		set(value) = prefs.edit { putString(KEY_LOOKUP_TARGET_LANG, value) }

	var isOcrAiEnabled: Boolean
		get() = prefs.getBoolean(KEY_OCR_AI_ENABLED, false)
		set(value) = prefs.edit { putBoolean(KEY_OCR_AI_ENABLED, value) }

	var ocrAiBaseUrl: String
		get() = prefs.getString(KEY_OCR_AI_BASE_URL, "").orEmpty()
		set(value) = prefs.edit { putString(KEY_OCR_AI_BASE_URL, value) }

	var ocrAiApiKey: String
		get() = prefs.getString(KEY_OCR_AI_API_KEY, "").orEmpty()
		set(value) = prefs.edit { putString(KEY_OCR_AI_API_KEY, value) }

	var ocrAiModel: String
		get() = prefs.getString(KEY_OCR_AI_MODEL, "").orEmpty()
		set(value) = prefs.edit { putString(KEY_OCR_AI_MODEL, value) }

	/**
	 * Offers the Statistics tab once for existing layouts that still have room (up to 6 tabs).
	 * Removing it afterwards sticks because of [KEY_NAV_STATS_OFFERED].
	 */
	private fun withStatsTab(items: List<NavItem>): List<NavItem> {
		if (prefs.getBoolean(KEY_NAV_STATS_OFFERED, false)) {
			return items
		}
		prefs.edit { putBoolean(KEY_NAV_STATS_OFFERED, true) }
		if (NavItem.STATS in items || items.size >= NAV_ITEMS_MAX_WITH_STATS) {
			return items
		}
		val updated = items.toMutableList().apply {
			val feedIndex = indexOf(NavItem.FEED)
			if (feedIndex >= 0) add(feedIndex, NavItem.STATS) else add(NavItem.STATS)
		}
		mainNavItems = updated
		return updated
	}

	@get:FloatRange(from = 0.0, to = 0.5)
	val defaultWebtoonZoomOut: Float
		get() = prefs.getInt(KEY_WEBTOON_ZOOM_OUT, 0).coerceIn(0, 50) / 100f

	@get:FloatRange(from = 0.0, to = 1.0)
	var readerAutoscrollSpeed: Float
		get() = getFloatCompat(KEY_READER_AUTOSCROLL_SPEED, 0f)
		set(@FloatRange(from = 0.0, to = 1.0) value) = prefs.edit {
			putFloat(
				KEY_READER_AUTOSCROLL_SPEED,
				value,
			)
		}

	/** Autoscroll at the pace learned from how the reader reads by hand, once there is enough to go on. */
	var isReaderAutoscrollPaced: Boolean
		get() = prefs.getBoolean(KEY_READER_AUTOSCROLL_PACE, false)
		set(value) = prefs.edit { putBoolean(KEY_READER_AUTOSCROLL_PACE, value) }

	var isReaderAutoscrollFabVisible: Boolean
		get() = prefs.getBoolean(KEY_READER_AUTOSCROLL_FAB, true)
		set(value) = prefs.edit { putBoolean(KEY_READER_AUTOSCROLL_FAB, value) }

	/** Learned webtoon reading pace, as text (see PaceCodec): text survives the settings backup unchanged. */
	var paceWebtoon: String?
		get() = prefs.getString(KEY_PACE_WEBTOON, null)
		set(value) = prefs.edit { putString(KEY_PACE_WEBTOON, value) }

	/** Learned paged reading pace, as text (see PaceCodec). */
	var pacePaged: String?
		get() = prefs.getString(KEY_PACE_PAGED, null)
		set(value) = prefs.edit { putString(KEY_PACE_PAGED, value) }

	/** Whether book/novel autoscroll matches the reader's learned book pace (separate from webtoons). */
	var isTextAutoscrollPaced: Boolean
		get() = prefs.getBoolean(KEY_TEXT_READER_AUTOSCROLL_PACE, false)
		set(value) = prefs.edit { putBoolean(KEY_TEXT_READER_AUTOSCROLL_PACE, value) }

	/** Learned book/novel scrolling pace, separate from [paceWebtoon]. */
	var paceBook: String?
		get() = prefs.getString(KEY_PACE_BOOK, null)
		set(value) = prefs.edit { putString(KEY_PACE_BOOK, value) }

	val isPagesPreloadEnabled: Boolean
		get() {
			if (isBackgroundNetworkRestricted()) {
				return false
			}
			val policy = NetworkPolicy.from(
				prefs.getString(KEY_PAGES_PRELOAD, null),
				NetworkPolicy.NON_METERED,
			)
			return policy.isNetworkAllowed(connectivityManager)
		}

	val is32BitColorsEnabled: Boolean
		get() = prefs.getBoolean(KEY_32BIT_COLOR, false)

	val isDiscordRpcEnabled: Boolean
		get() = prefs.getBoolean(KEY_DISCORD_RPC, false)

	val isDiscordRpcSkipNsfw: Boolean
		get() = prefs.getBoolean(KEY_DISCORD_RPC_SKIP_NSFW, false)

	val isPeriodicalBackupEnabled: Boolean
		get() = prefs.getBoolean(KEY_BACKUP_PERIODICAL_ENABLED, false)

	val periodicalBackupFrequency: Float
		get() = prefs.getString(KEY_BACKUP_PERIODICAL_FREQUENCY, null)?.toFloatOrNull() ?: 7f

	val periodicalBackupFrequencyMillis: Long
		get() = (TimeUnit.DAYS.toMillis(1) * periodicalBackupFrequency).toLong()

	val periodicalBackupMaxCount: Int
		get() = if (prefs.getBoolean(KEY_BACKUP_PERIODICAL_TRIM, true)) {
			prefs.getInt(KEY_BACKUP_PERIODICAL_COUNT, 10)
		} else {
			Int.MAX_VALUE
		}

	var periodicalBackupDirectory: Uri?
		get() = prefs.getString(KEY_BACKUP_PERIODICAL_OUTPUT, null)?.toUriOrNull()
		set(value) = prefs.edit { putString(KEY_BACKUP_PERIODICAL_OUTPUT, value?.toString()) }

	val isBackupTelegramUploadEnabled: Boolean
		get() = prefs.getBoolean(KEY_BACKUP_TG_ENABLED, false)

	val backupTelegramChatId: String?
		get() = prefs.getString(KEY_BACKUP_TG_CHAT, null)?.nullIfEmpty()

	val isReadingTimeEstimationEnabled: Boolean
		get() = prefs.getBoolean(KEY_READING_TIME, true)

	val isPagesSavingAskEnabled: Boolean
		get() = prefs.getBoolean(KEY_PAGES_SAVE_ASK, true)

	val isStatsEnabled: Boolean
		get() = prefs.getBoolean(KEY_STATS_ENABLED, true)

	val isAutoLocalChaptersCleanupEnabled: Boolean
		get() = prefs.getBoolean(KEY_CHAPTERS_CLEAR_AUTO, false)

	val textCachePercent: Int
		get() = (prefs.getString(KEY_TEXT_CACHE_PERCENT, null)?.toIntOrNull()
			?: org.koitharu.kotatsu.reader.text.RemoteText.DEFAULT_CACHE_PERCENT)
			.coerceIn(
				org.koitharu.kotatsu.reader.text.RemoteText.MIN_CACHE_PERCENT,
				org.koitharu.kotatsu.reader.text.RemoteText.MAX_CACHE_PERCENT,
			)

	fun isPagesCropEnabled(mode: ReaderMode): Boolean {
		val rawValue = prefs.getStringSet(KEY_READER_CROP, emptySet())
		if (rawValue.isNullOrEmpty()) {
			return false
		}
		val needle = if (mode == ReaderMode.WEBTOON) READER_CROP_WEBTOON else READER_CROP_PAGED
		return needle.toString() in rawValue
	}

	var wrapPopupSeenYear: Int
		get() = prefs.getInt(KEY_WRAP_POPUP_SEEN_YEAR, 0)
		set(value) = prefs.edit { putInt(KEY_WRAP_POPUP_SEEN_YEAR, value) }

	var isAutoTrackEnabled: Boolean
		get() = prefs.getBoolean(KEY_SCROBBLER_AUTO_TRACK, true)
		set(value) = prefs.edit { putBoolean(KEY_SCROBBLER_AUTO_TRACK, value) }

	var isUnifiedScrobblerSortAscending: Boolean
		get() = prefs.getBoolean(KEY_SCROBBLER_UNIFIED_SORT_ASC, true)
		set(value) = prefs.edit { putBoolean(KEY_SCROBBLER_UNIFIED_SORT_ASC, value) }

	var isBackfillPrompted: Boolean
		get() = prefs.getBoolean(KEY_SCROBBLER_BACKFILL_PROMPTED, false)
		set(value) = prefs.edit { putBoolean(KEY_SCROBBLER_BACKFILL_PROMPTED, value) }

	var isTrackerTestMode: Boolean
		get() = org.koitharu.kotatsu.BuildConfig.DEBUG && prefs.getBoolean(KEY_SCROBBLER_TEST_MODE, false)
		set(value) = prefs.edit { putBoolean(KEY_SCROBBLER_TEST_MODE, value) }

	var trackerTestScenario: String
		get() = prefs.getString(KEY_SCROBBLER_TEST_SCENARIO, TRACKER_TEST_SCENARIO_MIXED) ?: TRACKER_TEST_SCENARIO_MIXED
		set(value) = prefs.edit { putString(KEY_SCROBBLER_TEST_SCENARIO, value) }

	fun isTipEnabled(tip: String): Boolean {
		return prefs.getStringSet(KEY_TIPS_CLOSED, emptySet())?.contains(tip) != true
	}

	fun reopenTip(tip: String) {
		val closedTips = prefs.getStringSet(KEY_TIPS_CLOSED, emptySet()).orEmpty()
		prefs.edit { putStringSet(KEY_TIPS_CLOSED, closedTips - tip) }
	}

	fun closeTip(tip: String) {
		val closedTips = prefs.getStringSet(KEY_TIPS_CLOSED, emptySet()).orEmpty()
		if (tip in closedTips) {
			return
		}
		prefs.edit { putStringSet(KEY_TIPS_CLOSED, closedTips + tip) }
	}

	fun isIncognitoModeEnabled(isNsfw: Boolean): Boolean {
		return isIncognitoModeEnabled || (isNsfw && incognitoModeForNsfw == TriStateOption.ENABLED)
	}

	fun getPagesSaveDir(context: Context): DocumentFile? =
		prefs.getString(KEY_PAGES_SAVE_DIR, null)?.toUriOrNull()?.let {
			DocumentFile.fromTreeUri(context, it)?.takeIf { it.canWrite() }
		}

	fun setPagesSaveDir(uri: Uri?) {
		prefs.edit { putString(KEY_PAGES_SAVE_DIR, uri?.toString()) }
	}

	fun getMangaListBadges(): Int {
		val raw = prefs.getStringSet(KEY_MANGA_LIST_BADGES, mangaListBadgesDefault).orEmpty()
		var result = 0
		for (item in raw) {
			result = result or item.toInt()
		}
		return result
	}

	fun subscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
		prefs.registerOnSharedPreferenceChangeListener(listener)
	}

	fun unsubscribe(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
		prefs.unregisterOnSharedPreferenceChangeListener(listener)
	}

	fun observeChanges() = prefs.observeChanges()

	fun observe(vararg keys: String): Flow<String?> = prefs.observeChanges()
		.filter { key -> key == null || key in keys }
		.onStart { emit(null) }
		.flowOn(Dispatchers.IO)

	fun getAllValues(): Map<String, *> = prefs.all

	fun upsertAll(m: Map<String, *>) = prefs.edit {
		clear()
		putAll(normalizeImportedPreferences(m))
	}

	private fun getLongCompat(key: String, defaultValue: Long): Long = try {
		prefs.getLong(key, defaultValue)
	} catch (_: ClassCastException) {
		val fixedValue = when (val rawValue = prefs.all[key]) {
			is Number -> rawValue.toLong()
			is String -> rawValue.toLongOrNull()
			else -> null
		}
		if (fixedValue == null) {
			prefs.edit { remove(key) }
			defaultValue
		} else {
			prefs.edit { putLong(key, fixedValue) }
			fixedValue
		}
	}

	private fun getFloatCompat(key: String, defaultValue: Float): Float = try {
		prefs.getFloat(key, defaultValue)
	} catch (_: ClassCastException) {
		val fixedValue = when (val rawValue = prefs.all[key]) {
			is Number -> rawValue.toFloat()
			is String -> rawValue.toFloatOrNull()
			else -> null
		}
		if (fixedValue == null || !fixedValue.isFinite()) {
			prefs.edit { remove(key) }
			defaultValue
		} else {
			prefs.edit { putFloat(key, fixedValue) }
			fixedValue
		}
	}

	private fun normalizeImportedPreferences(values: Map<String, *>): Map<String, *> {
		val result = HashMap(values)
		result[KEY_ACTIVE_SOURCE_PRESET]?.let { rawValue ->
			val fixedValue = when (rawValue) {
				is Long -> rawValue
				is Number -> rawValue.toLong()
				is String -> rawValue.toLongOrNull()
				else -> null
			}
			if (fixedValue != null) {
				result[KEY_ACTIVE_SOURCE_PRESET] = fixedValue
			}
		}
		for (key in FLOAT_PREFERENCE_KEYS) {
			result[key]?.let { rawValue ->
				val fixedValue = when (rawValue) {
					is Number -> rawValue.toFloat()
					is String -> rawValue.toFloatOrNull()
					else -> null
				}
				if (fixedValue != null && fixedValue.isFinite()) {
					result[key] = fixedValue
				}
			}
		}
		return result
	}

	private fun isBackgroundNetworkRestricted(): Boolean {
		return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			connectivityManager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
		} else {
			false
		}
	}

	companion object {

		private val FLOAT_PREFERENCE_KEYS = setOf(
			KEY_READER_DOUBLE_PAGES_SENSITIVITY,
			KEY_CF_BRIGHTNESS,
			KEY_CF_CONTRAST,
			KEY_READER_AUTOSCROLL_SPEED,
		)

		const val TRACK_HISTORY = "history"
		const val TRACK_FAVOURITES = "favourites"

		const val KEY_LIST_MODE = "list_mode_2"
		const val KEY_LIST_MODE_HISTORY = "list_mode_history"
		const val KEY_LIST_MODE_FAVORITES = "list_mode_favorites"
		const val KEY_LIST_MODE_SUGGESTIONS = "list_mode_suggestions"
		const val KEY_THEME = "theme"
		const val KEY_COLOR_THEME = "color_theme"
		const val KEY_THEME_AMOLED = "amoled_theme"
		const val KEY_OFFLINE_DISABLED = "no_offline"
		const val KEY_PAGES_CACHE_CLEAR = "pages_cache_clear"
		const val KEY_HTTP_CACHE_CLEAR = "http_cache_clear"
		const val KEY_COOKIES_CLEAR = "cookies_clear"
		const val KEY_CHAPTERS_CLEAR = "chapters_clear"
		const val KEY_CHAPTERS_CLEAR_AUTO = "chapters_clear_auto"
		const val KEY_TEXT_CACHE_PERCENT = "text_cache_percent"
		const val KEY_THUMBS_CACHE_CLEAR = "thumbs_cache_clear"
		const val KEY_SEARCH_HISTORY_CLEAR = "search_history_clear"
		const val KEY_UPDATES_FEED_CLEAR = "updates_feed_clear"
		const val KEY_GRID_SIZE = "grid_size"
		const val KEY_GRID_SIZE_PAGES = "grid_size_pages"
		const val KEY_GRID_SIZE_DISCOVER = "grid_size_discover"
		const val KEY_REMOTE_SOURCES = "remote_sources"
		const val KEY_LOCAL_STORAGE = "local_storage"
		const val KEY_READER_DOUBLE_PAGES = "reader_double_pages"
		const val KEY_READER_DOUBLE_PAGES_SENSITIVITY = "reader_double_pages_sensitivity_2"
		const val KEY_READER_DOUBLE_FOLDABLE = "reader_double_foldable"
		const val KEY_READER_DOUBLE_COVER_PAGE = "reader_double_cover_page"
		const val KEY_READER_ZOOM_BUTTONS = "reader_zoom_buttons"
		const val KEY_READER_CONTROL_LTR = "reader_taps_ltr"
		const val KEY_READER_NAVIGATION_INVERTED = "reader_navigation_inverted"
		const val KEY_READER_FULLSCREEN = "reader_fullscreen"
		const val KEY_READER_VOLUME_BUTTONS = "reader_volume_buttons"
		const val KEY_READER_ORIENTATION = "reader_orientation"
		const val KEY_TRACKER_ENABLED = "tracker_enabled"
		const val KEY_TRACKER_WIFI_ONLY = "tracker_wifi"
		const val KEY_TRACKER_FREQUENCY = "tracker_freq"
		const val KEY_SYNC_PERIOD = "sync_period"
		const val KEY_TRACK_SOURCES = "track_sources"
		const val KEY_TRACK_CATEGORIES = "track_categories"
		const val KEY_TRACK_WARNING = "track_warning"
		const val KEY_TRACKER_NOTIFICATIONS = "tracker_notifications"
		const val KEY_TRACKER_NO_NSFW = "tracker_no_nsfw"
		const val KEY_TRACKER_DOWNLOAD = "tracker_download"
		const val KEY_TRACKER_UNSTUCK_MIGRATION_V4 = "tracker_unstuck_migration_v4"
		const val KEY_TRACKER_PROGRESS_REFRESH_V1 = "tracker_progress_refresh_v1"
		const val KEY_NOTIFICATIONS_SETTINGS = "notifications_settings"
		const val KEY_NOTIFICATIONS_SOUND = "notifications_sound"
		const val KEY_NOTIFICATIONS_VIBRATE = "notifications_vibrate"
		const val KEY_NOTIFICATIONS_LIGHT = "notifications_light"
		const val KEY_NOTIFICATIONS_INFO = "tracker_notifications_info"
		const val KEY_READER_ANIMATION = "reader_animation2"
		const val KEY_READER_CONTROLS = "reader_controls"
		const val KEY_READER_MODE = "reader_mode"
		const val KEY_READER_MODE_DETECT = "reader_mode_detect"
		const val KEY_READER_CROP = "reader_crop"
		const val KEY_APP_PASSWORD = "app_password"
		const val KEY_APP_PASSWORD_NUMERIC = "app_password_num"
		const val KEY_PROTECT_APP = "protect_app"
		const val KEY_PROTECT_APP_BIOMETRIC = "protect_app_bio"
		const val KEY_ZOOM_MODE = "zoom_mode"
		const val KEY_BACKUP = "backup"
		const val KEY_RESTORE = "restore"
		const val KEY_BACKUP_PERIODICAL_ENABLED = "backup_periodic"
		const val KEY_BACKUP_PERIODICAL_FREQUENCY = "backup_periodic_freq"
		const val KEY_BACKUP_PERIODICAL_TRIM = "backup_periodic_trim"
		const val KEY_BACKUP_PERIODICAL_COUNT = "backup_periodic_count"
		const val KEY_BACKUP_PERIODICAL_OUTPUT = "backup_periodic_output"
		const val KEY_BACKUP_PERIODICAL_LAST = "backup_periodic_last"
		const val KEY_HISTORY_GROUPING = "history_grouping"
		const val KEY_UPDATED_GROUPING = "updated_grouping"
		const val KEY_PROGRESS_INDICATORS = "progress_indicators"
		const val KEY_REVERSE_CHAPTERS = "reverse_chapters"
		const val KEY_GRID_VIEW_CHAPTERS = "grid_view_chapters"
		const val KEY_INCOGNITO_NSFW = "incognito_nsfw"
		const val KEY_INCOGNITO_NSFW_DISABLED_MANGA = "incognito_nsfw_disabled_manga"
		const val KEY_PAGES_NUMBERS = "pages_numbers"
		const val KEY_SCREENSHOTS_POLICY = "screenshots_policy"
		const val KEY_PAGES_PRELOAD = "pages_preload"
		const val KEY_SUGGESTIONS = "suggestions"
		const val KEY_SUGGESTIONS_WIFI_ONLY = "suggestions_wifi"
		const val KEY_SUGGESTIONS_EXCLUDE_NSFW = "suggestions_exclude_nsfw"
		const val KEY_SUGGESTIONS_EXCLUDE_TAGS = "suggestions_exclude_tags"
		const val KEY_SUGGESTIONS_DISABLED_SOURCES = "suggestions_disabled_sources"
		const val KEY_SUGGESTIONS_NOTIFICATIONS = "suggestions_notifications"
		const val KEY_SHIKIMORI = "shikimori"
		const val KEY_ANILIST = "anilist"
		const val KEY_MAL = "mal"
		const val KEY_KITSU = "kitsu"
		const val KEY_COMICK = "comick"
		const val KEY_MANGABAKA = "mangabaka"
		const val KEY_HARDCOVER = "hardcover"
		const val KEY_DOWNLOADS_METERED_NETWORK = "downloads_metered_network"
		const val KEY_DOWNLOADS_FORMAT = "downloads_format"
		const val KEY_ALL_FAVOURITES_VISIBLE = "all_favourites_visible"
		const val KEY_DOH = "doh"
		const val KEY_EXIT_CONFIRM = "exit_confirm"
		const val KEY_INCOGNITO_MODE = "incognito"
		const val KEY_READER_MULTITASK = "reader_multitask"
		const val KEY_READER_BAR = "reader_bar"
		const val KEY_READER_BAR_TRANSPARENT = "reader_bar_transparent"
		const val KEY_READER_CHAPTER_TOAST = "reader_chapter_toast"
		const val KEY_READER_BACKGROUND = "reader_background"
		const val KEY_READER_SCREEN_ON = "reader_screen_on"
		const val KEY_TEXT_READER_FONT_SIZE = "text_reader_font_size"
		const val KEY_TEXT_READER_LINE_HEIGHT = "text_reader_line_height"
		const val KEY_TEXT_READER_MARGIN = "text_reader_margin"
		const val KEY_TEXT_READER_PARAGRAPH_SPACING = "text_reader_paragraph_spacing"
		const val KEY_TEXT_READER_FIRST_LINE_INDENT = "text_reader_first_line_indent"
		const val KEY_TEXT_READER_JUSTIFY = "text_reader_justify"
		const val KEY_TEXT_READER_FOOTER = "text_reader_footer"
		const val KEY_TEXT_READER_TTS_BUTTON = "text_reader_tts_button"
		const val KEY_TEXT_READER_SEAMLESS = "text_reader_seamless"
		const val KEY_TEXT_READER_PAGE_ANIM = "text_reader_page_anim"
		const val KEY_TEXT_READER_FONT = "text_reader_font"
		const val KEY_TEXT_READER_THEME = "text_reader_theme"
		const val KEY_TEXT_READER_FLOW = "text_reader_flow"
		const val KEY_TEXT_READER_DIRECTION = "text_reader_direction"
		const val KEY_TEXT_READER_CPM = "text_reader_cpm"
		const val KEY_TEXT_READER_CPM_CJK = "text_reader_cpm_cjk"
		const val KEY_TEXT_READER_VOICE_PREFIX = "text_reader_voice_"
		const val KEY_TEXT_READER_AUTOSCROLL = "text_reader_autoscroll"
		const val KEY_TEXT_READER_SPEECH_RATE = "text_reader_speech_rate"
		const val KEY_TEXT_READER_CUSTOM_FONT_NAME = "text_reader_custom_font_name"
		const val KEY_SHORTCUTS = "dynamic_shortcuts"
		const val KEY_SHORTCUTS_NO_NSFW = "shortcuts_no_nsfw"
		const val KEY_READER_TAP_ACTIONS = "reader_tap_actions"
		const val KEY_READER_OPTIMIZE = "reader_optimize"
		const val KEY_EINK_FLASH = "eink_flash"
		const val KEY_EINK_FLASH_DURATION = "eink_flash_duration"
		const val KEY_EINK_FLASH_EVERY = "eink_flash_every"
		const val KEY_EINK_FLASH_COLOR = "eink_flash_color"
		const val KEY_LOCAL_LIST_ORDER = "local_order"
		const val KEY_HISTORY_ORDER = "history_order"
		const val KEY_FAVORITES_ORDER = "fav_order"
		const val KEY_WEBTOON_GAPS = "webtoon_gaps"
		const val KEY_WEBTOON_ZOOM = "webtoon_zoom"
		const val KEY_WEBTOON_ZOOM_OUT = "webtoon_zoom_out"
		const val KEY_WEBTOON_PULL_GESTURE = "webtoon_pull_gesture"
		const val KEY_READER_ERASE_GESTURE = "reader_erase_gesture"
		const val KEY_ERASE_TUTORIAL = "erase_tutorial"
		const val KEY_LOOKUP_TARGET_LANG = "lookup_target_lang"
		const val KEY_OCR_MODEL_PACK = "ocr_model_pack"
		const val KEY_OCR_AI_ENABLED = "ocr_ai_enabled"
		const val KEY_OCR_AI_CONFIG = "ocr_ai_config"
		const val KEY_OCR_AI_BASE_URL = "ocr_ai_base_url"
		const val KEY_OCR_AI_API_KEY = "ocr_ai_api_key"
		const val KEY_OCR_AI_MODEL = "ocr_ai_model"
		const val TIP_ERASE_TUTORIAL = "erase_tutorial"
		const val TIP_DISCOVER_DISMISS = "discover_dismiss"
		private const val KEY_NAV_SOURCES_OFFERED = "nav_sources_offered"
		private const val KEY_NAV_STATS_OFFERED = "nav_stats_offered"
		private const val NAV_ITEMS_ALWAYS_FIT = 5
		private const val NAV_ITEMS_MAX_WITH_STATS = 6
		const val KEY_PREFETCH_CONTENT = "prefetch_content"
		const val KEY_APP_LOCALE = "app_locale"
		const val KEY_SOURCES_GRID = "sources_grid"
		const val KEY_UPDATES_UNSTABLE = "updates_unstable"
		const val KEY_TIPS_CLOSED = "tips_closed"
		const val KEY_SSL_BYPASS = "ssl_bypass"
		const val KEY_READER_AUTOSCROLL_SPEED = "as_speed"
		const val KEY_READER_AUTOSCROLL_PACE = "as_pace"
		const val KEY_READER_AUTOSCROLL_FAB = "as_fab"
		const val KEY_PACE_WEBTOON = "pace_webtoon"
		const val KEY_PACE_PAGED = "pace_paged"
		const val KEY_PACE_BOOK = "pace_book"
		const val KEY_TEXT_READER_AUTOSCROLL_PACE = "text_as_pace"
		const val KEY_MIRROR_SWITCHING = "mirror_switching"
		const val KEY_PROXY = "proxy"
		const val KEY_PROXY_TYPE = "proxy_type_2"
		const val KEY_PROXY_ADDRESS = "proxy_address"
		const val KEY_PROXY_PORT = "proxy_port"
		const val KEY_PROXY_AUTH = "proxy_auth"
		const val KEY_PROXY_LOGIN = "proxy_login"
		const val KEY_PROXY_PASSWORD = "proxy_password"
		const val KEY_IMAGES_PROXY = "images_proxy_2"
		const val KEY_LOCAL_MANGA_DIRS = "local_manga_dirs"
		const val KEY_DISABLE_NSFW = "no_nsfw"
		const val KEY_RELATED_MANGA = "related_manga"
		const val KEY_NAV_MAIN = "nav_main"
		const val KEY_NAV_LABELS = "nav_labels"
		const val KEY_NAV_PINNED = "nav_pinned"
		const val KEY_FLOATING_NAV = "floating_nav"
		const val KEY_MAIN_FAB = "main_fab"
		const val KEY_32BIT_COLOR = "enhanced_colors"
		const val KEY_SOURCES_ORDER = "sources_sort_order"
		const val KEY_SOURCES_CATALOG = "sources_catalog"
		const val KEY_CF_BRIGHTNESS = "cf_brightness"
		const val KEY_CF_CONTRAST = "cf_contrast"
		const val KEY_CF_INVERTED = "cf_inverted"
		const val KEY_CF_GRAYSCALE = "cf_grayscale"
		const val KEY_CF_BOOK = "cf_book"
		const val KEY_PAGES_TAB = "pages_tab"
		const val KEY_DETAILS_TAB = "details_tab"
		const val KEY_DETAILS_LAST_TAB = "details_last_tab"
		const val KEY_READING_TIME = "reading_time"
		const val KEY_PAGES_SAVE_DIR = "pages_dir"
		const val KEY_PAGES_SAVE_ASK = "pages_dir_ask"
		const val KEY_STATS_ENABLED = "stats_on"
		const val KEY_WRAP_POPUP_SEEN_YEAR = "wrap_popup_seen_year"
		const val KEY_SCROBBLER_AUTO_TRACK = "scrobbler_auto_track"
		const val KEY_SCROBBLER_ALL = "scrobbler_all"
		const val KEY_SCROBBLER_UNIFIED_SORT_ASC = "scrobbler_unified_sort_asc"
		const val KEY_SCROBBLER_BACKFILL_PROMPTED = "scrobbler_backfill_prompted"
		const val KEY_SCROBBLER_TEST_MODE = "scrobbler_test_mode"
		const val KEY_SCROBBLER_TEST_SCENARIO = "scrobbler_test_scenario"
		const val KEY_SCROBBLER_BACKFILL = "scrobbler_backfill"
		const val KEY_SCROBBLER_IMPORT = "scrobbler_import"
		const val KEY_SCROBBLER_TEST_RESET = "scrobbler_test_reset"
		const val TRACKER_TEST_SCENARIO_MIXED = "mixed"
		const val TRACKER_TEST_SCENARIO_AUTO = "auto"
		const val TRACKER_TEST_SCENARIO_AMBIGUOUS = "ambiguous"
		const val TRACKER_TEST_SCENARIO_NO_MATCH = "no_match"
		const val KEY_FEED_HEADER = "feed_header"
		const val KEY_SEARCH_SUGGESTION_TYPES = "search_suggest_types"
		const val KEY_SOURCES_VERSION = "sources_version"
		const val KEY_SOURCES_ENABLED_ALL = "sources_enabled_all"
		const val KEY_SOURCES_NEW_DOWNLOADED = "sources_new_downloaded"
		const val KEY_PARSERS_AUTO_UPDATE = "parsers_auto_update"
		const val KEY_QUICK_FILTER = "quick_filter"
		const val KEY_COLLAPSE_DESCRIPTION = "description_collapse"
		const val KEY_COVER_BG_STYLE = "cover_bg_style"
		const val KEY_COVER_BG_BLUR = "cover_bg_blur"
		const val KEY_COVER_BG_BRIGHTNESS = "cover_bg_brightness"
		const val KEY_COVER_BG_BOTTOM_BLEED = "cover_bg_bottom_bleed"
		const val DEFAULT_COVER_BG_BLUR = 35
		const val DEFAULT_COVER_BG_BRIGHTNESS = 38
		const val KEY_BACKUP_TG_ENABLED = "backup_periodic_tg_enabled"
		const val KEY_BACKUP_TG_CHAT = "backup_periodic_tg_chat_id"
		const val KEY_MANGA_LIST_BADGES = "manga_list_badges"
		const val KEY_DISCORD_RPC = "discord_rpc"
		const val KEY_DISCORD_RPC_SKIP_NSFW = "discord_rpc_skip_nsfw"

		// Held a Discord account token in earlier versions; removed so it does not stay on the phone
		private const val KEY_DISCORD_TOKEN_LEGACY = "discord_token"

		const val KEY_ACTIVE_SOURCE_PRESET = "active_source_preset"

		// keys for non-persistent preferences
		const val KEY_APP_VERSION = "app_version"
		const val KEY_IGNORE_DOZE = "ignore_dose"
		const val KEY_TRACKER_DEBUG = "tracker_debug"
		const val KEY_LINK_WEBLATE = "about_app_translation"
		const val KEY_LINK_DISCORD = "about_discord"
		const val KEY_LINK_GITHUB = "about_github"
		const val KEY_LINK_MANUAL = "about_help"
		const val KEY_PROXY_TEST = "proxy_test"
		const val KEY_OPEN_BROWSER = "open_browser"
		const val KEY_HANDLE_LINKS = "handle_links"
		const val KEY_BACKUP_TG = "backup_periodic_tg"
		const val KEY_BACKUP_TG_OPEN = "backup_periodic_tg_open"
		const val KEY_BACKUP_TG_TEST = "backup_periodic_tg_test"
		const val KEY_CLEAR_MANGA_DATA = "manga_data_clear"
		const val KEY_STORAGE_USAGE = "storage_usage"
		const val KEY_WEBVIEW_CLEAR = "webview_clear"

		/** Sync period options offered in settings, in hours. `0` means "only when local data changes". */
		@JvmField
		val SYNC_PERIODS = intArrayOf(0, 1, 6, 12, 24)
		const val SYNC_PERIOD_DEFAULT = 6

		// old keys are for migration only
		private const val KEY_IMAGES_PROXY_OLD = "images_proxy"

		// values
		private const val READER_CROP_PAGED = 1
		private const val READER_CROP_WEBTOON = 2
	}
}
