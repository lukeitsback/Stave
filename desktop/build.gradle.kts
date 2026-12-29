import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Pin the JVM toolchain so the build is reproducible across machines.
// JavaFX deps below are Windows-only (:win), so this desktop build is Windows-only by design.
kotlin {
    jvmToolchain(21)
}



dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)

    // ViewModel + lifecycle for desktop Compose (provides viewModel() + ViewModelProvider)
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel:2.8.4")

    // Async Coroutines Swing dispatcher for Desktop UI
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.9.0")

    // Network & HTTP Client for Deezer REST API
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.11.0")
    implementation("org.json:json:20240303")

    // Audio Playback Engine for MP3, AAC/M4A, and Ogg Audio Streams on PC
    implementation("com.googlecode.soundlibs:mp3spi:1.9.5.4")
    implementation("com.googlecode.soundlibs:tritonus-share:0.3.7.4")
    implementation("com.tianscar.javasound:jaad:0.9.4")
    implementation("com.googlecode.soundlibs:jorbis:0.0.17.4")
    implementation("org.openjfx:javafx-media:21.0.7:win")
    implementation("org.openjfx:javafx-base:21.0.7:win")
    implementation("org.openjfx:javafx-graphics:21.0.7:win")

    // Global Media Keys Hook for System Integration
    implementation("com.github.kwhat:jnativehook:2.2.2")

    // ID3 & FLAC Metadata extraction
    implementation("net.jthink:jaudiotagger:3.0.1")
}

compose.desktop {
    application {
        mainClass = "com.example.spotifyclone.desktop.MainKt"

        nativeDistributions {
            // Windows-only: JavaFX deps use the :win classifier, so Mac/Linux packaging is not
            // supported by this build. Declaring only Windows targets keeps the output honest.
            targetFormats(TargetFormat.Msi, TargetFormat.Exe)
            packageName = "Sonora"
            packageVersion = "1.1.0"
            description = "Sonora Neomorphic Desktop Music Player"
            copyright = "© 2026 Sonora"
            vendor = "Sonora Team"

            windows {
                menuGroup = "Sonora"
                upgradeUuid = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
            }
        }
    }
}
