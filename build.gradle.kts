// Top-level build file for AntiPainClone.
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("com.android.library") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
}

// The vendored BlackBox module reads these shared Android SDK values.
extra["compileSdkVersion"] = 35
extra["minSdk"] = 21
