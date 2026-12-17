package org.koitharu.kotatsu.main.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.appcompat.view.menu.MenuItemImpl
import androidx.core.view.MenuItemCompat
import androidx.core.view.MenuProvider
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter

class MainMenuProvider(
	private val context: Context,
	private val router: AppRouter,
	private val viewModel: MainViewModel,
	private val isCommunityEnabled: () -> Boolean,
	private val unreadRepliesCount: () -> Int,
	private val canShowMyCommentsInBar: (competingActionCount: Int) -> Boolean,
	private val onMyCommentsMenuPrepared: (visible: Boolean, shownInBar: Boolean, unreadCount: Int) -> Unit,
) : MenuProvider {

	override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
		menuInflater.inflate(R.menu.opt_main, menu)
	}

	override fun onPrepareMenu(menu: Menu) {
		menu.findItem(R.id.action_incognito)?.isChecked =
			viewModel.isIncognitoModeEnabled.value
		val hasAppUpdate = viewModel.appUpdate.value != null
		menu.findItem(R.id.action_app_update)?.isVisible = hasAppUpdate

		val myCommentsItem = menu.findItem(R.id.action_my_comments)
		val enabled = isCommunityEnabled()
		val unread = if (enabled) unreadRepliesCount().coerceAtLeast(0) else 0
		if (myCommentsItem != null) {
			myCommentsItem.isVisible = enabled
			if (enabled) {
				val competingActions = countCompetingBarActions(menu, hasAppUpdate)
				val showInBar = canShowMyCommentsInBar(competingActions)
				myCommentsItem.setShowAsAction(
					if (showInBar) MenuItem.SHOW_AS_ACTION_IF_ROOM else MenuItem.SHOW_AS_ACTION_NEVER,
				)
				myCommentsItem.title = if (!showInBar && unread > 0) {
					context.getString(R.string.community_my_comments_overflow_unread, unread)
				} else {
					context.getString(R.string.community_my_comments)
				}
				val accessibleLabel = if (unread > 0) {
					context.resources.getQuantityString(
						R.plurals.community_my_comments_unread_desc,
						unread,
						unread,
					)
				} else {
					context.getString(R.string.community_my_comments)
				}
				MenuItemCompat.setContentDescription(myCommentsItem, accessibleLabel)
				MenuItemCompat.setTooltipText(myCommentsItem, accessibleLabel)
				onMyCommentsMenuPrepared(true, showInBar, unread)
			} else {
				onMyCommentsMenuPrepared(false, false, 0)
			}
		} else {
			onMyCommentsMenuPrepared(false, false, 0)
		}
	}

	override fun onMenuItemSelected(menuItem: MenuItem): Boolean = when (menuItem.itemId) {
		R.id.action_settings -> {
			router.openSettings()
			true
		}

		R.id.action_incognito -> {
			viewModel.setIncognitoMode(!menuItem.isChecked)
			true
		}

		R.id.action_app_update -> {
			router.openAppUpdate()
			true
		}

		R.id.action_my_comments -> {
			if (isCommunityEnabled()) {
				router.openMyComments()
			}
			true
		}

		else -> false
	}

	@SuppressLint("RestrictedApi")
	private fun countCompetingBarActions(menu: Menu, hasAppUpdate: Boolean): Int {
		var count = 0
		for (i in 0 until menu.size()) {
			val item = menu.getItem(i)
			if (!item.isVisible) continue
			when (item.itemId) {
				R.id.action_my_comments,
				R.id.action_incognito,
				R.id.action_settings -> continue
				R.id.action_app_update -> if (hasAppUpdate) count++
				else -> {
					val shownInBar = (item as? MenuItemImpl)?.let {
						it.requiresActionButton() || it.requestsActionButton()
					} ?: false
					if (shownInBar && item.order < MY_COMMENTS_ORDER) {
						count++
					}
				}
			}
		}
		return count
	}

	private companion object {
		const val MY_COMMENTS_ORDER = 80
	}
}
