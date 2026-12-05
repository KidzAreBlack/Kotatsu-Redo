package org.koitharu.kotatsu.image.domain

import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import dagger.Lazy
import org.koitharu.kotatsu.core.model.isLocal
import org.koitharu.kotatsu.core.util.ext.mangaKey
import org.koitharu.kotatsu.core.util.ext.printStackTraceDebug
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import javax.inject.Inject

/**
 * Shows a library manga's cover from [SavedCovers] when there is one for its current address, and saves the cover of
 * one whenever it is downloaded. A cover whose address changed is downloaded again, the saved one shown if that fails
 * (offline, a site that blocks or no longer works).
 *
 * Only the list cover of a manga ([org.koitharu.kotatsu.parsers.model.Manga.coverUrl]) is kept, one per manga.
 */
class SavedCoverInterceptor @Inject constructor(
	private val savedCovers: SavedCovers,
	private val imageLoader: Lazy<ImageLoader>,
) : Interceptor {

	override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
		val request = chain.request
		val manga = request.extras[mangaKey]
		val url = request.data as? String
		if (manga == null || url.isNullOrEmpty() || url != manga.coverUrl || manga.isLocal) {
			return chain.proceed()
		}
		val saved = runCatchingCancellable { savedCovers.find(manga.id) }.getOrNull()
		if (saved != null && saved.url == url) {
			val result = chain.withRequest(request.newBuilder().data(saved.file).build()).proceed()
			if (result is SuccessResult) {
				return result
			}
			runCatchingCancellable { savedCovers.delete(manga.id) } // unreadable: downloaded again below
		}
		val result = chain.proceed()
		if (result is SuccessResult) {
			runCatchingCancellable {
				save(manga.id, url, result)
			}.onFailure {
				it.printStackTraceDebug()
			}
			return result
		}
		// Could not be downloaded: the cover saved from its old address is still better than none
		if (saved != null && saved.url != url) {
			val fallback = chain.withRequest(request.newBuilder().data(saved.file).build()).proceed()
			if (fallback is SuccessResult) {
				return fallback
			}
		}
		return result
	}

	private suspend fun save(mangaId: Long, url: String, result: SuccessResult) {
		val key = result.diskCacheKey ?: return // from memory only: saved the next time it is read from disk
		if (!savedCovers.isInLibrary(mangaId)) {
			return
		}
		imageLoader.get().diskCache?.openSnapshot(key)?.use { snapshot ->
			savedCovers.save(mangaId, url, snapshot.data.toFile())
		}
	}
}
