package dev.dogetime.core

actual fun updateFile(): UpdateFile {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return UpdateFile(
        when {
            "win" in os && "darwin" !in os -> ".msi"
            "mac" in os || "darwin" in os -> ".dmg"
            else -> ".AppImage"
        },
    )
}
