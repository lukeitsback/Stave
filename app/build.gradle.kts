import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

val localProperties = Properties().apply {
    val localFile = rootProject.file("local.properties")
    if (localFile.isFile) localFile.inputStream().use { stream -> load(stream) }
}
fun localOrProjectProperty(name: String): String =
    (project.findProperty(name) as? String)
        ?.takeIf { it.isNotBlank() }
        ?: localProperties.getProperty(name).orEmpty()

fun brandProperty(staveName: String, legacyName: String): String =
    localOrProjectProperty(staveName).ifBlank { localOrProjectProperty(legacyName) }

val spotifyClientId = (project.findProperty("SPOTIFY_CLIENT_ID") as? String).orEmpty()
val spotifyRedirectUri = (project.findProperty("SPOTIFY_REDIRECT_URI") as? String).orEmpty()
val tidalClientId = (project.findProperty("TIDAL_CLIENT_ID") as? String).orEmpty()
val tidalRedirectUri = (project.findProperty("TIDAL_REDIRECT_URI") as? String).orEmpty()
val staveApiKey = brandProperty("STAVE_API_KEY", "SONORA_API_KEY")
val staveRemoteBackendUrl = brandProperty("STAVE_REMOTE_BACKEND_URL", "SONORA_REMOTE_BACKEND_URL")
val staveUpdateManifestUrl = brandProperty("STAVE_UPDATE_MANIFEST_URL", "SONORA_UPDATE_MANIFEST_URL")
val staveStreamConfigUrl = brandProperty("STAVE_STREAM_CONFIG_URL", "SONORA_STREAM_CONFIG_URL")
val staveLanBackendIp = brandProperty("STAVE_LAN_BACKEND_IP", "SONORA_LAN_BACKEND_IP")
val stavePartySupabaseUrl = brandProperty("STAVE_PARTY_SUPABASE_URL", "SONORA_PARTY_SUPABASE_URL")
val stavePartySupabaseAnonKey = brandProperty("STAVE_PARTY_SUPABASE_ANON_KEY", "SONORA_PARTY_SUPABASE_ANON_KEY")
val staveReleaseStoreFile = brandProperty("STAVE_RELEASE_STORE_FILE", "SONORA_RELEASE_STORE_FILE")
val staveReleaseStorePassword = brandProperty("STAVE_RELEASE_STORE_PASSWORD", "SONORA_RELEASE_STORE_PASSWORD")
val staveReleaseKeyAlias = brandProperty("STAVE_RELEASE_KEY_ALIAS", "SONORA_RELEASE_KEY_ALIAS")
val staveReleaseKeyPassword = brandProperty("STAVE_RELEASE_KEY_PASSWORD", "SONORA_RELEASE_KEY_PASSWORD")
val staveReleaseSigningReady = listOf(
    staveReleaseStoreFile,
    staveReleaseStorePassword,
    staveReleaseKeyAlias,
    staveReleaseKeyPassword,
).all { it.isNotBlank() }

val isReleaseApkBuild = gradle.startParameter.taskNames.any {
    it.contains("assemble", ignoreCase = true) && it.contains("Release", ignoreCase = true)
}

