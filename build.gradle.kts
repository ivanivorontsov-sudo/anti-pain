// Top-level build file for Clone Studio.
plugins {
    id("com.android.application") version "9.3.1" apply false
    id("com.android.library") version "9.3.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}

// The vendored BlackBox module reads these shared Android SDK values.
extra["compileSdkVersion"] = 37
extra["minSdk"] = 21
