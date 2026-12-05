package org.koitharu.kotatsu.reader.ui

import android.view.MotionEvent
import org.koitharu.kotatsu.core.prefs.ReaderTouchArea

/**
 * Drops the fingers that land on an ignored edge of the screen ([ReaderTouchArea]), and only those: a palm resting
 * on the edge does not turn the page, and does not stop the thumb scrolling in the middle either. The events left
 * are rebuilt as if the dropped fingers had never touched (a thumb landing after the palm starts its own gesture).
 */
class EdgeTouchFilter {

	/** Ids of the pointers of the current gesture that landed on an ignored edge. */
	private val ignored = HashSet<Int>()
	private var downTime = 0L

	/**
	 * The event to dispatch: [event] itself when nothing is ignored, a new one (to be recycled by the caller) without
	 * the ignored fingers, or null when it only concerns ignored fingers.
	 */
	fun filter(event: MotionEvent, area: ReaderTouchArea, width: Int): MotionEvent? {
		val action = event.actionMasked
		if (action == MotionEvent.ACTION_DOWN) {
			ignored.clear()
			downTime = event.downTime
		}
		if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
			val index = event.actionIndex
			if (area != ReaderTouchArea.WHOLE_SCREEN && isOnIgnoredEdge(event.getX(index), area, width)) {
				ignored.add(event.getPointerId(index))
			}
		}
		if (ignored.isEmpty()) {
			return event
		}
		val result = rebuild(event, action)
		if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
			ignored.clear()
		}
		return result
	}

	private fun rebuild(event: MotionEvent, action: Int): MotionEvent? {
		val kept = (0 until event.pointerCount).filter { event.getPointerId(it) !in ignored }
		val actionIndex = event.actionIndex
		val actionPointerKept = event.getPointerId(actionIndex) !in ignored
		val newAction = when (action) {
			MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
				if (!actionPointerKept) return null
				if (kept.size == 1) {
					downTime = event.eventTime // the first finger that counts: its gesture starts now
					MotionEvent.ACTION_DOWN
				} else {
					pointerAction(MotionEvent.ACTION_POINTER_DOWN, kept.indexOf(actionIndex))
				}
			}

			MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
				if (!actionPointerKept) return null
				if (kept.size == 1) {
					MotionEvent.ACTION_UP
				} else {
					pointerAction(MotionEvent.ACTION_POINTER_UP, kept.indexOf(actionIndex))
				}
			}

			MotionEvent.ACTION_MOVE -> MotionEvent.ACTION_MOVE
			MotionEvent.ACTION_CANCEL -> MotionEvent.ACTION_CANCEL
			else -> return null
		}
		if (kept.isEmpty()) {
			return null
		}
		val properties = Array(kept.size) {
			MotionEvent.PointerProperties().also { p -> event.getPointerProperties(kept[it], p) }
		}
		val coords = Array(kept.size) {
			MotionEvent.PointerCoords().also { c -> event.getPointerCoords(kept[it], c) }
		}
		return MotionEvent.obtain(
			downTime,
			event.eventTime,
			newAction,
			kept.size,
			properties,
			coords,
			event.metaState,
			event.buttonState,
			event.xPrecision,
			event.yPrecision,
			event.deviceId,
			event.edgeFlags,
			event.source,
			event.flags,
		)
	}

	private fun pointerAction(action: Int, index: Int): Int =
		action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

	private fun isOnIgnoredEdge(x: Float, area: ReaderTouchArea, width: Int): Boolean {
		val edge = width * EDGE_FRACTION
		return (area.ignoresLeft && x < edge) || (area.ignoresRight && x > width - edge)
	}

	private companion object {

		/** Width of an ignored edge, as a part of the screen's width */
		const val EDGE_FRACTION = 0.12f
	}
}
