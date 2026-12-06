plugins {
    id("com.android.application")
    // AGP 9: Kotlin is built in — do not apply kotlin-android (it errors out)
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.parcelize")
    // core/net serializes with kotlinx.serialization; the compiler plugin generates serializers.
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.mikepenz.aboutlibraries.plugin")
}

fun loadConfig(): HashMap<String, String> {
    // Nothing credential-shaped lives in the repository or the build tree. Device-code login is
    // opt-in through environment variables on the machine that builds; a client secret is never
    // read or compiled into the APK, because anything shipped can be extracted.
    return hashMapOf(
        "GITHUB_CLIENT_ID" to (System.getenv("GITHUB_CLIENT_ID") ?: ""),
        "OAUTH_REDIRECT_URL" to (System.getenv("OAUTH_REDIRECT_URL") ?: "gitrehub://login"),
    )
}

val config = loadConfig()

// Local smoke run against a mock API (never set in a published build): point every request at the
// given base URL and allow cleartext HTTP so the release build can be exercised on an emulator.
val mockApi = (project.findProperty("gitrehub.mockApi") as String?)?.takeIf { it.isNotBlank() }

val storeBuild = (project.findProperty("gitrehub.store") as String?) == "external"

// The release key is not in the repo, so only attach the signing config when the key is present.
val releaseKeystore = rootProject.file("app/release-keystore.jks")

