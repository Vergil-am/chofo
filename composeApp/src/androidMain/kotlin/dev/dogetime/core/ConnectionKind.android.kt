package dev.dogetime.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import dev.dogetime.AndroidApp

actual fun connectionKind(): ConnectionKind = runCatching {
    val manager = connectivity()
    val mobile = manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    if (mobile) ConnectionKind.Mobile else ConnectionKind.Other
}.getOrDefault(ConnectionKind.Other)

actual fun isMeteredConnection(): Boolean = runCatching { connectivity().isActiveNetworkMetered }.getOrDefault(true)

private fun connectivity() = AndroidApp.context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
