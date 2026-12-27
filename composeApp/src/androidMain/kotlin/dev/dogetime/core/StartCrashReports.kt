package dev.dogetime.core

import android.content.Context
import android.content.pm.ApplicationInfo
import dev.dogetime.Secrets
import io.sentry.android.core.SentryAndroid

/** Call from the Application, before anything else. */
fun startCrashReports(context: Context) = CrashReports.start(
    dsn = Secrets.SENTRY_DSN_ANDROID,
    folder = context.filesDir,
    isRelease = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0,
) { configure -> SentryAndroid.init(context) { configure(it) } }
