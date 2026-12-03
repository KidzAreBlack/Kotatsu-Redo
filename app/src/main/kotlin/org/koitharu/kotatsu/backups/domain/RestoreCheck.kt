package org.koitharu.kotatsu.backups.domain

/**
 * How much of one [section] of a backup is in the app after restoring it: [total] items were in the backup, and
 * those named in [missing] (a manga or category title) are not here.
 */
data class RestoreCheck(
	val section: BackupSection,
	val total: Int,
	val missing: List<String>,
) {

	val restored: Int
		get() = total - missing.size
}
