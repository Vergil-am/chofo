// Runs Nuvio's JavaScript plugins ("providers"). Self-contained: the app reaches it through
// dev.dogetime.plugins.PluginManager, and every line outside this folder that uses it is
// marked `nuvio-plugins`, so deleting the folder and those lines removes the feature.
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
}

kotlin {
    android {
        namespace = "dev.dogetime.plugins"
        compileSdk = 37
        minSdk = 24
    }

    val iosMain = sourceSets.create("iosMain") {
        dependsOn(sourceSets.getByName("commonMain"))
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.compilations.getByName("main").defaultSourceSet.dependsOn(iosMain)
    }

    jvm("desktop")

    // The JS engine and its bridges (crypto, HTML parsing) are shared by Android and desktop.
    val jvmMain = sourceSets.create("jvmMain") {
        dependsOn(sourceSets.getByName("commonMain"))
    }
    sourceSets.getByName("androidMain").dependsOn(jvmMain)
    sourceSets.getByName("desktopMain").dependsOn(jvmMain)

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.ktor.client.core)
        }
        jvmMain.dependencies {
            implementation(libs.quickjs.kt)
            implementation(libs.jsoup)
        }
        getByName("desktopTest").dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
