import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appVersionCode = 15
val appVersionName = "1.8.5"

base {
    archivesName.set("CloneStudio-$appVersionName")
}

/**
 * Release signing. The keystore and its passwords never live in the repository:
 * locally they come from `signing.properties` at the project root, and in CI from
 * ANTIPAIN_KEYSTORE* environment variables. Without either, `assembleRelease`
 * still works but produces an unsigned APK.
 */
val releaseSigningFile = rootProject.file("signing.properties")
val releaseSigningFromFile = releaseSigningFile.isFile
val releaseSigningFromEnv = !System.getenv("ANTIPAIN_KEYSTORE").isNullOrBlank()
val hasReleaseSigning = releaseSigningFromFile || releaseSigningFromEnv

android {
    namespace = "ru.ivanivorontsov.antipain"
    compileSdk = 37

    defaultConfig {
        applicationId = "ru.ivanivorontsov.antipain.realme15.v185"
        minSdk = 26
        targetSdk = 28
        versionCode = appVersionCode
        versionName = appVersionName
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                if (releaseSigningFromFile) {
                    val props = Properties().apply {
                        releaseSigningFile.inputStream().use { load(it) }
                    }
                    storeFile = rootProject.file(props.getProperty("storeFile"))
                    storePassword = props.getProperty("storePassword")
                    keyAlias = props.getProperty("keyAlias")
                    keyPassword = props.getProperty("keyPassword")
                } else {
                    storeFile = file(System.getenv("ANTIPAIN_KEYSTORE"))
                    storePassword = System.getenv("ANTIPAIN_KEYSTORE_PASSWORD")
                    keyAlias = System.getenv("ANTIPAIN_KEY_ALIAS")
                    keyPassword = System.getenv("ANTIPAIN_KEY_PASSWORD")
                }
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
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlinOptions {
        jvmTarget = "21"
    }

    buildFeatures {
        viewBinding = true
        aidl = true
        buildConfig = true
    }

    // Print full assertion messages in CI logs; the default only shows the
    // exception type and file:line, which hides which command or input failed.
    testOptions {
        unitTests.all { test ->
            test.testLogging {
                exceptionFormat =
                    org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }

    // BlackBox relies on legacy hidden Android APIs and documents targetSdk 28
    // as an engine requirement. This build is distributed by sideload only,
    // not through Google Play. Keep all other lint checks enabled.
    lint {
        disable += "ExpiredTargetSdkVersion"
    }

    // ARSCLib / apksig pull in large Java libraries. Keep the packaging simple.
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // The three BouncyCastle jars each ship this file.
            excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // BlackBox userspace virtualization engine (no root, no ADB/Shizuku).
    implementation(project(":Bcore"))
    // Android 15/16 hidden-API bootstrap; initialize before BlackBox hooks in every process.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.2")

    // Binary AndroidManifest.xml + resources.arsc read/write.
    // REAndroid ARSCLib, Apache-2.0, pure Java, works on Android.
    // https://github.com/REAndroid/ARSCLib
    implementation("io.github.reandroid:ARSCLib:1.4.0")

    // APK v1/v2/v3 signing, from AOSP apksigner.
    implementation("com.android.tools.build:apksig:8.5.2")

    // Self-signed certificate generation for the clone signing key.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    testImplementation("junit:junit:4.13.2")
}
