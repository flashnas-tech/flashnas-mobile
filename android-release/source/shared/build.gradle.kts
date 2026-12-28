import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.security.MessageDigest
import java.util.Base64

// Device builds consume one prepared Go runtime. No network preparation fallback.
val tailcatRoot = rootDir.resolve("native/prepared/ios-arm64/mobile-native")
val tailcatLock = rootDir.resolve("native/locks/ios-mobile-native-lock.json")
val verifyTailcatIos by tasks.registering {
    inputs.file(tailcatLock)
    inputs.dir(tailcatRoot)
    inputs.dir(rootDir.resolve("platform-sdk/ios-sync"))
    inputs.file(rootDir.resolve("native/locks/tailcat-lock.json"))
    inputs.file(rootDir.resolve("native/locks/syncthing-lock.json"))
    inputs.files(rootDir.resolve("tools/native/ios_mobile_native.py"),
        rootDir.resolve("tools/native/prepare_tailcat.py"))
    doLast {
        val result = providers.exec {
            commandLine(rootDir.resolve(".venv/bin/python").absolutePath,
                rootDir.resolve("tools/native/ios_mobile_native.py").absolutePath)
            environment("PYTHONDONTWRITEBYTECODE", "1")
        }
        logger.lifecycle(result.standardOutput.asText.get().trim())
        result.result.get().assertNormalExitValue()
    }
}

