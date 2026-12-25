package dev.dogetime.data.plugins

/**
 * Plugin repositories (Nuvio plugins and Hayase extensions) added on the first launch, like the
 * built-in stream add-ons. Removable in Settings → Plugins, and put back with "Restore the
 * built-in repositories".
 */
val DefaultPluginRepositories = listOf(
    // Chofo plugins: our own, mostly Arabic subs and dubs
    CHOFO,
    // Eclipsia
    "https://codeberg.org/api/v1/repos/eclipsia/nuvio-plugin/raw/manifest.json",
    // CENSORED's Repo
    "https://codeberg.org/CENSORED/Nuvio-Plugin/raw/branch/main/manifest.json",
    // Asura Synthesis
    "https://raw.githubusercontent.com/PirateZoro9/asura-providers/refs/heads/main/manifest.json",
    // Michat88 Repo
    "https://raw.githubusercontent.com/michat88/nuvio-providers/refs/heads/main/manifest.json",
    // anitorrent: Hayase extensions (Nyaa, AnimeTosho, SeaDex, SubsPlease…), anime torrents
    ANITORRENT,
)

/** The defaults that came after the first version: existing installs get these once. */
val LaterDefaultPluginRepositories = listOf(CHOFO, ANITORRENT)

private const val CHOFO = "https://raw.githubusercontent.com/Vergil-am/chofo-plugins/main/dist/manifest.json"
private const val ANITORRENT = "https://raw.githubusercontent.com/anh9000/anitorrent/main/hayase/index.json"
