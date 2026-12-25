package dev.dogetime.core

/** Connections whose speeds are remembered apart. */
enum class ConnectionKind { Mobile, Other }

/** What the device is connected with now: mobile data, or anything else (Wi-Fi, cable). */
expect fun connectionKind(): ConnectionKind

/** Whether data may cost money here: mobile data, or a phone's hotspot marked as such. Unknown counts as metered on Android. */
expect fun isMeteredConnection(): Boolean