plugins {
    alias(libs.plugins.ksp)
    id("co.touchlab.skie") version "0.10.15"
    kotlin("multiplatform")
    kotlin("plugin.serialization")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "com.hea.cli.mobile.shared"
        compileSdk = 35
        minSdk = 26
        androidResources { enable = true }
        // Room/KSP may generate Java sources; the new plugin requires explicit opt-in.
        withJava()
        withHostTest {}
        withDeviceTest {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    iosArm64 {
        compilations.getByName("main").cinterops.create("tailcat") {
            definitionFile.set(project.file("src/nativeInterop/cinterop/tailcat.def"))
            includeDirs(tailcatRoot.resolve("include"))
            extraOpts("-libraryPath", tailcatRoot.absolutePath)
        }
        binaries.all {
            linkerOpts("-framework", "CoreFoundation", "-framework", "Security", "-lresolv")
            freeCompilerArgs += "-Xoverride-konan-properties=osVersionMin.ios_arm64=16.0"
        }
    }
    iosSimulatorArm64()

    targets.withType<org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget>().configureEach {
        binaries.all { linkerOpts("-lsqlite3") }
        binaries.framework {
            baseName = "MobileShared"
            isStatic = true
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation("org.jetbrains:markdown:0.7.3")
            implementation(libs.coroutines.core)
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        iosMain.dependencies {
            implementation(libs.androidx.room)
            implementation("androidx.sqlite:sqlite:2.5.1")
            implementation("io.ktor:ktor-client-darwin:3.3.0")
            implementation("io.ktor:ktor-http-cio:3.3.0")
        }
        androidMain.dependencies {
            implementation(project(":tailcat-native"))
            implementation(libs.coroutines.android)
            implementation(libs.androidx.core)
            implementation(libs.androidx.activity)
            implementation(libs.androidx.documentfile)
            // AndroidClientApplication exposes Configuration.Provider to SDK consumers.
            api(libs.androidx.work)
            implementation(libs.androidx.room)
            implementation(libs.androidx.room.ktx)
            implementation(libs.androidx.datastore)
            implementation(libs.media3.exoplayer)
            implementation(libs.media3.hls)
            implementation(libs.media3.dash)
            implementation(libs.media3.session)
            implementation(libs.media3.okhttp)
            implementation(libs.ktor.okhttp)
            implementation(libs.zxing.core)
            // API 26–32 have no platform Ed25519 provider. Use the verifier directly.
            implementation("org.bouncycastle:bcprov-jdk18on:1.79")
            implementation("androidx.camera:camera-camera2:1.4.2")
            implementation("androidx.camera:camera-lifecycle:1.4.2")
            implementation("androidx.camera:camera-view:1.4.2")
        }
        getByName("androidDeviceTest") {
            // Keep existing test sources in place while adopting the new compilation name.
            kotlin.srcDir("src/androidInstrumentedTest/kotlin")
            dependencies {
                implementation("androidx.test:runner:1.6.2")
                implementation("androidx.test.ext:junit:1.2.1")
                implementation(kotlin("test"))
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
        }
    }
}

tasks.matching { it.name == "cinteropTailcatIosArm64" }.configureEach {
    dependsOn(verifyTailcatIos)
    inputs.file(tailcatLock)
    inputs.file(tailcatRoot.resolve("libflashnas_mobile.a"))
    inputs.file(tailcatRoot.resolve("include/tailcat.h"))
    inputs.file(tailcatRoot.resolve("include/flashnas_sync.h"))
}

dependencies {
    add("kspAndroid", libs.androidx.room.compiler)
    add("kspIosArm64", libs.androidx.room.compiler)
    add("kspIosSimulatorArm64", libs.androidx.room.compiler)
}

// AGP's annotation extractor reads KSP's generated Java sources when packaging the
// Android library. Declare the producer so this also works without prior compilation.
tasks.matching { it.name == "extractAndroidMainAnnotations" }.configureEach {
    dependsOn("kspAndroidMain")
}

// Official Android delivery must carry feedback credentials for this exact build.
// Local development and the separately generated community project can run without them.
val officialAndroid = providers.gradleProperty("ciAndroidTarget").orNull == "android-arm64"
val feedbackVersion = providers.gradleProperty("appVersionName").orElse("")
val feedbackMaterialFile = providers.environmentVariable("FLASH_CLOUD_BUILD_MATERIAL_FILE")
val feedbackSource = layout.buildDirectory.dir("generated/feedback/kotlin")
val generateFeedbackMaterial by tasks.registering {
    inputs.property("officialAndroid", officialAndroid)
    inputs.property("feedbackVersion", feedbackVersion)
    inputs.property("materialPath", feedbackMaterialFile.orElse(""))
    if (feedbackMaterialFile.isPresent) {
        inputs.file(feedbackMaterialFile)
    }
    outputs.dir(feedbackSource)
    doLast {
        val raw = feedbackMaterialFile.orNull?.let { file(it).readText() }.orEmpty()
        require(!officialAndroid || raw.isNotBlank()) { "Official Android build requires Cloud feedback material" }
        if (raw.isNotEmpty()) {
            val value = groovy.json.JsonSlurper().parseText(raw) as Map<*, *>
            if (officialAndroid) {
                require(value["platform"] == "android" && value["version"] == feedbackVersion.get()) {
                    "Official Android feedback material does not match the requested platform and version"
                }
            }
            require(value["product"] == "flashnas") { "Cloud material product mismatch" }
            require(value["platform"] in listOf("android", "ios") && value["architecture"] == "arm64") { "Invalid mobile Cloud target" }
            require((value["buildMaterial"] as? String)?.matches(Regex("[a-f0-9]{64}")) == true) { "Invalid mobile Cloud material" }
            require((value["version"] as? String)?.let { it.isNotBlank() && it.length <= 80 } == true) { "Invalid mobile Cloud version" }
            require((value["keyId"] as? String)?.isNotBlank() == true) { "Missing mobile material key" }
        }
        val escaped = groovy.json.JsonOutput.toJson(raw).replace("$", "\\$")
        val output = feedbackSource.get().file("com/hea/cli/mobile/client/EmbeddedFeedbackMaterial.kt").asFile
        output.parentFile.mkdirs()
        output.writeText("package com.hea.cli.mobile.client\ninternal const val embeddedFeedbackMaterial: String = $escaped\n")
    }
}
kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(feedbackSource)
tasks.configureEach {
    if (name.startsWith("compile") || name.startsWith("ksp")) dependsOn(generateFeedbackMaterial)
}

// Offline contact information used by both platforms.
val supportSource = layout.buildDirectory.dir("generated/support/kotlin")
val generateAppSupport by tasks.registering(Exec::class) {
    val script = rootProject.file("tools/support.py")
    val python = rootProject.file(if (System.getProperty("os.name").startsWith("Windows")) ".venv/Scripts/python.exe" else ".venv/bin/python")
    inputs.file(script)
    inputs.file(rootProject.file("resources/support.json"))
    outputs.dir(supportSource)
    commandLine(python.absolutePath, script.absolutePath,
        "--kotlin-output", supportSource.get().file("com/hea/cli/mobile/client/EmbeddedBrandSupport.kt").asFile.absolutePath)
}
kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(supportSource)
tasks.configureEach {
    if (name.startsWith("compile") || name.startsWith("ksp")) dependsOn(generateAppSupport)
}

// Public download policy is independent of the optional feedback material.
// Validate public update verification keys and permitted distribution sources.
val updatePolicySource = layout.buildDirectory.dir("generated/updatePolicy/kotlin")
val generateUpdatePolicy by tasks.registering {
    val policy = rootProject.file("resources/distribution.json")
    inputs.file(policy)
    outputs.dir(updatePolicySource)
    doLast {
        val value = run {
            val text = policy.readText()
            val json = groovy.json.JsonSlurper().parseText(text) as Map<*, *>
            require(json["productId"] == "flashnas" && json["schemaVersion"] == 1)
            require((json["manifestTimeoutMs"] as Int) in 1_000..30_000)
            val keyIds = mutableSetOf<String>()
            for (label in listOf("main", "test")) {
                val group = json[label] as Map<*, *>
                val key = group["publicKey"] as String?
                val keyId = group["keyId"] as String?
                require((key == null) == (keyId == null))
                if (key != null) {
                    val raw = Base64.getDecoder().decode(key)
                    require(raw.size == 32 && Base64.getEncoder().encodeToString(raw) == key)
                    val digest = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
                    require(digest == keyId) { "Invalid distribution key for $label" }
                    // Only the enrolled FlashNAS release key may be shared.
                    require(keyIds.add(digest) || digest == "912cd26c9329705f2a270e8bb79f3fd53295e2a057fe9ab20a579922c7dda961") {
                        "Unregistered shared distribution identity"
                    }
                }
                val allowed = if (label == "test") setOf("r2", "vps") else setOf("r2", "github")
                val ids = mutableSetOf<String>()
                for (site in (group["sources"] as List<*>)) {
                    site as Map<*, *>
                    val id = site["id"] as String
                    require(id in allowed && ids.add(id))
                    if (site["enabled"] as Boolean) require(key != null && !(site["root"] as String?).isNullOrBlank())
                }
            }
            text
        }
        val escaped = groovy.json.JsonOutput.toJson(value).replace("$", "\\$")
        val out = updatePolicySource.get().file("com/hea/cli/mobile/client/EmbeddedUpdatePolicy.kt").asFile
        out.parentFile.mkdirs()
        out.writeText("package com.hea.cli.mobile.client\ninternal const val embeddedUpdatePolicy: String = $escaped\n")
    }
}
kotlin.sourceSets.getByName("commonMain").kotlin.srcDir(updatePolicySource)
tasks.configureEach {
    if (name.startsWith("compile") || name.startsWith("ksp")) dependsOn(generateUpdatePolicy)
}