android {
    namespace = "io.github.busybin.gitrehub"
    // SDK versions come from the baseline.* keys in gradle.properties; do not hardcode.
    compileSdk = (rootProject.findProperty("baseline.compileSdk") as String).toInt()
    defaultConfig {
        applicationId = "io.github.busybin.gitrehub"
        minSdk = (rootProject.findProperty("baseline.minSdk") as String).toInt()
        // Baseline pins targetSdk to 36 while compileSdk tracks 37.
        targetSdk = (rootProject.findProperty("baseline.targetSdk") as String).toInt()
        versionCode = 8
        // Plain number, no "V" prefix, so stores and update checkers compare it directly; the release
        // tag equals the versionCode.
        versionName = "8"
        buildConfigField("String", "GITHUB_APP_ID", "\"io.github.busybin.gitrehub\"")
        // OAuth callback; your own GitHub OAuth App must whitelist it. Only needed for the
        // device-code login flow (see README) — plain token login needs no OAuth app at all.
        buildConfigField("String", "OAUTH_REDIRECT_URL", "\"${config["OAUTH_REDIRECT_URL"] ?: "gitrehub://login"}\"")
        buildConfigField("String", "GITHUB_CLIENT_ID", "\"${config["GITHUB_CLIENT_ID"]}\"")
        // Empty on purpose: GithubConfigHelper still exposes the field, but no secret is bundled.
        buildConfigField("String", "GITHUB_SECRET", "\"\"")
        buildConfigField("String", "REST_URL", "\"${mockApi ?: "https://api.github.com/"}\"")
        // False in store builds: updates are managed by the store, not by an APK we ship.
        buildConfigField("boolean", "SELF_UPDATE", (!storeBuild).toString())
        manifestPlaceholders["usesCleartextTraffic"] = if (mockApi != null) "true" else "false"
        multiDexEnabled = true
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    signingConfigs {
        // Release: the keystore is not in the repo. Passwords and alias come from the build
        // environment only; nothing credential-shaped is read from the working tree.
        create("release") {
            val keystore = releaseKeystore
            if (keystore.exists()) {
                val storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                if (storePassword.isNullOrBlank()) {
                    println("WARNING: RELEASE_STORE_PASSWORD is not set — release build cannot be signed.")
                }
                storeFile = keystore
                this.storePassword = storePassword ?: ""
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD") ?: storePassword ?: ""
                // v3 covers key rotation and is the format modern Android checks first.
                enableV3Signing = true
                keyAlias = System.getenv("RELEASE_KEY_ALIAS") ?: ""
            } else {
                println("WARNING: app/release-keystore.jks not found — release builds will be unsigned.")
            }
        }
    }
    buildTypes {
        release {
            isShrinkResources = true
            isMinifyEnabled = true
            proguardFiles(
                // AGP 9: getDefaultProguardFile only accepts the optimize variant.
                getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro"
            )
            // Unsigned when the key is absent; never fall back to the debug key.
            if (releaseKeystore.exists()) signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("debug")
            // The package keeps a .debug suffix (coexists with release, separate data), but the
            // display name and version drop "debug".
            applicationIdSuffix = ".debug"
        }
    }

    packaging {
        // A stray logo from a bundled HTML dependency; nothing in the app or its dex uses it.
        resources.excludes += "images/ant_logo_large.gif"
    }

    buildFeatures {
        buildConfig = true
        compose = true
        // viewBinding was removed with the classic UI: no layout XML left to bind.
    }

    lint {
        htmlReport = true
        xmlReport = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))

    // Offline translation (Bergamot via Foxlet). Not on Maven Central yet, so the AAR is vendored
    // in app/libs; a local AAR carries no dependency metadata, hence the explicit coroutines
    // dependency below (the SDK's suspend API needs it at compile time, not just transitively).
    // The AAR is arm64-v8a only and declares minSdk 28: FoxletTranslator checks both at runtime and
    // reports itself unavailable instead of raising the app's minSdk.
    implementation(files("libs/foxlet-v0.5.0.aar"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // The theme XML now uses framework themes only: appcompat / material / fragment / preference
    // and core-splashscreen were only there for the classic View UI and are gone.

    // core/net JSON (replaces Gson for the rewritten data layer)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")

    // okhttp3
    implementation(platform("com.squareup.okhttp3:okhttp-bom:4.9.3"))
    implementation("com.squareup.okhttp3:okhttp:4.9.3")
    implementation("com.squareup.okhttp3:logging-interceptor:4.9.3")

    // about lib (the About screen uses the Compose variant only)
    implementation("com.mikepenz:aboutlibraries-core:15.3.0")
    implementation("com.mikepenz:aboutlibraries-compose-m3:15.3.0")

    // HtmlSpanner + htmlcleaner (still used by the read-view HTML → Spannable pipeline)
    implementation("com.github.NightWhistler:HtmlSpanner:0.4")
    implementation("net.sourceforge.htmlcleaner:htmlcleaner:2.2")

    // commonmark
    implementation("com.atlassian.commonmark:commonmark:0.17.0")
    implementation("com.atlassian.commonmark:commonmark-ext-autolink:0.17.0")
    implementation("com.atlassian.commonmark:commonmark-ext-gfm-strikethrough:0.17.0")
    implementation("com.atlassian.commonmark:commonmark-ext-gfm-tables:0.17.0")
    implementation("com.atlassian.commonmark:commonmark-ext-ins:0.17.0")
    implementation("com.atlassian.commonmark:commonmark-ext-yaml-front-matter:0.17.0")

    // mmkv
    // 16KB page size: 1.2.12's prebuilt .so is only 0x1000 (4KB) aligned and cannot load on
    // 16KB-page devices (Android 15+); 1.3.17's 64-bit libs are 0x4000 aligned, with all four ABIs
    // still present (2.x dropped armeabi-v7a / x86).
    implementation("com.tencent:mmkv:1.3.17")

    // androidx javax annotation
    implementation("androidx.annotation:annotation:1.4.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.mockito:mockito-core:4.4.0")
    testImplementation("org.assertj:assertj-core:3.22.0")
    // The offline-cache tests need a real HTTP server (store online, read offline); the interceptor
    // only depends on OkHttp, so they run on the JVM.
    testImplementation("com.squareup.okhttp3:mockwebserver:4.9.3")
    androidTestImplementation("org.mockito:mockito-core:4.4.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.3")
    androidTestImplementation("androidx.test:rules:1.4.0")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.4.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.4.0")

    // leak detection
//    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.8.1")

    // Modern UI layer (Compose).
    // The BOM must match the Compose version actually resolved at runtime: an older BOM pinned
    // compile-time 1.7.5 while aboutlibraries/coil lifted the runtime to 1.12.1, and a signature
    // change (FlowRow) caused NoSuchMethodError. BOM 2026.09.00 = 1.12.1 + material3 1.4.0.
    // Before changing it, compare with: ./gradlew :app:dependencies --configuration debugRuntimeClasspath | grep compose
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.navigation:navigation-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.13.1")
    // image loading for Compose; coil-gif keeps animated GIFs in READMEs animating, coil-svg
    // decodes the shields.io badges GitHub serves through camo as image/svg+xml
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-gif:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

// Store builds ship without the in-app updater, so its install permission is removed from the
// merged manifest (a tools:node placeholder cannot be used for this).
androidComponents {
    onVariants { variant ->
        if (storeBuild) {
            variant.sources.manifests?.addStaticManifestFile("src/store/AndroidManifest.xml")
        }
    }
}
