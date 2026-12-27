package dev.dogetime

import android.app.Application
import dev.dogetime.core.startCrashReports

class ChofoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startCrashReports(this)
    }
}
