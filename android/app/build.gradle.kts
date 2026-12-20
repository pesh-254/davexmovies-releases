import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Supabase publishable (client-public) config — the same values the website
// ships in its own bundle. supabase.properties (gitignored) can override;
// the defaults below are the site's public fallbacks so CI builds work.
val supabaseProps = Properties().apply {
    val file = rootProject.file("supabase.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val supabaseUrl: String = supabaseProps.getProperty(
    "SUPABASE_URL", "https://yolfmuabvltijjilqwzv.supabase.co"
)
val supabaseAnonKey: String = supabaseProps.getProperty(
    "SUPABASE_ANON_KEY", "sb_publishable_qn7xLbVNW3fTgQFP9y7o9A_QMciKipr"
)
// Provider credentials stay out of source control. CI supplies these as
// repository Actions secrets; local builds may use the ignored secrets.properties.
val localSecrets = Properties().apply {
    val file = rootProject.file("secrets.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun configuredSecret(name: String): String =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: localSecrets.getProperty(name, "")
val movieBoxHmacKeyB64 = configuredSecret("MOVIEBOX_HMAC_KEY_B64")

android {
    namespace = "com.davex.movies"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.davex.movies"
        minSdk = 24
        targetSdk = 34
        versionCode = 222
        versionName = "2.1.12"

        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
        buildConfigField("String", "API_BASE_URL", "\"https://davexobitomovieapi.devs.surf/\"")
        buildConfigField("String", "SITE_BASE_URL", "\"https://freemovieboxhd.com/\"")
        buildConfigField("String", "MOVIEBOX_HMAC_KEY_B64", "\"$movieBoxHmacKeyB64\"")
    }

    // One APK per CPU family plus a universal fallback — this is the main
    // lever keeping each download under the 10 MB gate.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        // Real release signing comes from CI: the workflow decodes the
        // KEYSTORE_B64 secret to keystore.jks in the app module and passes
        // KEYSTORE_PASSWORD. Without them (local dev), the release build
        // type falls back to debug signing so test APKs still install.
        create("releaseCi") {
            storeFile = file("keystore.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
            keyAlias = "davexmovies"
            keyPassword = System.getenv("KEYSTORE_PASSWORD") ?: ""
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (System.getenv("KEYSTORE_PASSWORD") != null && file("keystore.jks").exists()) {
                signingConfigs.getByName("releaseCi")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.datastore.preferences)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)

    // JVM unit tests (TrSigner fixed signing vectors).
    testImplementation(libs.junit)

    // Media3 — video player (Phase: player) + music MediaSession service.
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.ui)
}
