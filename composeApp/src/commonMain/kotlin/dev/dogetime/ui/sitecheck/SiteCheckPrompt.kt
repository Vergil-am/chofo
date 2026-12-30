package dev.dogetime.ui.sitecheck

import dev.dogetime.core.canOpenWebViewsUnasked
import dev.dogetime.plugins.BlockedSite
import dev.dogetime.plugins.SiteCheckAnswer
import dev.dogetime.plugins.SiteCheckPrompter
import dev.dogetime.plugins.SiteChecks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Opens sites' checks in web views: out of sight for the plugins that meet them ([BackgroundSiteChecks]), as
 * many let a browser through by themselves, and on screen when the user asks for one ([SiteCheckScreen]).
 */
class SiteCheckPrompt(
    private val canTryUnseen: () -> Boolean = ::canOpenWebViewsUnasked,
    private val unseenMs: Long = 12_000,
) : SiteCheckPrompter {
    class Request(val url: String) {
        internal val answer = CompletableDeferred<SiteCheckAnswer>()

        fun answer(value: SiteCheckAnswer) {
            answer.complete(value)
        }
    }

    private val _current = MutableStateFlow<Request?>(null)

    /** The check the user is doing, if any. */
    val current: StateFlow<Request?> = _current.asStateFlow()

    private val _unseen = MutableStateFlow<List<Request>>(emptyList())

    /** The checks being tried out of sight. */
    val unseen: StateFlow<List<Request>> = _unseen.asStateFlow()

    /** Each is a whole web page: only a few at once. */
    private val slots = Semaphore(2)

    private val holds = MutableStateFlow(0)

    /** No web pages are opened out of sight until this is cancelled: a video is playing. */
    suspend fun hold(): Nothing {
        holds.update { it + 1 }
        try {
            awaitCancellation()
        } finally {
            holds.update { it - 1 }
        }
    }

    // Cancelled when the user leaves the streams list: the check goes away with it.
    override suspend fun ask(url: String): SiteCheckAnswer {
        if (!canTryUnseen()) return SiteCheckAnswer.Skipped(askAgain = true)
        return slots.withPermit { tryUnseen(Request(url)) }
    }

    private suspend fun tryUnseen(request: Request): SiteCheckAnswer = coroutineScope {
        if (holds.value > 0) return@coroutineScope SiteCheckAnswer.Skipped(askAgain = true)
        val interrupted = launch {
            holds.first { it > 0 }
            request.answer(SiteCheckAnswer.Skipped(askAgain = true))
        }
        _unseen.update { it + request }
        try {
            withTimeoutOrNull(unseenMs) { request.answer.await() } ?: SiteCheckAnswer.Skipped()
        } finally {
            _unseen.update { it - request }
            interrupted.cancel()
        }
    }

    /** Shows the check at [url] for the user to pass. */
    suspend fun show(url: String): SiteCheckAnswer {
        val request = Request(url)
        if (!_current.compareAndSet(null, request)) return SiteCheckAnswer.Skipped(askAgain = true)
        return try {
            request.answer.await()
        } finally {
            _current.compareAndSet(request, null)
        }
    }
}

/** The sites with checks, for the screens that let the user unlock them. */
class SiteAccess(private val checks: SiteChecks, private val prompt: SiteCheckPrompt) {
    val blocked: Flow<List<BlockedSite>> get() = checks.blocked
    val unlocked: Flow<Set<String>> get() = checks.unlocked

    /** Lets the user do [site]'s check. Returns whether they passed. */
    suspend fun unlock(site: BlockedSite): Boolean {
        val answer = prompt.show(site.url) as? SiteCheckAnswer.Passed ?: return false
        checks.accept(site.url, answer.clearance)
        return true
    }

    /** See [SiteCheckPrompt.hold]. */
    suspend fun hold(): Nothing = prompt.hold()
}
