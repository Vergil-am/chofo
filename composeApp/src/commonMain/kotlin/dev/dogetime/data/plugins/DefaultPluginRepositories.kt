package dev.dogetime.data.plugins

/** A plugin repository (Nuvio plugins or Hayase extensions) the app knows of, offered when it's set up. */
data class BuiltInRepository(
    val url: String,
    val name: String,
    val description: String,
    /** Finds torrents rather than direct links. */
    val hasTorrents: Boolean = false,
)

private val Chofo = BuiltInRepository(
    "https://raw.githubusercontent.com/Vergil-am/chofo-plugins/main/dist/manifest.json",
    "Chofo",
    "Made for this app. Movies, shows and anime, mostly with Arabic subtitles or dubs",
)

/** In the order they're listed and asked. */
val BuiltInRepositories = listOf(
    Chofo,
    BuiltInRepository("https://codeberg.org/api/v1/repos/eclipsia/nuvio-plugin/raw/manifest.json", "Eclipsia", "Community plugins"),
    BuiltInRepository("https://codeberg.org/CENSORED/Nuvio-Plugin/raw/branch/main/manifest.json", "CENSORED", "Community plugins"),
    BuiltInRepository("https://raw.githubusercontent.com/PirateZoro9/asura-providers/refs/heads/main/manifest.json", "Asura", "Community plugins"),
    BuiltInRepository("https://raw.githubusercontent.com/michat88/nuvio-providers/refs/heads/main/manifest.json", "Michat88", "Community plugins"),
    BuiltInRepository(
        "https://raw.githubusercontent.com/anh9000/anitorrent/main/hayase/index.json",
        "Anitorrent", "Anime torrents from Nyaa, AnimeTosho, SubsPlease and others", hasTorrents = true,
    ),
)

/** Put back with "Add all built-in repositories" in Settings → Plugins. */
val DefaultPluginRepositories = BuiltInRepositories.map { it.url }

/** The ones that are on unless the user says otherwise: only our own. */
val FirstRunPluginRepositories = listOf(Chofo.url)

/** The defaults that came after the first version: existing installs get these once. */
val LaterDefaultPluginRepositories = listOf(Chofo.url)
