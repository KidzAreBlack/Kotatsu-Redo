package org.koitharu.kotatsu.favourites.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.koitharu.kotatsu.list.domain.ListSortOrder
import org.koitharu.kotatsu.parsers.model.Manga
import java.text.Normalizer
import javax.inject.Inject

/**
 * Favourites that are the same series more than once, usually from different sources (or the same source under
 * a link it has since changed), so the extra copies can be found and migrated or removed.
 */
class FindFavouriteDuplicatesUseCase @Inject constructor(
	private val repository: FavouritesRepository,
) {

	/** Groups of two or more favourites with a title in common, by name; kept up to date with the favourites. */
	fun observe(): Flow<List<List<Manga>>> = repository
		.observeAll(ListSortOrder.ALPHABETIC, emptySet(), Int.MAX_VALUE)
		.map(::groupDuplicates)
}

private const val MIN_KEY_LENGTH = 3

/**
 * [manga] grouped by series: two are the same one when any of their titles, alternative ones included, match by
 * [titleKey]. Only groups of two or more, in the order of their first member in [manga].
 */
internal fun groupDuplicates(manga: List<Manga>): List<List<Manga>> {
	// Union-find over the list: A may match B by its main title, and B match C by an alternative one
	val parent = IntArray(manga.size) { it }
	fun find(i: Int): Int {
		var x = i
		while (parent[x] != x) {
			parent[x] = parent[parent[x]]
			x = parent[x]
		}
		return x
	}

	val firstByKey = HashMap<String, Int>()
	manga.forEachIndexed { i, item ->
		for (title in item.altTitles + item.title) {
			val key = titleKey(title)
			if (key.length < MIN_KEY_LENGTH) {
				continue // too short to tell series apart
			}
			val other = firstByKey.putIfAbsent(key, i) ?: continue
			parent[find(i)] = find(other)
		}
	}
	return manga.indices
		.groupBy(::find)
		.values
		.filter { it.size > 1 }
		.map { group -> group.map(manga::get) }
}

/**
 * [title] reduced to what two sources write the same: letters and digits of any script, lowercase, without
 * accents. Sources differ in case, apostrophes (' or ’), dashes, colons and spacing far more than in words.
 */
internal fun titleKey(title: String): String {
	val decomposed = Normalizer.normalize(title, Normalizer.Form.NFKD)
	val result = StringBuilder(decomposed.length)
	for (c in decomposed) {
		if (Character.getType(c) == Character.NON_SPACING_MARK.toInt()) {
			continue // the accent of a decomposed letter
		}
		if (c.isLetterOrDigit()) {
			result.append(c.lowercaseChar())
		}
	}
	return result.toString()
}
