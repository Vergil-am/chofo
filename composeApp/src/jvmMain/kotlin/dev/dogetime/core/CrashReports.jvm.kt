package dev.dogetime.core

import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.SentryLongDate
import io.sentry.SentryOptions
import io.sentry.SpanStatus
import io.sentry.TransactionContext
import io.sentry.TransactionOptions
import io.sentry.protocol.Geo
import io.sentry.protocol.SentryTransaction
import io.sentry.protocol.User
import java.io.File
import java.util.Properties
import kotlin.random.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

actual object CrashReports {
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SENT = "sent."
    private const val DAY_MS = 86_400_000L
    private const val SPEED_SAMPLE_RATE = 0.1

    /** Sentry's own notes that say nothing about what is watched; any other kind is dropped. */
    private val SAFE_BREADCRUMBS = setOf("step", "app.lifecycle", "ui.lifecycle", "device.event", "network.event")

    // A small file rather than the database: it must be readable before anything else starts.
    private var file: File? = null
    private val saved = Properties()
    private var startSentry: (() -> Unit)? = null
    private val _enabled = MutableStateFlow(true)

    actual val isAvailable: Boolean get() = startSentry != null
    actual val enabled: StateFlow<Boolean> = _enabled

    /** Whether this session's durations are sent. */
    private val speedSampled = Random.nextDouble() < SPEED_SAMPLE_RATE

    /**
     * Starts reporting, unless it's turned off or [dsn] is blank. Call it first thing in the app.
     * [init] is the platform's `Sentry.init`; it must apply the configuration it's given.
     */
    fun start(dsn: String, folder: File, isRelease: Boolean, init: ((SentryOptions) -> Unit) -> Unit) {
        if (dsn.isBlank() || startSentry != null) return
        file = File(folder, "crash-reports.properties").also { file ->
            runCatching { if (file.isFile) file.inputStream().use(saved::load) }
        }
        _enabled.value = saved.getProperty(KEY_ENABLED) != "false"
        startSentry = { init { configure(it, dsn, isRelease) } }
        // Reporting problems must never be a problem of its own.
        if (_enabled.value) runCatching { startSentry?.invoke() }.onFailure { println("Crash reports didn't start: $it") }
    }

    private fun configure(options: SentryOptions, dsn: String, isRelease: Boolean) {
        options.dsn = dsn
        options.environment = if (isRelease) "production" else "development"
        options.isSendDefaultPii = false
        options.isAttachServerName = false // the computer's name
        options.addInAppInclude("dev.dogetime")
        options.tracesSampler = SentryOptions.TracesSamplerCallback { if (!isRelease || speedSampled) 1.0 else 0.0 }
        options.beforeSend = SentryOptions.BeforeSendCallback { event, _ -> clean(event) }
        options.beforeSendTransaction = SentryOptions.BeforeSendTransactionCallback { transaction, _ -> clean(transaction) }
        options.beforeBreadcrumb = SentryOptions.BeforeBreadcrumbCallback { breadcrumb, _ ->
            breadcrumb.takeIf { it.category in SAFE_BREADCRUMBS }
        }
    }

    internal fun clean(event: SentryEvent): SentryEvent {
        event.message?.let { message ->
            message.message = message.message?.withoutPrivateText()
            message.formatted = message.formatted?.withoutPrivateText()
            message.params = null
        }
        event.exceptions?.forEach { it.value = it.value?.withoutPrivateText() }
        event.request = null
        event.contexts.device?.name = null
        event.user = event.user.withoutPlace()
        return event
    }

    /** Sentry works out a city from the connection's address unless a place is already given. */
    private fun User?.withoutPlace(): User = (this ?: User()).also { it.geo = Geo().apply { region = "not collected" } }

    private fun clean(transaction: SentryTransaction): SentryTransaction {
        transaction.request = null
        transaction.contexts.device?.name = null
        transaction.user = transaction.user.withoutPlace()
        transaction.spans.forEach { span -> span.data?.keys?.filter { "url" in it || "http" in it }?.forEach { span.data?.remove(it) } }
        return transaction
    }

    actual fun setEnabled(enabled: Boolean) {
        if (_enabled.value == enabled) return
        _enabled.value = enabled
        save(KEY_ENABLED, enabled.toString())
        if (enabled) runCatching { startSentry?.invoke() } else Sentry.close()
    }

    actual fun recordError(error: Throwable, area: String, kind: String?, oncePerDay: Boolean) {
        if (!Sentry.isEnabled()) return
        val message = error.message?.withoutPrivateText().orEmpty()
        if (oncePerDay && !firstToday("$area/$kind/${message.hashCode()}")) return
        Sentry.captureException(error) { scope ->
            scope.level = SentryLevel.WARNING
            scope.setTag("area", area)
            kind?.let { scope.setTag("kind", it) }
            scope.fingerprint = listOfNotNull(area, kind, message)
        }
    }

    actual fun recordDuration(operation: String, name: String, millis: Long, succeeded: Boolean) {
        if (!Sentry.isEnabled()) return
        val end = System.currentTimeMillis()
        val options = TransactionOptions().apply { startTimestamp = SentryLongDate((end - millis) * 1_000_000) }
        Sentry.startTransaction(TransactionContext(name, operation), options)
            .finish(if (succeeded) SpanStatus.OK else SpanStatus.INTERNAL_ERROR, SentryLongDate(end * 1_000_000))
    }

    actual fun step(name: String) {
        if (!Sentry.isEnabled()) return
        Sentry.addBreadcrumb(Breadcrumb().apply { category = "step"; message = name })
    }

    /** Whether [key] hasn't been sent today; notes that it now has. */
    @Synchronized
    private fun firstToday(key: String): Boolean {
        val today = (System.currentTimeMillis() / DAY_MS).toString()
        if (saved.getProperty(KEY_SENT + key) == today) return false
        // Only today's are worth keeping.
        saved.stringPropertyNames().filter { it.startsWith(KEY_SENT) && saved.getProperty(it) != today }.forEach(saved::remove)
        save(KEY_SENT + key, today)
        return true
    }

    @Synchronized
    private fun save(key: String, value: String) {
        saved.setProperty(key, value)
        runCatching { file?.let { file -> file.parentFile?.mkdirs(); file.outputStream().use { saved.store(it, null) } } }
    }
}
