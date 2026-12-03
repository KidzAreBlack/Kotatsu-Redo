package org.koitharu.kotatsu.details.domain

import kotlinx.coroutines.flow.first
import org.koitharu.kotatsu.core.parser.MangaDataRepository
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.parsers.model.Manga
import org.koitharu.kotatsu.parsers.model.MangaChapter
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.parsers.util.findById
import javax.inject.Inject

/**
 * Where to pick up a manga not read yet, from how far the same series was read on another source.
 *
 * Opened from "Find similar", an alternative has no history of its own, so it could only be read from chapter 1
 * however far the reader had got with the manga they were looking for it from. This finds the chapter that one
 * was left at, and the chapter with the same number here, to offer resuming there.
 *
 * Nothing is stored: reading makes a history of its own as usual, and the other manga is left as it is.
 */
class BorrowedProgressUseCase @Inject constructor(
	private val historyRepository: HistoryRepository,
	private val mangaDataRepository: MangaDataRepository,
) {

	/**
	 * The chapter of [manga] numbered as the one the manga with [originId] was left at, preferring [branch];
	 * null if that one was not read, or its chapter has no number, or no chapter here has that number.
	 */
	suspend operator fun invoke(originId: Long, manga: Manga, branch: String?): BorrowedProgress? {
		val originHistory = historyRepository.observeOne(originId).first() ?: return null
		val origin = mangaDataRepository.findMangaById(originId, withChapters = true) ?: return null
		val originChapter = origin.chapters?.findById(originHistory.chapterId) ?: return null
		val allChapters = manga.chapters.orEmpty()
		val chapters = allChapters.filter { it.branch == branch }.ifEmpty { allChapters }
		val chapter = chapters.findSameChapter(originChapter) ?: return null
		return BorrowedProgress(chapter, origin.source)
	}

	/** By number, in the same volume if there is one: sources often number volumes differently, or not at all. */
	private fun List<MangaChapter>.findSameChapter(chapter: MangaChapter): MangaChapter? {
		if (chapter.number <= 0f) {
			return null
		}
		val sameNumber = filter { it.number == chapter.number }
		return sameNumber.firstOrNull { it.volume == chapter.volume } ?: sameNumber.firstOrNull()
	}
}

/** [chapter] of this manga is where the series was left when read on [source]. */
data class BorrowedProgress(
	val chapter: MangaChapter,
	val source: MangaSource,
)
