plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.chaquo.python")
}

// ---- Release signing (environment variables only; nothing is stored in the repo) ----------------
// Required together when building a signed release (assembleRelease / bundleRelease):
//   MATTERVIS_RELEASE_STORE_FILE, MATTERVIS_RELEASE_STORE_PASSWORD,
//   MATTERVIS_RELEASE_KEY_ALIAS,  MATTERVIS_RELEASE_KEY_PASSWORD
// The same variant is signed with whichever key the environment points at, so run assembleRelease
// (app signing key) and bundleRelease (Google upload key) as separate invocations.
val signingVars = listOf(
    "MATTERVIS_RELEASE_STORE_FILE",
    "MATTERVIS_RELEASE_STORE_PASSWORD",
    "MATTERVIS_RELEASE_KEY_ALIAS",
    "MATTERVIS_RELEASE_KEY_PASSWORD",
)
fun signingEnv(name: String): String? = System.getenv(name)?.takeIf { it.isNotEmpty() }
val missingSigningVars = signingVars.filter { signingEnv(it) == null }
val signingStoreFile = signingEnv("MATTERVIS_RELEASE_STORE_FILE")?.let { file(it) }
val releaseSigningComplete = missingSigningVars.isEmpty() && signingStoreFile?.isFile == true

android {
    namespace = "dev.mattervis.android"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.mattervis.android"
        minSdk = 24
        targetSdk = 36
        // Bump versionCode for every upload to Google Play; versionName is the user-visible string.
        versionCode = 6
        versionName = "1.0.5"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters.addAll(listOf("arm64-v8a", "x86_64"))
        }
    }

    signingConfigs {
        if (releaseSigningComplete) {
            create("release") {
                storeFile = signingStoreFile
                storePassword = signingEnv("MATTERVIS_RELEASE_STORE_PASSWORD")
                keyAlias = signingEnv("MATTERVIS_RELEASE_KEY_ALIAS")
                keyPassword = signingEnv("MATTERVIS_RELEASE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Left unset when the environment is incomplete; the guard below then fails release packaging.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// Fail safely: producing a release artifact without a complete signing setup must never silently
// yield an unsigned or debug-signed output. Debug builds and unit tests are unaffected.
val signedReleaseTasks = setOf("assembleRelease", "bundleRelease", "packageRelease", "packageReleaseBundle", "signReleaseBundle")
gradle.taskGraph.whenReady {
    if (allTasks.any { it.project == project && it.name in signedReleaseTasks } && !releaseSigningComplete) {
        val problem = if (missingSigningVars.isNotEmpty()) {
            "missing or empty environment variable(s): ${missingSigningVars.joinToString(", ")}"
        } else {
            "MATTERVIS_RELEASE_STORE_FILE does not point to an existing file"
        }
        throw GradleException(
            "Release signing is not configured ($problem). Set all of ${signingVars.joinToString(", ")}. " +
                "See README.md, 'Release builds'. Debug builds and unit tests need no secrets."
        )
    }
}

chaquopy {
    defaultConfig {
        version = "3.13"
        // Python used at build time to run pip; Chaquopy 17 requires the same major.minor as `version`.
        // MATTERVIS_BUILD_PYTHON may be an executable path/name; otherwise fall back to a portable default.
        val configuredPython = System.getenv("MATTERVIS_BUILD_PYTHON")?.takeIf { it.isNotBlank() }
        if (configuredPython != null) {
            buildPython(configuredPython)
        } else if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
            buildPython("py", "-3.13")
        } else {
            buildPython("python3.13")
        }
        pip {
            // --no-deps keeps matplotlib, ASE and SciPy out of the APK; every needed package is pinned in requirements.txt.
            options("--no-deps")
            // Passed explicitly so every ABI's pip install sees it (the per-ABI install did not honor the
            // --extra-index-url line in requirements.txt, so chaquopy-openblas==0.3.33 was not found for x86_64).
            options("--extra-index-url", "https://chaquo.com/pypi-upstream/")
            // numpy has no PyPI Android wheel; pip resolves numpy==1.26.2 (cp313, android_24) for arm64-v8a and
            // x86_64 from Chaquopy's package repository automatically. Extra local wheels are opt-in:
            System.getenv("MATTERVIS_WHEELS_DIR")?.takeIf { it.isNotBlank() }?.let { options("--find-links", it) }
            install("-r", "../requirements.txt")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.6.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.6.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    testImplementation("junit:junit:4.13.2")
    // Android's org.json is a stub in local unit tests; use the real implementation there.
    testImplementation("org.json:json:20231013")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}
