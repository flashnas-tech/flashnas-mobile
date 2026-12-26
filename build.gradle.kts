plugins {
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    alias(libs.plugins.ksp) apply false
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("plugin.serialization") version "2.5.0" apply false
    id("com.android.library") version "9.5.3" apply false
    id("com.android.application") version "9.5.3" apply false
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
}
