package dev.dogetime.data

import dev.dogetime.domain.TorrentOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One of the sources a merged stream list asks: its name (for errors) and how to get its streams.
 * [fetch] may hand over streams as it finds them; the list it returns then replaces those.
 * [noTimeout] exempts it from the list's time limit, for parts with a limit of their own (plugins).
 * Parts with a lower [rank] are listed first, whichever answers first.
 */
class StreamPart(
    val name: String,
    val noTimeout: Boolean = false,
    val rank: Int = 0,
    val fetch: suspend (onFound: (List<TorrentOption>) -> Unit) -> List<TorrentOption>,
)

/**
 * Asks every part at once. Each time one answers, or finds something before it's done, emits
 * everything found so far: each part's streams together, by rank and then in the order the parts first answered. A
 * part that fails, or takes longer than [timeoutMs] (when given), only keeps what it had found by
 * then; only when every part fails with nothing does the flow fail, with the first reason.
 */
fun mergedStreams(parts: List<StreamPart>, timeoutMs: Long?): Flow<List<TorrentOption>> = channelFlow {
    if (parts.isEmpty()) {
        send(emptyList())
        return@channelFlow
    }
    val lock = Mutex()
    val found = linkedMapOf<StreamPart, List<TorrentOption>>()
    val errors = mutableListOf<String>()
    fun soFar() = found.entries.sortedBy { it.key.rank }.flatMap { it.value }
    coroutineScope {
        parts.forEach { part ->
            launch {
                val early = Channel<List<TorrentOption>>(Channel.UNLIMITED)
                val showEarly = launch {
                    for (streams in early) {
                        if (streams.isEmpty()) continue
                        lock.withLock {
                            found[part] = found[part].orEmpty() + streams
                            send(soFar())
                        }
                    }
                }
                val onFound: (List<TorrentOption>) -> Unit = { early.trySend(it) }
                val result = try {
                    (if (timeoutMs == null || part.noTimeout) part.fetch(onFound) else withTimeoutOrNull(timeoutMs) { part.fetch(onFound) })
                        ?.let { Result.success(it) }
                        ?: Result.failure(Exception("${part.name} took too long to answer."))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                early.close()
                showEarly.join()
                lock.withLock {
                    val hasEarly = !found[part].isNullOrEmpty()
                    result
                        .onSuccess { if (it.isNotEmpty() || !hasEarly) found[part] = it }
                        .onFailure { if (!hasEarly) errors += it.message ?: "${part.name} failed." }
                    send(soFar())
                }
            }
        }
    }
    if (errors.size == parts.size) {
        throw Exception(if (errors.size == 1) errors.first() else "None of the ${errors.size} sources answered. ${errors.first()}")
    }
}
