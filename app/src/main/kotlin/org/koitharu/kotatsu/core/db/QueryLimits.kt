package org.koitharu.kotatsu.core.db

/**
 * Most ids to put in one `IN (...)` query: SQLite takes up to 999 parameters on older Android versions. Longer
 * lists go in chunks of this size.
 */
const val MAX_QUERY_IDS = 900
