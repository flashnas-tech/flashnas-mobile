plugins {
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
    alias(libs.plugins.ksp) apply false
    kotlin("multiplatform") version "2.4.20" apply false
    kotlin("plugin.serialization") version "2.4.20" apply false
    id("com.android.library") version "9.1.1" apply false
    id("com.android.application") version "9.1.1" apply false
    id("com.android.kotlin.multiplatform.library") version "9.1.1" apply false
}
