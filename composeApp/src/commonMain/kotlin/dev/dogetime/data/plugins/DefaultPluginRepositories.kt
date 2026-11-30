package dev.dogetime.data.plugins

/**
 * Nuvio plugin repositories added on the first launch, like the built-in stream add-ons. Removable
 * in Settings → Plugins, and put back with "Restore the built-in repositories".
 */
val DefaultPluginRepositories = listOf(
    // Eclipsia
    "https://codeberg.org/api/v1/repos/eclipsia/nuvio-plugin/raw/manifest.json",
    // CENSORED's Repo
    "https://codeberg.org/CENSORED/Nuvio-Plugin/raw/branch/main/manifest.json",
    // Asura Synthesis
    "https://raw.githubusercontent.com/PirateZoro9/asura-providers/refs/heads/main/manifest.json",
    // Michat88 Repo
    "https://raw.githubusercontent.com/michat88/nuvio-providers/refs/heads/main/manifest.json",
)
