import java.util.Properties

plugins {
    id("com.android.application")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val releaseKeystoreFile = rootProject.file(
    keystoreProps.getProperty("storeFile") ?: "km-calwidget-release.jks"
)
val storePass = System.getenv("CALWIDGET_STORE_PASS") ?: keystoreProps.getProperty("storePassword")
val aliasName = System.getenv("CALWIDGET_KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias") ?: "calwidget"
val keyPass = System.getenv("CALWIDGET_KEY_PASS") ?: keystoreProps.getProperty("keyPassword")
val hasReleaseKeystore = releaseKeystoreFile.exists() && !storePass.isNullOrBlank() && !keyPass.isNullOrBlank()

android {
    namespace = "io.github.kamaje122.calwidget"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.kamaje122.calwidget"
        minSdk = 31
        targetSdk = 36
        versionCode = 76
        versionName = "3.39.2"
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = storePass
                keyAlias = aliasName
                keyPassword = keyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            if (hasReleaseKeystore) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // Google Identity Services AuthorizationClient for 1-tap direct Google Calendar REST API v3 OAuth
    implementation("com.google.android.gms:play-services-auth:21.5.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
