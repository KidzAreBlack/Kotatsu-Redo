package org.koitharu.kotatsu.image.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koitharu.kotatsu.core.db.MangaDatabase
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Covers of the manga in the library (favourites and history), kept in the app's own storage rather than the image
 * cache: the cache is limited in size and can be emptied by the system or a cleaner app, so a favourite's cover could
 * go missing and, on a site that blocks or no longer works, not come back. Next to each cover is the address it was
 * downloaded from, so one that changed is downloaded again (the saved one stays shown if that fails).
 *
 * Their descriptions are kept here too: the database doesn't store them, so a manga page had none to show until the
 * source answered, and none at all when it is slow, blocking or broken.
 */
@Singleton
class SavedCovers @Inject constructor(
	@ApplicationContext context: Context,
	private val database: MangaDatabase,
) {

	private val dir = File(context.filesDir, DIR_NAME)

	/** The saved cover of [mangaId] and the address it came from, if there is one. */
	suspend fun find(mangaId: Long): Saved? = withContext(Dispatchers.IO) {
		val file = coverFile(mangaId)
		if (file.isFile && file.length() > 0) {
			Saved(file, urlFile(mangaId).takeIf { it.isFile }?.readText())
		} else {
			null
		}
	}

	suspend fun isInLibrary(mangaId: Long): Boolean = database.getHistoryDao().isInLibrary(mangaId)

	/** Keeps a copy of [source] (a downloaded cover) as the cover of [mangaId], from [url]. */
	suspend fun save(mangaId: Long, url: String, source: File) = withContext(Dispatchers.IO) {
		dir.mkdirs()
		// Written aside and then renamed, so a cover being read is never half written
		val tmp = File(dir, "$mangaId.tmp")
		source.copyTo(tmp, overwrite = true)
		check(tmp.renameTo(coverFile(mangaId)))
		urlFile(mangaId).writeText(url)
	}

	/** The description last loaded for [mangaId], if it is in the library and had one. */
	suspend fun findDescription(mangaId: Long): String? = withContext(Dispatchers.IO) {
		descriptionFile(mangaId).takeIf { it.isFile }?.readText()?.takeUnless { it.isBlank() }
	}

	/** Keeps [description] for [mangaId] when it is in the library and the one kept differs. */
	suspend fun saveDescription(mangaId: Long, description: String) {
		if (description.isBlank() || findDescription(mangaId) == description || !isInLibrary(mangaId)) {
			return
		}
		withContext(Dispatchers.IO) {
			dir.mkdirs()
			val tmp = File(dir, "$mangaId.desc.tmp")
			tmp.writeText(description)
			check(tmp.renameTo(descriptionFile(mangaId)))
		}
	}

	suspend fun delete(mangaId: Long) = withContext(Dispatchers.IO) {
		coverFile(mangaId).delete()
		urlFile(mangaId).delete()
	}

	/** Deletes the covers and descriptions of manga no longer in favourites or history. */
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
				}
			}
		}
	}

	private fun coverFile(mangaId: Long) = File(dir, "$mangaId.img")

	private fun urlFile(mangaId: Long) = File(dir, "$mangaId.url")

	private fun descriptionFile(mangaId: Long) = File(dir, "$mangaId.desc")

	class Saved(
		val file: File,
		val url: String?,
	)

	private companion object {

		const val DIR_NAME = "saved_covers"
	}
}
