import java.util.Properties

plugins { id("com.android.application") version "9.4.1" }

val keystoreProps = Properties().apply {
    listOf(rootProject.file("../keystore.properties"), rootProject.file("keystore.properties"))
        .firstOrNull { it.isFile }?.inputStream()?.use { load(it) }
}
fun signProp(prop: String, env: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() } ?: keystoreProps.getProperty(prop)?.takeIf { it.isNotBlank() }

android {
    namespace = "dev.boltdl"
    compileSdk = 35
    ndkVersion = "30.0.16248370"
    defaultConfig {
        applicationId = "dev.boltdl"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }  // CPython's Android build is per ABI
    }
    val storePath = signProp("storeFile", "BOLTDL_KEYSTORE")
    signingConfigs {
        if (storePath != null) {
            create("release") {
                storeFile = file(storePath)
                storePassword = signProp("storePassword", "BOLTDL_KEYSTORE_PASSWORD")
                keyAlias = signProp("keyAlias", "BOLTDL_KEY_ALIAS")
                keyPassword = signProp("keyPassword", "BOLTDL_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    // tools/pack.py writes these: Python, its standard library and yt-dlp.
    sourceSets.getByName("main") {
        assets.srcDir("gen/assets")
        jniLibs.srcDir("gen/jniLibs")
    }
    androidResources { noCompress += "zip" }  // already compressed
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "4.1.2" } }
}
