package org.koitharu.kotatsu.backups.domain

data class RestoreProgress(
	val completedSections: Int,
	val totalSections: Int,
	val currentSection: BackupSection? = null,
	val sectionItemsProcessed: Int = 0,
) {

	val isIndeterminate: Boolean
		get() = totalSections < 0

	companion object {

		val INDETERMINATE = RestoreProgress(completedSections = 0, totalSections = -1)
	}
}
