package org.koitharu.kotatsu.backups.data

import androidx.collection.ArrayMap
import androidx.room.withTransaction
import dagger.Reusable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.serializer
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.backups.data.model.BackupIndex
import org.koitharu.kotatsu.backups.data.model.BookmarkBackup
import org.koitharu.kotatsu.backups.data.model.CategoryBackup
import org.koitharu.kotatsu.backups.data.model.FavouriteBackup
import org.koitharu.kotatsu.backups.data.model.DismissedBackup
import org.koitharu.kotatsu.backups.data.model.HiddenImageBackup
import org.koitharu.kotatsu.backups.data.model.HistoryBackup
import org.koitharu.kotatsu.backups.data.model.MangaBackup
import org.koitharu.kotatsu.backups.data.model.ScrobblingBackup
import org.koitharu.kotatsu.backups.data.model.SourceBackup
import org.koitharu.kotatsu.backups.data.model.StatisticBackup
import org.koitharu.kotatsu.backups.domain.BackupSection
import org.koitharu.kotatsu.backups.domain.RestoreCheck
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.CompositeResult
import org.koitharu.kotatsu.core.util.progress.Progress
import org.koitharu.kotatsu.explore.data.MangaSourcesRepository
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.filter.data.SavedFiltersRepository
import org.koitharu.kotatsu.parsers.util.runCatchingCancellable
import org.koitharu.kotatsu.reader.data.TapGridSettings
import org.koitharu.kotatsu.discover.data.DiscoverDismissals
import org.koitharu.kotatsu.reader.data.erase.HiddenImagesRepository
import org.koitharu.kotatsu.sourcescore.data.CommunitySettings
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject

