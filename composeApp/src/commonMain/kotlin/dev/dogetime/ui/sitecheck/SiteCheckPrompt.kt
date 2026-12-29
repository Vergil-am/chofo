package dev.dogetime.ui.sitecheck

import dev.dogetime.plugins.SiteCheckAnswer
import dev.dogetime.plugins.SiteCheckPrompter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Hands a site's check from the plugin that met it to [SiteCheckScreen], and the user's answer back. */
class SiteCheckPrompt : SiteCheckPrompter {
    class Request(val url: String) {
        internal val answer = CompletableDeferred<SiteCheckAnswer>()

        fun answer(value: SiteCheckAnswer) {
            answer.complete(value)
        }
    }

    private val _current = MutableStateFlow<Request?>(null)

    /** The check to show, if any. */
    val current: StateFlow<Request?> = _current.asStateFlow()

    // Cancelled when the user leaves the streams list: the check goes away with it.
    override suspend fun ask(url: String): SiteCheckAnswer {
        val request = Request(url)
        _current.value = request
        return try {
            request.answer.await()
        } finally {
            _current.compareAndSet(request, null)
        }
    }
}
