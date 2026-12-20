package org.koitharu.kotatsu.history.domain

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Tells the manga lists that a reading progress was recalculated in the background (a manga opened with new chapters
 * out): their progress rings were drawn from the old value and nothing else makes them look again. Reading itself
 * doesn't go through here, so lists aren't redrawn on every page turned.
 */
object ProgressRewrites {

	private val changes = MutableSharedFlow<Long>(extraBufferCapacity = 16)

	val flow: SharedFlow<Long> = changes.asSharedFlow()

	fun notify(mangaId: Long) {
		changes.tryEmit(mangaId)
	}
}
