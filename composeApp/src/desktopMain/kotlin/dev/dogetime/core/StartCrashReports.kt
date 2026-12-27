package dev.dogetime.core

import dev.dogetime.AppConfig
import dev.dogetime.Secrets
import io.sentry.Sentry
import io.sentry.protocol.User
import java.io.File
import java.util.UUID

/** Call first thing in main(). */
fun startCrashReports() {
    val folder = File(System.getProperty("user.home"), ".dogetime")
    CrashReports.start(
        dsn = Secrets.SENTRY_DSN_DESKTOP,
        folder = folder,
        // Set by the packaged app's launcher, not by `./gradlew run`.
        isRelease = System.getProperty("jpackage.app-version") != null,
    ) { configure ->
        Sentry.init { options ->
            configure(options)
            options.release = "chofo-desktop@${AppConfig.APP_VERSION}"
            // Reports that couldn't be sent are kept here for the next start.
            options.cacheDirPath = File(folder, "crash-reports").absolutePath
        }
        // A random number for this install, to count how many people an error affects.
        Sentry.setUser(User().apply { id = installId(File(folder, "install-id")) })
        Sentry.setTag("os", System.getProperty("os.name"))
        Sentry.startSession()
    }
}

/** Marks the session as ended normally. Call when the app closes. */
fun endCrashReportSession() = Sentry.endSession()

private fun installId(file: File): String =
    runCatching { file.readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        ?: UUID.randomUUID().toString().also { runCatching { file.parentFile?.mkdirs(); file.writeText(it) } }
