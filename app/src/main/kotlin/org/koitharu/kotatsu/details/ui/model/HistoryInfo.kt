package org.koitharu.kotatsu.details.ui.model

import org.koitharu.kotatsu.core.model.MangaHistory
import org.koitharu.kotatsu.details.data.MangaDetails
import org.koitharu.kotatsu.details.data.ReadingTime
import org.koitharu.kotatsu.list.domain.ReadingProgress
import org.koitharu.kotatsu.parsers.model.MangaChapter
import kotlin.math.ceil

data class HistoryInfo(
	val totalChapters: Int,
	val currentChapter: Int,
	val history: MangaHistory?,
	val isIncognitoMode: Boolean,
	val isChapterMissing: Boolean,
	val canDownload: Boolean,
	val estimatedTime: ReadingTime?,
	/** The chapter last read, if the stored or loaded list has it, in any branch. */
	val lastReadChapter: MangaChapter? = null,
) {
	val isValid: Boolean
		get() = totalChapters >= 0

	val canContinue
		get() = currentChapter >= 0

	/**
	 * How far the manga was read. Shown whenever there is a history, not only once the chapter read is found:
	 * with the source down, it can not be, and the progress is still the user's.
	 */
	val percent: Float
		get() = history?.percent ?: 0f

	/**
	 * Roughly which chapter the reading position is at, from [percent] of the chapters there were when last read,
	 * for when the chapter itself can not be found (the source is down, or changed its chapter links); null if that
	 * count is not known.
	 */
	val estimatedChapter: Int?
		get() {
			val count = history?.chaptersCount ?: return null
			if (count <= 0 || !ReadingProgress.isValid(percent)) {
				return null
			}
			return ceil(percent * count).toInt().coerceIn(1, count)
		}
}

fun HistoryInfo(
	manga: MangaDetails?,
	branch: String?,
	history: MangaHistory?,
	isIncognitoMode: Boolean,
	estimatedTime: ReadingTime?,
): HistoryInfo {
	val chapters = if (manga?.chapters?.isEmpty() == true) {
		emptyList()
	} else {
		manga?.chapters?.get(branch)
	}
	val currentChapter = if (history != null && !chapters.isNullOrEmpty()) {
		chapters.indexOfFirst { it.id == history.chapterId }
	} else {
		-2
	}
	return HistoryInfo(
		totalChapters = chapters?.size ?: -1,
		currentChapter = currentChapter,
		history = history,
		isIncognitoMode = isIncognitoMode,
		isChapterMissing = history != null && manga?.isLoaded == true && manga.allChapters.none { it.id == history.chapterId },
		canDownload = manga?.isLocal == false,
		estimatedTime = estimatedTime,
		lastReadChapter = history?.let { h -> manga?.allChapters?.find { it.id == h.chapterId } },
	)
}
