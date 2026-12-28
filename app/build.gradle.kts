plugins {
    id("com.android.application")
}

val releaseKeystorePath = System.getenv("FIRMAMENT_KEYSTORE")
val releaseKeystorePassword = System.getenv("FIRMAMENT_KEYSTORE_PASSWORD")
val releaseKeyAlias = System.getenv("FIRMAMENT_KEY_ALIAS")
val releaseKeyPassword = System.getenv("FIRMAMENT_KEY_PASSWORD")
val hasProductionSigning = listOf(
    releaseKeystorePath, releaseKeystorePassword, releaseKeyAlias, releaseKeyPassword
).all { !it.isNullOrBlank() }

android {
    namespace = "com.firmament.browser"
    compileSdk {
        version = release(37) { minorApiLevel = 2 } // GeckoView 161 needs API 37.2
    }
    defaultConfig {
        applicationId = "com.firmament.browser"
        minSdk = 26
        targetSdk = 36   // Google Play requires 36 for new apps and updates from Aug 31, 2026
        versionCode = 329
        versionName = "0.55.187"
        // Modern phones are arm64. Dropping other CPU types cuts GeckoView's size by ~3/4.
        ndk { abiFilters += listOf("arm64-v8a") }
        // "Buy me a coffee" links (gradle.properties); blank both to hide the feature.
        buildConfigField("String", "SUPPORT_PAYPAL", "\"${project.findProperty("SUPPORT_PAYPAL") ?: ""}\"")
        buildConfigField("String", "SUPPORT_VENMO", "\"${project.findProperty("SUPPORT_VENMO") ?: ""}\"")
    }
    buildFeatures { buildConfig = true }
    // The committed test key is for debug builds only. Release builds remain unsigned
    // unless every production signing secret is supplied (F-Droid signs independently).
    signingConfigs {
        create("debugTest") {
            storeFile = rootProject.file("signing/firmament-test.jks")
            storePassword = "firmament-test"
            keyAlias = "firmament"
            keyPassword = "firmament-test"
        }
        if (hasProductionSigning) {
            create("firmamentRelease") {
                storeFile = file(releaseKeystorePath!!)
                storePassword = releaseKeystorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("debugTest") }
        release {
            isMinifyEnabled = false
            if (hasProductionSigning) signingConfig = signingConfigs.getByName("firmamentRelease")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Keep bundled JS/HTML uncompressed for fast loading
    androidResources { noCompress += listOf("js", "json", "html", "css") }
    packaging {
        jniLibs { useLegacyPackaging = true }
        resources { excludes += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "plugin.properties", "about.html") }
    } // native PHP/MariaDB binaries must be extracted to run
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.webkit:webkit:1.12.1")   // Profiles, document-start scripts, UA client hints
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0") // pull down to reload
    implementation("androidx.documentfile:documentfile:1.0.1")  // import whole folders  // Custom Tabs hand-off to installed browsers
    implementation("com.squareup.okhttp3:okhttp:4.12.0") // Claude connector relay WebSocket
    implementation("commons-net:commons-net:3.11.1")      // FTP / FTPS deploy
    implementation("com.github.mwiede:jsch:0.2.20")        // SFTP deploy
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.72")  // Share nearby: this phone's own HTTPS certificate (same BouncyCastle as JGit's)
    implementation("com.sun.mail:android-mail:1.6.7")       // Email: IMAP, SMTP and MIME
    implementation("com.sun.mail:android-activation:1.6.7")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")  // background checks for new email          // media-style notification for background playback
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")   // read PDF text (Claude connector read_document)
    implementation("com.google.zxing:core:3.5.3")         // QR codes for "Share page"
    implementation("org.eclipse.jgit:org.eclipse.jgit:5.13.3.202401111512-r") // Git (5.13 = Java 8, runs on Android 8+)
    // GeckoView (Firefox engine). Bump to the newest release regularly for security fixes.
    implementation("org.mozilla.geckoview:geckoview:161.0.20261118180411")
    // GPL-3.0 Android yt-dlp wrapper; FFmpeg is deferred until its ARM64 runtime is verified.
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
}
