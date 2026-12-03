package org.koitharu.kotatsu.tracker.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koitharu.kotatsu.core.util.ext.isContentNotFound
import org.koitharu.kotatsu.core.util.ext.isSourceUnreachable
import org.koitharu.kotatsu.core.util.ext.isUserActionRequired
import org.koitharu.kotatsu.parsers.model.MangaSource
import org.koitharu.kotatsu.tracker.domain.model.MangaUpdates

/**
 * Which sources are broken, over one run of the feed: so the manga of a source that does not answer are skipped,
 * rather than each waiting for the connection to time out (up to a minute) only to fail like the first.
 *
 * A source becomes broken when it can not be reached at all (no such host, refused, timed out, TLS failure), or
 * when [FAILURES_TO_BREAK] of its manga in a row fail otherwise. A manga gone from the source (not found) does not
 * count, nor does a captcha or a sign-in to do in the browser: the source works, once that is done.
 *
 * A source already broken from an earlier run is tried with its first manga of this run, the others waiting for
 * it: working again, it is no longer broken and all its manga are checked; still failing, they are skipped.
 *
 * Safe to use from the parallel checks of the run.
 */
class SourceHealth(
	initiallyBroken: Set<String>,
	private val isNetworkAvailable: () -> Boolean,
) {

	private val mutex = Mutex()
	private val broken = HashSet(initiallyBroken)
	private val newlyBroken = HashSet<String>()
	private val failuresInARow = HashMap<String, Int>()
	private val probes = HashMap<String, CompletableDeferred<Boolean>>()
	private val checked = HashSet<String>()

	/**
	 * Whether to skip a manga of [source] without trying it. For a source broken in an earlier run, the first
	 * caller gets false and is the one to try it; the others wait for how that went. Call before taking a slot of
	 * the run, so waiting does not hold one.
	 */
	suspend fun shouldSkip(source: MangaSource): Boolean {
		val probe = mutex.withLock {
			if (source.name !in broken) {
				return false
			}
			val existing = probes[source.name]
			if (existing == null) {
				probes[source.name] = CompletableDeferred()
				return false // this one tries it
			}
			existing
		}
		val isWorking = probe.await()
		return !isWorking
	}

	/** How the check of a manga of [source] went; [shouldSkip] decided by it for the rest. */
	suspend fun report(source: MangaSource, updates: MangaUpdates): Unit = mutex.withLock {
		val name = source.name
		checked += name
		val probe = probes[name]?.takeUnless { it.isCompleted }
		when {
			updates is MangaUpdates.Success -> {
				failuresInARow.remove(name)
				broken -= name
				newlyBroken -= name
				probe?.complete(true)
			}

			updates is MangaUpdates.Failure && !updates.error.isSourceFailure() -> {
				// Not the source's doing (a captcha to solve, that manga gone from it, the device offline): either way
				probe?.complete(true)
			}

			else -> {
				val failures = (failuresInARow[name] ?: 0) + 1
				failuresInARow[name] = failures
				val error = (updates as? MangaUpdates.Failure)?.error
				if (name in broken || error?.isSourceUnreachable() == true || failures >= FAILURES_TO_BREAK) {
					if (broken.add(name)) {
						newlyBroken += name
					}
				}
				probe?.complete(name !in broken)
			}
		}
	}

	/**
	 * The sources broken after this run, to keep; or null to keep the earlier ones: when most of the sources tried
	 * this run failed for the first time, the connection of the device is the likelier cause than all of them.
	 */
	suspend fun result(): Set<String>? = mutex.withLock {
		// Anything still waiting would wait forever otherwise: the run is over
		probes.values.forEach { it.complete(false) }
		if (checked.size >= MIN_SOURCES_FOR_SANITY && newlyBroken.size * 2 > checked.size) {
			null
		} else {
			broken.toSet()
		}
	}

	private fun Throwable?.isSourceFailure(): Boolean = when {
		this == null -> true
		isUserActionRequired() || isContentNotFound() -> false
		!isNetworkAvailable() -> false
		else -> true
	}

	private companion object {

		const val FAILURES_TO_BREAK = 2
		const val MIN_SOURCES_FOR_SANITY = 4
	}
}
