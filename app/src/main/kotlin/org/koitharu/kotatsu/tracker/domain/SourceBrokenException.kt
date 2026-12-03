package org.koitharu.kotatsu.tracker.domain

/** A manga not checked, as its source did not answer the check of another of its manga. */
class SourceBrokenException(
	val sourceName: String,
) : RuntimeException("Skipped: source $sourceName is not working")
