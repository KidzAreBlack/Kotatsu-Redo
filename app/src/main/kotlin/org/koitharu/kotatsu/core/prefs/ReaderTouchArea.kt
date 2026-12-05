package org.koitharu.kotatsu.core.prefs

import androidx.annotation.StringRes
import org.koitharu.kotatsu.R

/**
 * Which parts of the screen the reader takes touches from. On phones with curved or narrow edges the hand holding
 * the phone can touch the screen and turn or scroll the page: the edges on that side can be made to ignore touches.
 */
enum class ReaderTouchArea(
	@StringRes val titleResId: Int,
	val ignoresLeft: Boolean,
	val ignoresRight: Boolean,
) {

	WHOLE_SCREEN(R.string.touch_area_whole_screen, ignoresLeft = false, ignoresRight = false),
	IGNORE_LEFT(R.string.touch_area_ignore_left, ignoresLeft = true, ignoresRight = false),
	IGNORE_RIGHT(R.string.touch_area_ignore_right, ignoresLeft = false, ignoresRight = true),
	IGNORE_BOTH(R.string.touch_area_ignore_both, ignoresLeft = true, ignoresRight = true),
}
