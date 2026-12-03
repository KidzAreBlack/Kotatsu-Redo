package org.koitharu.kotatsu.backups.ui

import android.content.Context
import android.net.Uri
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.app.ShareCompat
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestoreCheck
import org.koitharu.kotatsu.core.ErrorReporterReceiver
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.core.ui.CoroutineIntentService
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.ext.checkNotificationPermission
import org.koitharu.kotatsu.core.util.ext.getDisplayMessage
import org.koitharu.kotatsu.core.util.ext.getFileDisplayName
import androidx.appcompat.R as appcompatR

abstract class BaseBackupRestoreService : CoroutineIntentService() {

	protected abstract val notificationTag: String
	protected abstract val isRestoreService: Boolean

	protected lateinit var notificationManager: NotificationManagerCompat
		private set

	override fun onCreate() {
		super.onCreate()
		notificationManager = NotificationManagerCompat.from(applicationContext)
		createNotificationChannel(this)
	}

	override fun IntentJobContext.onError(error: Throwable) {
		showResultNotification(null, CompositeResult.failure(error))
	}

	/**
	 * @param checks after a restore, what of the backup is now in the app: shown expanded, with the titles of
	 * anything missing, so the user can see whether everything came back
	 */
	protected fun IntentJobContext.showResultNotification(
		fileUri: Uri?,
		result: CompositeResult,
		checks: List<RestoreCheck>? = null,
	) {
		if (!applicationContext.checkNotificationPermission(CHANNEL_ID)) {
			return
		}
		val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
			.setPriority(NotificationCompat.PRIORITY_HIGH)
			.setDefaults(0)
			.setSilent(true)
			.setAutoCancel(true)
			.setSubText(fileUri?.let { contentResolver.getFileDisplayName(it) })
		when {
			result.isAllSuccess -> {
				if (isRestoreService) {
					notification
						.setContentTitle(getString(R.string.restoring_backup))
						.setContentText(getString(R.string.data_restored_success))
				} else {
					notification
						.setContentTitle(getString(R.string.backup_saved))
						.setContentText(fileUri?.let { contentResolver.getFileDisplayName(it) })
						.setSubText(null)

				}
				notification.setSmallIcon(R.drawable.ic_stat_done)
			}

			result.isAllFailed || !isRestoreService -> {
				val title = getString(if (isRestoreService) R.string.data_not_restored else R.string.error_occurred)
				val message = result.failures.joinToString("\n") {
					it.getDisplayMessage(applicationContext.resources)
				}
				notification
					.setContentText(if (isRestoreService) getString(R.string.data_not_restored_text) else message)
					.setBigText(title, message)
					.setSmallIcon(android.R.drawable.stat_notify_error)
				result.failures.firstNotNullOfOrNull { error ->
					ErrorReporterReceiver.getNotificationAction(applicationContext, error, startId, notificationTag)
				}?.let { action ->
					notification.addAction(action)
				}
			}

			else -> {
				notification
					.setContentTitle(getString(R.string.restoring_backup))
					.setContentText(getString(R.string.data_restored_with_errors))
					.setSmallIcon(R.drawable.ic_stat_done)
			}
		}
		if (isRestoreService && !checks.isNullOrEmpty() && !result.isAllFailed) {
			if (checks.any { it.missing.isNotEmpty() }) {
				notification.setContentText(getString(R.string.restore_check_some_missing))
			}
			// Not setBigText: that repeats the text as the summary, and this one is many lines
			notification.setStyle(
				NotificationCompat.BigTextStyle()
					.bigText(formatChecks(checks))
					.setBigContentTitle(getString(R.string.restoring_backup)),
			)
		}
		notification.setContentIntent(
			PendingIntentCompat.getActivity(
				applicationContext,
				0,
				AppRouter.homeIntent(this@BaseBackupRestoreService),
				0,
				false,
			),
		)
		if (!isRestoreService && fileUri != null) {
			val shareIntent = ShareCompat.IntentBuilder(this@BaseBackupRestoreService)
				.setStream(fileUri)
				.setType("application/zip")
				.setChooserTitle(R.string.share_backup)
				.createChooserIntent()
			notification.addAction(
				appcompatR.drawable.abc_ic_menu_share_mtrl_alpha,
				getString(R.string.share),
				PendingIntentCompat.getActivity(this@BaseBackupRestoreService, 0, shareIntent, 0, false),
			)
		}
		notificationManager.notify(notificationTag, startId, notification.build())
	}

	/** A line per section: all of it restored, or how much and the titles of what is missing. */
	private fun formatChecks(checks: List<RestoreCheck>): String = checks.joinToString(separator = "\n") { check ->
		val name = getString(check.section.checkTitleResId())
		if (check.missing.isEmpty()) {
			getString(R.string.restore_check_ok, name, check.total)
		} else {
			val titles = check.missing.take(MAX_MISSING_TITLES).joinToString(", ") +
				if (check.missing.size > MAX_MISSING_TITLES) "…" else ""
			getString(R.string.restore_check_missing, name, check.restored, check.total, titles)
		}
	}

	private fun BackupSection.checkTitleResId(): Int = when (this) {
		BackupSection.HISTORY -> R.string.history
		BackupSection.CATEGORIES -> R.string.favourites_categories
		BackupSection.FAVOURITES -> R.string.favourites
		BackupSection.BOOKMARKS -> R.string.bookmarks
		BackupSection.SOURCES -> R.string.remote_sources
		else -> R.string.backup_restore
	}

	protected fun NotificationCompat.Builder.setBigText(title: String, text: CharSequence) = setStyle(
		NotificationCompat.BigTextStyle()
			.bigText(text)
			.setSummaryText(text)
			.setBigContentTitle(title),
	)

	companion object {

		const val CHANNEL_ID = "backup_restore"

		/** Titles of missing items named per section; the rest are counted. */
		private const val MAX_MISSING_TITLES = 10

		fun createNotificationChannel(context: Context) {
			val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
				.setName(context.getString(R.string.backup_restore))
				.setShowBadge(true)
				.setVibrationEnabled(false)
				.setSound(null, null)
				.setLightsEnabled(false)
				.build()
			NotificationManagerCompat.from(context).createNotificationChannel(channel)
		}
	}
}
