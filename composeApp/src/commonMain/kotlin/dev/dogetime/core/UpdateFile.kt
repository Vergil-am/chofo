package dev.dogetime.core

/**
 * Which of a release's files installs on this device: [extension] (".apk"), and on Android the processor
 * types it runs, best first ("arm64-v8a"). Null [extension] when there's none for it.
 */
data class UpdateFile(val extension: String?, val abis: List<String> = emptyList()) {

    /** The one of [names] to download, or null when the release has none for this device. */
    fun pickFrom(names: List<String>): String? {
        val mine = names.filter { extension != null && it.endsWith(extension, ignoreCase = true) }
        if (abis.isEmpty()) return mine.firstOrNull()
        // Only the known ones: "x86" is also in the name of the x86_64 file, which it can't run.
        return abis.filter { it in ALL_ABIS }.firstNotNullOfOrNull { abi -> mine.firstOrNull { abi in it } }
            // The one for every device names no processor.
            ?: mine.firstOrNull { name -> ALL_ABIS.none { it in name } }
    }

    private companion object {
        val ALL_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64")
    }
}

expect fun updateFile(): UpdateFile