@Reusable
class BackupRepository @Inject constructor(
    private val database: MangaDatabase,
    private val settings: AppSettings,
    private val tapGridSettings: TapGridSettings,
    private val mangaSourcesRepository: MangaSourcesRepository,
    private val savedFiltersRepository: SavedFiltersRepository,
    /**
     * Nullable so [org.koitharu.kotatsu.backups.domain.AppBackupAgent] can keep constructing this by
     * hand: a backup agent runs in its own process with no Hilt graph. Dagger ignores the default and
     * injects the real instance; the agent simply omits the identity section.
     */
    private val communitySettings: CommunitySettings? = null,
    /** Nullable for the same reason: a backup agent's has no Hilt graph, and writes an empty section. */
    private val hiddenImages: HiddenImagesRepository? = null,
    /** Nullable for the same reason: a backup agent writes an empty section and restores nothing. */
    private val dismissals: DiscoverDismissals? = null,
) {

    private companion object {
        const val KEY_IDENTITY_SECRET = "secret"
        const val KEY_IDENTITY_NICKNAME = "nickname"

        /** Items per transaction: few enough commits to be quick, and a failed batch is cheap to redo one by one. */
        const val RESTORE_BATCH_SIZE = 250
    }

    private val json = Json {
        allowSpecialFloatingPointValues = true
        coerceInputValues = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        useAlternativeNames = false
    }

    suspend fun createBackup(
        output: ZipOutputStream,
        progress: FlowCollector<Progress>?,
    ) {
        progress?.emit(Progress.INDETERMINATE)
        var commonProgress = Progress(0, BackupSection.entries.size)
        for (section in BackupSection.entries) {
            when (section) {
                BackupSection.INDEX -> output.writeJsonArray(
                    section = BackupSection.INDEX,
                    data = flowOf(BackupIndex()),
                    serializer = serializer(),
                )

                BackupSection.HISTORY -> output.writeJsonArray(
                    section = BackupSection.HISTORY,
                    data = database.getHistoryDao().dump().map { HistoryBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.CATEGORIES -> output.writeJsonArray(
                    section = BackupSection.CATEGORIES,
                    data = database.getFavouriteCategoriesDao().findAll().asFlow().map { CategoryBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.FAVOURITES -> output.writeJsonArray(
                    section = BackupSection.FAVOURITES,
                    data = database.getFavouritesDao().dump().map { FavouriteBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.SETTINGS -> output.writeString(
                    section = BackupSection.SETTINGS,
                    data = dumpSettings(),
                )

                BackupSection.IDENTITY -> output.writeString(
                    section = BackupSection.IDENTITY,
                    data = dumpIdentity(),
                )

                BackupSection.SETTINGS_READER_GRID -> output.writeString(
                    section = BackupSection.SETTINGS_READER_GRID,
                    data = dumpReaderGridSettings(),
                )

                BackupSection.BOOKMARKS -> output.writeJsonArray(
                    section = BackupSection.BOOKMARKS,
                    data = database.getBookmarksDao().dump().map { BookmarkBackup(it.first, it.second) },
                    serializer = serializer(),
                )

                BackupSection.SOURCES -> output.writeJsonArray(
                    section = BackupSection.SOURCES,
                    data = database.getSourcesDao().dumpEnabled().map { SourceBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.SCROBBLING -> output.writeJsonArray(
                    section = BackupSection.SCROBBLING,
                    data = database.getScrobblingDao().dumpEnabled().map { ScrobblingBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.STATS -> output.writeJsonArray(
                    section = BackupSection.STATS,
                    data = database.getStatsDao().dumpEnabled().map { StatisticBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.HIDDEN_IMAGES -> output.writeJsonArray(
                    section = BackupSection.HIDDEN_IMAGES,
                    data = hiddenImages?.dump().orEmpty().asFlow().map { HiddenImageBackup(it) },
                    serializer = serializer(),
                )

                BackupSection.DISMISSED -> output.writeJsonArray(
                    section = BackupSection.DISMISSED,
                    data = dismissals?.get()?.entries.orEmpty().entries.asFlow().map { DismissedBackup.of(it.key, it.value) },
                    serializer = serializer(),
                )

                BackupSection.SAVED_FILTERS -> {
                    val sources = mangaSourcesRepository.getEnabledSources()
                    val filters = sources.flatMap { source ->
                        savedFiltersRepository.getAll(source)
                    }
                    output.writeJsonArray(
                        section = BackupSection.SAVED_FILTERS,
                        data = filters.asFlow(),
                        serializer = serializer(),
                    )
                }
            }
            progress?.emit(commonProgress)
            commonProgress++
        }
        progress?.emit(commonProgress)
    }

    suspend fun restoreBackup(
        input: ZipInputStream,
        sections: Set<BackupSection>,
        progress: FlowCollector<Progress>?,
    ): CompositeResult {
        progress?.emit(Progress.INDETERMINATE)
        val restoredManga = RestoredManga()
        var commonProgress = Progress(0, sections.size)
        var entry = input.nextEntry
        var result = CompositeResult.EMPTY
        while (entry != null) {
            val section = BackupSection.of(entry)
            if (section in sections) {
                result += when (section) {
                    BackupSection.INDEX -> CompositeResult.EMPTY // useless in our case
                    BackupSection.HISTORY -> input.readJsonArray<HistoryBackup>(serializer()).restoreToDb(restoredManga) {
                        upsertManga(it.manga, restoredManga)
                        getHistoryDao().upsert(it.toEntity())
                    }

                    BackupSection.CATEGORIES -> input.readJsonArray<CategoryBackup>(serializer()).restoreToDb(restoredManga) {
                        getFavouriteCategoriesDao().upsert(it.toEntity())
                    }

                    BackupSection.FAVOURITES -> input.readJsonArray<FavouriteBackup>(serializer()).restoreToDb(restoredManga) {
                        upsertManga(it.manga, restoredManga)
                        getFavouritesDao().upsert(it.toEntity())
                    }

                    BackupSection.SETTINGS -> input.readMap().let {
                        settings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.IDENTITY -> input.readMap().let {
                        restoreIdentity(it)
                        CompositeResult.success()
                    }

                    BackupSection.SETTINGS_READER_GRID -> input.readMap().let {
                        tapGridSettings.upsertAll(it)
                        CompositeResult.success()
                    }

                    BackupSection.BOOKMARKS -> input.readJsonArray<BookmarkBackup>(serializer()).restoreToDb(restoredManga) {
                        upsertManga(it.manga, restoredManga)
                        getBookmarksDao().upsert(it.bookmarks.map { b -> b.toEntity() })
                    }

                    BackupSection.SOURCES -> restoreSources(input.readJsonArray<SourceBackup>(serializer()).toList())

                    BackupSection.SCROBBLING -> input.readJsonArray<ScrobblingBackup>(serializer()).restoreToDb(restoredManga) {
                        getScrobblingDao().upsert(it.toEntity())
                    }

                    BackupSection.STATS -> input.readJsonArray<StatisticBackup>(serializer()).restoreToDb(restoredManga) {
                        getStatsDao().upsert(it.toEntity())
                    }

                    BackupSection.SAVED_FILTERS -> input.readJsonArray<PersistableFilter>(serializer())
                        .restoreWithoutTransaction {
                            savedFiltersRepository.save(it)
                        }

                    BackupSection.HIDDEN_IMAGES -> input.readJsonArray<HiddenImageBackup>(serializer())
                        .restoreWithoutTransaction {
                            hiddenImages?.restore(it.toEntity())
                        }

                    // Merged with what is here: a pass already on this device is kept as it is
                    BackupSection.DISMISSED -> input.readJsonArray<DismissedBackup>(serializer())
                        .restoreWithoutTransaction {
                            dismissals?.store?.restore(listOf(it.key to it.entry))
                        }

                    null -> CompositeResult.EMPTY // skip unknown entries
                }
                progress?.emit(commonProgress)
                commonProgress++
            }
            input.closeEntry()
            entry = input.nextEntry
        }
        progress?.emit(commonProgress)
        return result
    }

    /**
     * What of [sections] of the backup in [input] is in the app now, read again after restoring it: categories,
     * favourites (in their category), history, bookmarks and enabled sources, the things a user would miss. Settings
     * and the rest have no items to count, and their errors are reported by the restore itself.
     */
    suspend fun verifyRestore(input: ZipInputStream, sections: Set<BackupSection>): List<RestoreCheck> {
        val checks = ArrayList<RestoreCheck>()
        var entry = input.nextEntry
        while (entry != null) {
            val section = BackupSection.of(entry)
            if (section != null && section in sections) {
                when (section) {
                    BackupSection.CATEGORIES -> {
                        val present = database.getFavouriteCategoriesDao().findAll().mapTo(HashSet()) { it.categoryId }
                        checks += input.readJsonArray<CategoryBackup>(serializer()).check(section) {
                            if (it.categoryId in present) null else it.title
                        }
                    }

                    BackupSection.FAVOURITES -> {
                        val dao = database.getFavouritesDao()
                        val byCategory = HashMap<Long, Set<Long>>()
                        checks += input.readJsonArray<FavouriteBackup>(serializer()).check(section) {
                            val present = byCategory.getOrPut(it.categoryId) { dao.findMangaIds(it.categoryId).toHashSet() }
                            if (it.mangaId in present) null else it.manga.title
                        }
                    }

                    BackupSection.HISTORY -> {
                        val present = database.getHistoryDao().findAllIds().toHashSet()
                        checks += input.readJsonArray<HistoryBackup>(serializer()).check(section) {
                            if (it.mangaId in present) null else it.manga.title
                        }
                    }

                    BackupSection.SOURCES -> {
                        val present = database.getSourcesDao().findAllEnabledNames().toHashSet()
                        checks += input.readJsonArray<SourceBackup>(serializer()).check(section) {
                            if (it.source in present) null else it.source
                        }
                    }

                    BackupSection.BOOKMARKS -> {
                        val dao = database.getBookmarksDao()
                        var total = 0
                        val missing = ArrayList<String>()
                        for (item in input.readJsonArray<BookmarkBackup>(serializer())) {
                            for (bookmark in item.bookmarks) {
                                total++
                                if (dao.find(bookmark.pageId) == null) {
                                    missing += item.manga.title
                                }
                            }
                        }
                        checks += RestoreCheck(section, total, missing.distinct())
                    }

                    else -> Unit
                }
            }
            input.closeEntry()
            entry = input.nextEntry
        }
        return checks
    }

    /** Counts the items, and names those [missingName] says are not in the app. */
    private inline fun <T> Sequence<T>.check(section: BackupSection, missingName: (T) -> String?): RestoreCheck {
        var total = 0
        val missing = ArrayList<String>()
        for (item in this) {
            total++
            missingName(item)?.let { missing += it }
        }
        return RestoreCheck(section, total, missing)
    }

    private suspend fun <T> ZipOutputStream.writeJsonArray(
        section: BackupSection,
        data: Flow<T>,
        serializer: SerializationStrategy<T>,
    ) {
        data.onStart {
            putNextEntry(ZipEntry(section.entryName))
            write("[")
        }.onCompletion { error ->
            if (error == null) {
                write("]")
            }
            closeEntry()
            flush()
        }.collectIndexed { index, value ->
            if (index > 0) {
                write(",")
            }
            json.encodeToStream(serializer, value, this)
        }
    }

    private fun <T> InputStream.readJsonArray(
        serializer: DeserializationStrategy<T>,
    ): Sequence<T> = json.decodeToSequence(this, serializer, DecodeSequenceMode.ARRAY_WRAPPED)

    private fun InputStream.readMap(): Map<String, Any?> {
        val jo = JSONArray(readString()).getJSONObject(0)
        val map = ArrayMap<String, Any?>(jo.length())
        val keys = jo.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = jo.get(key)
        }
        return map
    }

    private fun ZipOutputStream.writeString(
        section: BackupSection,
        data: String,
    ) {
        putNextEntry(ZipEntry(section.entryName))
        try {
            write("[")
            write(data)
            write("]")
        } finally {
            closeEntry()
            flush()
        }
    }

    private fun OutputStream.write(str: String) = write(str.toByteArray())

    private fun InputStream.readString(): String = readBytes().decodeToString()

    /**
     * Only the key and the nickname. Deliberately not `registered` or `nickname_synced`: those
     * describe this install's conversation with the server, and a restored device has to introduce
     * itself again.
     */
    private fun dumpIdentity(): String {
        val json = JSONObject()
        communitySettings?.peekSecret()?.let { json.put(KEY_IDENTITY_SECRET, it) }
        communitySettings?.nickname?.let { json.put(KEY_IDENTITY_NICKNAME, it) }
        return json.toString()
    }

    private fun restoreIdentity(values: Map<String, Any?>) {
        val secret = values[KEY_IDENTITY_SECRET] as? String
        if (secret.isNullOrEmpty()) return
        val community = communitySettings ?: return
        if (!community.adoptSecret(secret)) return
        (values[KEY_IDENTITY_NICKNAME] as? String)?.let { community.nickname = it }

        // A key in the backup is proof this person opted in already and has had a name for months.
        // Asking both questions again is the restore failing to restore: the account comes back but
        // the app behaves as though it had never met them. If the backup predates the nickname being
        // stored, the first sync takes it from the server rather than asking.
        community.isEnabled = true
        community.hasSeenOnboarding = true
    }

    private fun dumpSettings(): String {
        val map = settings.getAllValues().toMutableMap()
        map.remove(AppSettings.KEY_APP_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_PASSWORD)
        map.remove(AppSettings.KEY_PROXY_LOGIN)
        map.remove(AppSettings.KEY_INCOGNITO_MODE)
        return JSONObject(map).toString()
    }

    private fun dumpReaderGridSettings(): String {
        return JSONObject(tapGridSettings.getAllValues()).toString()
    }

    /**
     * Makes the sources enabled here exactly those of the backup, which lists only the enabled ones: the others are
     * disabled first, so the ones enabled here and not there do not stay on.
     *
     * One transaction, so a backup whose sources can not be restored leaves them as they were, rather than all off.
     * A backup with no sources in it (an old or damaged one) changes nothing.
     */
    private suspend fun restoreSources(sources: List<SourceBackup>): CompositeResult {
        if (sources.isEmpty()) {
            return CompositeResult.EMPTY
        }
        return runCatchingCancellable {
            database.withTransaction {
                val dao = database.getSourcesDao()
                dao.disableAllSources()
                for (source in sources) {
                    dao.upsert(source.toEntity())
                }
            }
        }.fold(
            onSuccess = { sources.fold(CompositeResult.EMPTY) { acc, _ -> acc + CompositeResult.success() } },
            onFailure = { CompositeResult.failure(it) },
        )
    }

    /**
     * A manga is in the backup once per section it is in (history, favourites, bookmarks): written the first time
     * only, as the copies are the same.
     */
    private suspend fun MangaDatabase.upsertManga(manga: MangaBackup, restored: RestoredManga) {
        if (restored.contains(manga.id)) {
            return
        }
        val tags = manga.tags.map { it.toEntity() }
        getTagsDao().upsert(tags)
        getMangaDao().upsert(manga.toEntity(), tags)
        restored.pending.add(manga.id)
    }

    /**
     * Writes the items in transactions of [RESTORE_BATCH_SIZE]. One per item made a restore take minutes: every
     * commit is a write to storage, and every one also had the lists open in the app queried again.
     *
     * An item that fails is skipped and counted as before, the rest of its batch kept. If a whole batch cannot be
     * committed, its items are written again one by one, so only the bad ones are lost.
     */
    private suspend inline fun <T> Sequence<T>.restoreToDb(
        restored: RestoredManga,
        crossinline block: suspend MangaDatabase.(T) -> Unit,
    ): CompositeResult {
        var result = CompositeResult.EMPTY
        for (batch in chunked(RESTORE_BATCH_SIZE)) {
            val batchResult = runCatchingCancellable {
                database.withTransaction {
                    batch.fold(CompositeResult.EMPTY) { acc, item ->
                        acc + runCatchingCancellable { database.block(item) }
                    }
                }
            }
            result += batchResult.fold(
                onSuccess = { committed ->
                    restored.commit()
                    committed
                },
                onFailure = {
                    restored.rollback()
                    batch.fold(CompositeResult.EMPTY) { acc, item ->
                        val itemResult = runCatchingCancellable {
                            database.withTransaction { database.block(item) }
                        }
                        if (itemResult.isSuccess) restored.commit() else restored.rollback()
                        acc + itemResult
                    }
                },
            )
        }
        return result
    }

    /** Ids of the manga written by this restore: committed ones, and those of the transaction under way. */
    private class RestoredManga {

        private val committed = HashSet<Long>()
        val pending = HashSet<Long>()

        fun contains(id: Long) = id in committed || id in pending

        fun commit() {
            committed.addAll(pending)
            pending.clear()
        }

        /** Rolled back: those were not written after all. */
        fun rollback() = pending.clear()
    }

    private suspend inline fun <T> Sequence<T>.restoreWithoutTransaction(crossinline block: suspend (T) -> Unit): CompositeResult {
        return fold(CompositeResult.EMPTY) { result, item ->
            result + runCatchingCancellable {
                block(item)
            }
        }
    }
}
