package dev.dogetime.data

import dev.dogetime.domain.TorrentOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One of the sources a merged stream list asks: its name (for errors) and how to get its streams.
 * [noTimeout] exempts it from the list's time limit, for parts with a limit of their own (plugins).
 */
class StreamPart(val name: String, val noTimeout: Boolean = false, val fetch: suspend () -> List<TorrentOption>)

/**
 * Asks every part at once. Each time one answers, emits everything found so far: each part's
 * streams together, in the order the parts answered. A part that fails, or takes longer than
 * [timeoutMs] (when given), is left out; only when every part fails does the flow fail, with the
 * first reason.
 */
fun mergedStreams(parts: List<StreamPart>, timeoutMs: Long?): Flow<List<TorrentOption>> = channelFlow {
    if (parts.isEmpty()) {
        send(emptyList())
        return@channelFlow
    }
    val lock = Mutex()
    val found = mutableListOf<TorrentOption>()
    val errors = mutableListOf<String>()
    coroutineScope {
        parts.forEach { part ->
            launch {
                val result = try {
                    (if (timeoutMs == null || part.noTimeout) part.fetch() else withTimeoutOrNull(timeoutMs) { part.fetch() })
                        ?.let { Result.success(it) }
                        ?: Result.failure(Exception("${part.name} took too long to answer."))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                lock.withLock {
                    result.onSuccess { found += it }.onFailure { errors += it.message ?: "${part.name} failed." }
                    send(found.toList())
                }
            }
        }
    }
    if (errors.size == parts.size) {
        throw Exception(if (errors.size == 1) errors.first() else "None of the ${errors.size} sources answered. ${errors.first()}")
    }
}
