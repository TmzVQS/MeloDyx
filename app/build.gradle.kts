import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Signature release : lue depuis keystore.properties (jamais versionné).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Version : ./gradlew assembleRelease -PmeloVersion=1.2.3 (sinon celle de gradle.properties)
val meloVersion = (findProperty("meloVersion") as String?) ?: "1.0.0"
val meloVersionCode = meloVersion.split(".").map { it.toInt() }.let { (a, b, c) -> a * 10000 + b * 100 + c }

android {
    namespace = "app.melo"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "app.melo"
        minSdk = 26
        targetSdk = 36
        versionCode = meloVersionCode
        versionName = meloVersion
        // Dépôt GitHub public dont les releases servent de source de mises à jour
        val updateRepo = (findProperty("meloUpdateRepo") as String?).orEmpty()
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Un APK par architecture : Python + FFmpeg embarqués sont lourds.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    signingConfigs {
        if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        // Requis par youtubedl-android (binaires extraits au premier lancement)
        jniLibs { useLegacyPackaging = true }
        resources {
            excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

dependencies {
    // Tests sur l'ordinateur (réseau réel seulement avec MELO_LIVE=1)
    testImplementation("junit:junit:4.13.2")
    coreLibraryDesugaring(libs.android.desugar)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.core.ktx)
    implementation(libs.webkit)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    // Diffusion vers un Chromecast ou une enceinte compatible Google Cast
    implementation(libs.media3.cast)

    // Tests sur appareil (vérifications automatiques)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("junit:junit:4.13.2")

    implementation(libs.newpipe.extractor)
    implementation(libs.newpipe.nanojson)
    implementation(libs.okhttp)
    implementation(libs.okhttp.brotli)
    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)

    implementation(libs.youtubedl)
    implementation(libs.youtubedl.ffmpeg)

    implementation(libs.rxjava)
    implementation(libs.rxandroid)
    implementation(libs.coroutines.android)
    implementation(libs.reorderable)
    // Vérification des concerts en arrière-plan
    implementation(libs.work.runtime)
    // QR codes de jumelage avec mes autres appareils (sans services Google)
    implementation(libs.zxing.embedded)
}
