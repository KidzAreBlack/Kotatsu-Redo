package org.koitharu.kotatsu.image.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Covers of the manga in the library (favourites and history), kept in the app's own storage rather than the image
 * cache: the cache is limited in size and can be emptied by the system or a cleaner app, so a favourite's cover could
 * go missing and, on a site that blocks or no longer works, not come back. Next to each cover is the address it was
 * downloaded from, so one that changed is downloaded again (the saved one stays shown if that fails).
 */
@Singleton
class SavedCovers @Inject constructor(
	@ApplicationContext context: Context,
	private val database: MangaDatabase,
) {

	private val dir = File(context.filesDir, DIR_NAME)

	/**
	 * The address each saved cover came from, read from the folder once: covers are looked up on every bind, from
	 * the memory cache too, and a file read for each would be wasted on scrolling.
	 */
	private val index = ConcurrentHashMap<Long, String>()
	private val indexLock = Mutex()

	@Volatile
	private var isIndexed = false

	/** Manga last found outside the library, and when: not asked again on every bind of their cover. */
	private val notInLibrary = ConcurrentHashMap<Long, Long>()

	/** The saved cover of [mangaId] and the address it came from, if there is one. */
	suspend fun find(mangaId: Long): Saved? {
		ensureIndexed()
		val url = index[mangaId] ?: return null
		return Saved(coverFile(mangaId), url)
	}

	suspend fun isInLibrary(mangaId: Long): Boolean {
		val checkedAt = notInLibrary[mangaId]
		if (checkedAt != null && System.currentTimeMillis() - checkedAt < NOT_IN_LIBRARY_TTL) {
			return false
		}
		val isIn = database.getHistoryDao().isInLibrary(mangaId)
		if (isIn) {
			notInLibrary.remove(mangaId)
		} else {
			notInLibrary[mangaId] = System.currentTimeMillis()
		}
		return isIn
	}

	private suspend fun ensureIndexed() {
		if (isIndexed) {
			return
		}
		indexLock.withLock {
			if (isIndexed) {
				return
			}
			withContext(Dispatchers.IO) {
				dir.listFiles { f -> f.name.endsWith(".url") }?.forEach { urlFile ->
					val id = urlFile.name.substringBefore('.').toLongOrNull() ?: return@forEach
					if (coverFile(id).length() > 0) {
						index[id] = urlFile.readText()
					}
				}
			}
			isIndexed = true
		}
	}

	/** Keeps a copy of [source] (a downloaded cover) as the cover of [mangaId], from [url]. */
	suspend fun save(mangaId: Long, url: String, source: File) = withContext(Dispatchers.IO) {
		dir.mkdirs()
		// Written aside and then renamed, so a cover being read is never half written
		val tmp = File(dir, "$mangaId.tmp")
		source.copyTo(tmp, overwrite = true)
		check(tmp.renameTo(coverFile(mangaId)))
		urlFile(mangaId).writeText(url)
		index[mangaId] = url
	}


	/** Deletes the covers of manga no longer in favourites or history. */
	suspend fun cleanup() {
		val files = withContext(Dispatchers.IO) { dir.listFiles() } ?: return
		if (files.isEmpty()) {
			return
		}
		val library = database.getHistoryDao().findLibraryMangaIds().toHashSet()
		withContext(Dispatchers.IO) {
			for (file in files) {
				val id = file.name.substringBefore('.').toLongOrNull()
				if (id == null || id !in library) {
					file.delete()
					if (id != null) {
						index.remove(id)
					}
				}
			}
		}
	}

	private fun coverFile(mangaId: Long) = File(dir, "$mangaId.img")

	private fun urlFile(mangaId: Long) = File(dir, "$mangaId.url")

	class Saved(
		val file: File,
		val url: String?,
	)

	private companion object {

		const val DIR_NAME = "saved_covers"

		/** A manga favourited or read gets its cover saved within this long */
		const val NOT_IN_LIBRARY_TTL = 5 * 60 * 1000L
	}
}
