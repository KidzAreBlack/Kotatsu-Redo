package org.koitharu.kotatsu.list.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaCompactListModel
import org.koitharu.kotatsu.list.ui.model.MangaDetailedListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import javax.inject.Inject

/**
 * Puts the chapter each manga was last read at ("Ch. 85") on a built list: on the cover in a grid, as the subtitle in
 * the lists. One lookup for the whole list, from what is stored, so it works whether or not the source does.
 */
class LastReadChapterLabels @Inject constructor(
	@ApplicationContext private val context: Context,
	private val historyRepository: HistoryRepository,
) {

	suspend fun applyTo(items: List<ListModel>): List<ListModel> {
		val ids = items.mapNotNull { (it as? MangaListModel)?.manga?.id }
		if (ids.isEmpty()) {
			return items
		}
		val labels = historyRepository.getLastReadChapters(ids)
		if (labels.isEmpty()) {
			return items
		}
		return items.map { item ->
			val chapter = (item as? MangaListModel)?.let { labels[it.manga.id] } ?: return@map item
			val label = context.getString(
				if (chapter.isEstimate) R.string.last_read_chapter_estimated else R.string.last_read_chapter_short,
				chapter.text,
			)
			when (item) {
				is MangaGridModel -> item.copy(lastReadChapter = label)
				is MangaDetailedListModel -> item.copy(subtitle = label)
				is MangaCompactListModel -> item.copy(subtitle = label)
				else -> item
			}
		}
	}
}