android {
    testOptions {
        // NetworkClient's static init touches android.util.Log; JVM tests need default stubs.
        unitTests.isReturnDefaultValues = true
        unitTests.all {
            it.systemProperty(
                "stave.ffi.dll.dir",
                rootProject.file("rust/target/debug").absolutePath
            )
        }
    }

    namespace = "com.stavemusic.player"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.stavemusic.player"
        minSdk = 24
        targetSdk = 36
        versionCode = 32
        versionName = "2.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        if (!isReleaseApkBuild) {
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64", "armeabi-v7a")
            }
        }

        // Google Cast receiver Application ID.
        // Replace the placeholder with the real App ID from the Cast SDK Developer Console
        // (https://cast.google.com/publish) once registered.
        buildConfigField("String", "CAST_APP_ID", "\"PLACEHOLDER\"")
        // Public OAuth client identifier. Configure it in ~/.gradle/gradle.properties or
        // this project's gradle.properties as SPOTIFY_CLIENT_ID=your_client_id.
        buildConfigField("String", "SPOTIFY_CLIENT_ID", "\"$spotifyClientId\"")
        buildConfigField("String", "SPOTIFY_REDIRECT_URI", "\"$spotifyRedirectUri\"")
        buildConfigField("String", "TIDAL_CLIENT_ID", "\"$tidalClientId\"")
        buildConfigField("String", "TIDAL_REDIRECT_URI", "\"$tidalRedirectUri\"")
        buildConfigField("String", "STAVE_REMOTE_BACKEND_URL", "\"$staveRemoteBackendUrl\"")
        buildConfigField("String", "STAVE_UPDATE_MANIFEST_URL", "\"$staveUpdateManifestUrl\"")
        buildConfigField("String", "STAVE_STREAM_CONFIG_URL", "\"$staveStreamConfigUrl\"")
        buildConfigField("String", "STAVE_LAN_BACKEND_IP", "\"$staveLanBackendIp\"")
        buildConfigField("String", "STAVE_PARTY_SUPABASE_URL", "\"$stavePartySupabaseUrl\"")
        buildConfigField("String", "STAVE_PARTY_SUPABASE_ANON_KEY", "\"$stavePartySupabaseAnonKey\"")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("direct") {
            dimension = "distribution"
            buildConfigField("Boolean", "ENABLE_SELF_UPDATE", "true")
        }
        create("playStore") {
            dimension = "distribution"
            buildConfigField("Boolean", "ENABLE_SELF_UPDATE", "false")
        }
    }

    configurations.all {
        // Keep transitive UI dependencies deterministic. Core must stay aligned with the current
        // Compose text stack: older releases do not expose the stylus-handwriting EditorInfo API
        // used when Android opens the keyboard on a text field.
        resolutionStrategy.eachDependency {
            if (requested.group == "androidx.core" && requested.name in setOf("core", "core-ktx")) {
                useVersion("1.16.0")
            }
            if (requested.group == "androidx.appcompat") {
                useVersion("1.6.1")
            }
            if (requested.group == "com.google.android.material") {
                useVersion("1.11.0")
            }
            if (requested.group == "androidx.recyclerview") {
                useVersion("1.3.2")
            }
        }
    }

    signingConfigs {
        if (staveReleaseSigningReady) {
            create("release") {
                val resolvedStoreFile = rootProject.file(staveReleaseStoreFile).takeIf { it.isFile }
                    ?: file(staveReleaseStoreFile)
                storeFile = resolvedStoreFile
                storePassword = staveReleaseStorePassword
                keyAlias = staveReleaseKeyAlias
                keyPassword = staveReleaseKeyPassword
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("Boolean", "ENABLE_CLIENT_STREAM_RESOLVER", "true")
            // API key consentita solo in debug per eventuali test diretti verso porta locale :8000
            buildConfigField("String", "STAVE_API_KEY", "\"$staveApiKey\"")
        }
        release {
            buildConfigField("Boolean", "ENABLE_CLIENT_STREAM_RESOLVER", "true")
            // Sicurezza P0 (F-02 / AGENTS.md #1): nessun segreto backend compilato nell'APK release
            // (Caddy rimuove comunque X-API-Key dal client e la inietta internamente verso 127.0.0.1:8000).
            buildConfigField("String", "STAVE_API_KEY", "\"\"")
            if (staveReleaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            } else {
                signingConfig = signingConfigs.getByName("debug")
            }
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    if (isReleaseApkBuild) {
        splits {
            abi {
                isEnable = true
                reset()
                include("arm64-v8a", "x86_64")
                isUniversalApk = false
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

gradle.taskGraph.whenReady {
    val requestsReleaseArtifact = allTasks.any { task ->
        task.path.matches(Regex("^:app:(assemble|bundle).*Release$"))
    }
    if (requestsReleaseArtifact && !staveReleaseSigningReady) {
        throw GradleException(
            "Firma release Stave non configurata. Imposta le proprietà STAVE_RELEASE_* (o SONORA_RELEASE_*) in ~/.gradle/gradle.properties."
        )
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_stability.conf"))
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.bundles.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.coil.compose)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.reorderable)

    // Structured local library storage. SharedPreferences remains temporarily as a
    // compatibility backup while existing users are migrated on first launch.
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Media3 ExoPlayer for Real Audio Streaming & Cast (via CastPlayer bridge)
    implementation(libs.bundles.media3)

    // Google Cast SDK (sender)
    implementation(libs.play.services.cast.framework)

    // DLNA/UPnP casting (zero-cost alternative to Cast for Smart TVs/consoles/network speakers)
    implementation(libs.upnpcast)

    // Retrofit for Backend API Communication. OkHttp esplicito: prima arrivava solo
    // via transitivi (Coil/media3) con versioni non allineate tra loro.
    implementation(libs.retrofit)
    implementation(libs.retrofit.converter.gson)
    implementation(libs.okhttp)

    // Baseline Profile Installer for AOT pre-compilation
    implementation(libs.androidx.profileinstaller)

    // UniFFI / JNA bindings for stave-ffi (Rust core)
    implementation("net.java.dev.jna:jna:5.15.0@aar")

    testImplementation(libs.junit)
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("net.java.dev.jna:jna:5.15.0")

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.leakcanary.android)
}
