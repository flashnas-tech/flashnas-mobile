import groovy.json.JsonSlurper
import java.security.MessageDigest

plugins { id("com.android.library") }

val repository = rootDir
val lockFile = repository.resolve("native/locks/tailcat-lock.json")
val lock = JsonSlurper().parse(lockFile) as Map<*, *>
val policy = lock["androidToolchain"] as Map<*, *>
val material = repository.resolve("native/prepared/android-arm64/tailcat")
val verifyMaterial by tasks.registering {
    inputs.file(lockFile)
    inputs.dir(material)
    doLast {
        val source = JsonSlurper().parse(material.resolve("SOURCE.json")) as Map<*, *>
        check(source["commit"] == lock["commit"] && source["abi"] == lock["abi"] && source["androidToolchain"] == policy) {
            "Android Tailcat source/toolchain differs from lock"
        }
        val target = (lock["targets"] as Map<*, *>)["android-arm64"] as Map<*, *>
        val hashes = (target["sourceFiles"] as Map<*, *>).entries.associate { it.key as String to it.value as String } +
            mapOf("libtailcat.so" to target["sha256"] as String)
        for ((name, expected) in hashes) {
            val file = material.resolve(name)
            check(file.isFile) { "Missing prepared Android Tailcat material: $name" }
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { stream ->
                val chunk = ByteArray(65536)
                while (true) { val count = stream.read(chunk); if (count < 0) break; digest.update(chunk, 0, count) }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == expected) { "Android Tailcat material differs from lock: $name" }
        }
    }
}
val noticeAssets = layout.buildDirectory.dir("generated/tailcatAssets")
val prepareNotices by tasks.registering(Sync::class) {
    dependsOn(verifyMaterial)
    from(material) { include("LICENSE", "SOURCE.json", "THIRD_PARTY/**") }
    into(noticeAssets.map { it.dir("third-party/tailcat") })
}

android {
    namespace = "com.hea.cli.tailcat"
    compileSdk = 35
    ndkVersion = policy["ndkVersion"] as String
    defaultConfig {
        minSdk = (policy["minimumApi"] as Number).toInt()
        ndk { abiFilters += policy["abi"] as String }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild.cmake.arguments += "-DTAILCAT_ROOT=${material.absolutePath}"
    }
    externalNativeBuild.cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" }
    // AGP 9 rejects Provider in sourceSets; preBuild below explicitly owns generation.
    sourceSets.getByName("main").assets.srcDir(noticeAssets.get().asFile)
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
tasks.matching { it.name == "preBuild" || it.name.startsWith("configureCMake") }.configureEach { dependsOn(prepareNotices) }
dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
