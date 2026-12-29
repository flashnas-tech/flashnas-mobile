import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import groovy.json.JsonSlurper
import groovy.json.JsonOutput
import java.net.URI
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ciAndroidTarget = providers.gradleProperty("ciAndroidTarget").orNull
require(ciAndroidTarget == null || ciAndroidTarget == "android-arm64") {
    "Unsupported CI Android delivery target"
}

// Stable FlashNAS protocol identity shared with iOS and existing devices.
val discoveryBrandId = "flashnas"

// Build once into generated assets. Both distribution sources use the exact same package format.
abstract class PrepareMiniAppAssets : Exec() {
    @get:OutputDirectory
    abstract val assetsDirectory: DirectoryProperty
}
val embedMiniApps = providers.gradleProperty("miniAppEmbed").get().toBooleanStrict()
require(ciAndroidTarget == null || embedMiniApps) { "CI client builds must embed current mini-apps" }
val miniPages = rootProject.file("miniapps")
val embeddedMiniAssets = layout.buildDirectory.dir("generated/miniAppAssets")
val prepareMiniAppAssets = tasks.register<PrepareMiniAppAssets>("prepareMiniAppAssets") {
    assetsDirectory.set(embeddedMiniAssets)
    workingDir(miniPages)
    commandLine("yarn", "build:embedded", "--output", embeddedMiniAssets.get().asFile.absolutePath)
    inputs.files(fileTree(miniPages) { include("src/**", "scripts/**", "package.json", "yarn.lock", "catalog.json", "embedded-version.json") })
    inputs.file(miniPages.resolve("delivery.json"))
    inputs.file(rootProject.file("tools/validate_embedded_releases.py"))
    inputs.file(rootProject.file("tools/miniapp_validation.py"))
    providers.environmentVariable("MINI_EMBED_REPOSITORY").orNull?.let { inputs.dir(it); environment("MINI_EMBED_REPOSITORY", it) }
    inputs.dir(rootProject.file("resources/icons"))
    inputs.file(rootProject.file("resources/assets/runtime/motion/clips/pip-glide.json"))
    // Every CI delivery regenerates seeds; never carry a previous APK's asset output forward.
    outputs.upToDateWhen { ciAndroidTarget == null }
    inputs.property("nvrPreview", providers.environmentVariable("MINI_NVR_PREVIEW").orElse("0"))
    inputs.property("managementPreview", providers.environmentVariable("MINI_MANAGEMENT_PREVIEW").orElse("0"))
    inputs.property("miniVersion", providers.environmentVariable("MINI_VERSION").orElse("configured"))
    inputs.property("miniBuildMode", providers.environmentVariable("MINI_BUILD_MODE").orElse("debug"))
}

val updateCheckIntervalSeconds = 21600L
val versions = JsonSlurper().parse(rootProject.file("resources/versions.json")) as Map<*, *>
val mobileVersionName = providers.gradleProperty("appVersionName").orNull ?: versions["android-arm64"] as String
require(mobileVersionName.matches(Regex("(0|[1-9][0-9]*)\\.[0-9]\\.[0-9]"))) { "Version must be A.B.C; B/C must be 0-9" }
val mobileVersionParts = mobileVersionName.split('.')
val mobileVersionMajor = mobileVersionParts[0].toLongOrNull()
    ?: error("Version exceeds Android versionCode range")
require(mobileVersionMajor <= 21000000L) { "Version exceeds Android versionCode range" }
val mobileVersionCodeLong = mobileVersionMajor * 100 + mobileVersionParts[1].toInt() * 10 + mobileVersionParts[2].toInt()
require(mobileVersionCodeLong in 1L..2100000000L) { "Version exceeds Android versionCode range" }
val mobileVersionCode = mobileVersionCodeLong.toInt()
providers.gradleProperty("appVersionCode").orNull?.let {
    require(it.toIntOrNull() == mobileVersionCode) { "appVersionCode must match the public version" }
}

val discoveryServiceType = "_flashnas._tcp"
val portal = "https://flashnas.tech"
fun requireHttps(value: String) {
    val uri = URI(value)
    require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.fragment == null) { "Invalid public HTTPS URL" }
}
requireHttps(portal)
val cloudRpcUrl = providers.gradleProperty("cloudRpcUrl")
    .orElse(providers.environmentVariable("FLASH_CLOUD_RPC_URL"))
    .orElse("https://cloud.flashnas.tech/flash/api/rpc").get()
val cloudRpcUri = try { URI(cloudRpcUrl) } catch (_: Exception) {
    error("Invalid cloud RPC URL override")
}
require(cloudRpcUrl.isEmpty() || (cloudRpcUri.scheme in listOf("http", "https") && !cloudRpcUri.host.isNullOrBlank()
    && cloudRpcUri.userInfo == null && cloudRpcUri.query == null && cloudRpcUri.fragment == null
    && cloudRpcUri.port in -1..65535)) {
    "Invalid cloud RPC URL override: expected a full HTTP or HTTPS endpoint"
}
val localeManifest = JsonSlurper().parse(rootProject.file("resources/locales.json")) as Map<*, *>
val productLocaleRows = localeManifest["languages"] as List<Map<*, *>>
fun approvedContentLanguages(section: Map<*, *>): List<String> {
    val ids = productLocaleRows.map { it["id"] as String }
    val approved = if ("approvedLocales" in section) section["approvedLocales"] as List<*> else ids
    require("en" in approved && approved.distinct().size == approved.size && approved.all { it in ids }) {
        "Invalid approved document languages"
    }
    return productLocaleRows.filter { it["id"] in approved }.map { it["miniApp"] as String }
}
val guide = JsonSlurper().parse(rootProject.file("resources/guide.json")) as Map<*, *>
val guideBaseUrl = guide["baseUrl"] as? String ?: ""
if (guideBaseUrl.isNotBlank()) {
    requireHttps(guideBaseUrl)
    require(URI(guideBaseUrl).query == null) { "Invalid user guide URL" }
}
val userGuideUrl = if (guideBaseUrl.isBlank()) "" else guideBaseUrl.trimEnd('/') + "/mobile-client/"
val userGuideLanguages = if (userGuideUrl.isEmpty()) ""
    else approvedContentLanguages(guide).joinToString(",")
val legal = JsonSlurper().parse(rootProject.file("resources/legal.json")) as Map<*, *>
val privacyUrl = legal["privacyUrl"] as? String ?: error("Missing legal.privacyUrl")
val termsUrl = legal["termsUrl"] as? String ?: error("Missing legal.termsUrl")
val legalManifestUrl = legal["clientManifestUrl"] as? String ?: ""
if (legalManifestUrl.isNotEmpty()) {
    val endpoint = URI(legalManifestUrl)
    require(endpoint.scheme in listOf("http", "https") && !endpoint.host.isNullOrBlank()
        && endpoint.userInfo == null && endpoint.query == null && endpoint.fragment == null)
    require(legal["mode"] == "bundled") { "Cloud legal publication requires offline bundled documents" }
}
val legalCheckTimeoutMs = (legal["checkTimeoutMs"] as? Number)?.toLong()
if (legalManifestUrl.isNotEmpty()) require(legalCheckTimeoutMs != null && legalCheckTimeoutMs in 1..30_000)
val legalDirectory = if (legal["separateAudiences"] == true) "assets/legal/mobile-client" else "assets/legal"
val bundledLegalTexts = mutableMapOf<String, Map<String, String>>()
if (legal["mode"] == "bundled") {
    val version = legal["version"] as? String ?: error("Missing legal.version")
    require(version.matches(Regex("[A-Za-z0-9._-]+")))
    val operator = legal["operatorName"] as? String ?: error("Missing legal.operatorName")
    require(operator.isNotBlank()) { "Set the public individual operator name before building" }
    val email = legal["contactEmail"] as? String ?: error("Missing legal.contactEmail")
    for ((document, url) in mapOf("privacy" to privacyUrl, "terms" to termsUrl)) {
        require(url == "bundled://flashnas/$version/$document")
    }
    for (language in approvedContentLanguages(legal)) {
        bundledLegalTexts[language] = listOf("privacy", "terms").associateWith { document ->
            val text = rootProject.file("resources/$legalDirectory/$language/$document.txt").readText()
                .replace("{{operatorName}}", operator).replace("{{contactEmail}}", email)
            require(text.isNotBlank() && !text.contains("{{")) { "Incomplete bundled legal document" }
            text
        }
    }
} else {
    requireHttps(privacyUrl)
    requireHttps(termsUrl)
}

abstract class PrepareLegalAssets : DefaultTask() {
    @get:Input abstract val documentJson: Property<String>
    @get:OutputDirectory abstract val assetsDirectory: DirectoryProperty
    @TaskAction fun prepare() {
        val output = assetsDirectory.file("legal-documents.json").get().asFile
        output.parentFile.mkdirs()
        output.writeText(documentJson.get())
    }
}
val prepareLegalAssets = tasks.register<PrepareLegalAssets>("prepareLegalAssets") {
    documentJson.set(JsonOutput.toJson(bundledLegalTexts))
    assetsDirectory.set(layout.buildDirectory.dir("generated/legalAssets"))
}

abstract class PrepareAppResources : DefaultTask() {
    @get:InputFile abstract val iconFile: RegularFileProperty
    @get:InputFile @get:Optional abstract val connectionArtwork: RegularFileProperty
    @get:InputFile @get:Optional abstract val compactConnectionArtwork: RegularFileProperty
    @get:InputFile @get:Optional abstract val adaptiveForeground: RegularFileProperty
    @get:Input abstract val adaptiveBackground: Property<String>
    @get:Input abstract val localizedNames: MapProperty<String, String>
    @get:OutputDirectory abstract val resourceDirectory: DirectoryProperty
    @TaskAction fun prepare() {
        // This task owns this generated directory. Removed locales must not survive a rebuild.
        resourceDirectory.get().asFile.deleteRecursively()
        val output = resourceDirectory.file("drawable-nodpi/brand_app_icon.png").get().asFile
        output.parentFile.mkdirs()
        iconFile.get().asFile.copyTo(output, overwrite = true)
        if (connectionArtwork.isPresent) {
            connectionArtwork.get().asFile.copyTo(output.resolveSibling("brand_welcome.webp"))
        } else {
            // Keep a drawable ID for shared code in products that use the computer symbol.
            val alias = resourceDirectory.file("values/brand_welcome.xml").get().asFile
            alias.parentFile.mkdirs()
            alias.writeText("""<resources><item type="drawable" name="brand_welcome">@drawable/material_symbol_computer</item></resources>""")
        }
        if (compactConnectionArtwork.isPresent) {
            compactConnectionArtwork.get().asFile.copyTo(output.resolveSibling("brand_welcome_compact.png"))
        } else {
            val alias = resourceDirectory.file("values/brand_welcome_compact.xml").get().asFile
            alias.parentFile.mkdirs()
            alias.writeText("""<resources><item type="drawable" name="brand_welcome_compact">@drawable/brand_welcome</item></resources>""")
        }
        if (adaptiveForeground.isPresent) {
            val background = adaptiveBackground.get()
            require(background.matches(Regex("#[0-9a-fA-F]{6}"))) { "Invalid adaptive icon background" }
            val foreground = resourceDirectory.file("drawable-nodpi/brand_icon_foreground.png").get().asFile
            adaptiveForeground.get().asFile.copyTo(foreground, overwrite = true)
            val adaptive = resourceDirectory.file("drawable-anydpi-v26/brand_app_icon.xml").get().asFile
            adaptive.parentFile.mkdirs()
            adaptive.writeText("""<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android"><background android:drawable="@color/brand_icon_background"/><foreground android:drawable="@drawable/brand_icon_foreground"/></adaptive-icon>""")
            val colors = resourceDirectory.file("values/brand_icon.xml").get().asFile
            colors.parentFile.mkdirs()
            colors.writeText("<resources><color name=\"brand_icon_background\">$background</color></resources>\n")
        }
        for ((directory, name) in localizedNames.get()) {
            require(directory.matches(Regex("values(?:-[a-zA-Z0-9+]+)*")))
            val value = name.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("'", "\\'").replace("\"", "\\\"")
            val file = resourceDirectory.file("$directory/brand_name.xml").get().asFile
            file.parentFile.mkdirs()
            file.writeText("<resources><string name=\"app_name\">$value</string></resources>\n")
        }
    }
}
val prepareAppResources = tasks.register<PrepareAppResources>("prepareAppResources") {
    iconFile.set(rootProject.file("resources/assets/desktop/icon.png"))
    connectionArtwork.set(rootProject.file("resources/assets/mobile/android/connect.webp"))
    compactConnectionArtwork.set(rootProject.file("resources/assets/mobile/android/compact.png"))
    adaptiveForeground.set(rootProject.file("resources/assets/mobile/icon-android-foreground.png"))
    adaptiveBackground.set("#071427")
    localizedNames.set(productLocaleRows.associate { (it["android"] as String) to "FlashNAS" })
    resourceDirectory.set(layout.buildDirectory.dir("generated/brandRes"))
}

android {
    // Instrumentation compares the running WebView with the source catalog independently.
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("miniapps/src/locales"))
    sourceSets.getByName("main").assets.srcDir(rootProject.file("resources/assets/runtime"))
    namespace = "com.hea.cli.mobile.testhost"
    providers.environmentVariable("CI_MOBILE_DELIVERY_FILE").orNull?.let { value ->
        val identityFile = file(value)
        require(File(value).isAbsolute && identityFile.isFile && identityFile.name == "ci-delivery-identity.json") {
            "CI mobile delivery identity must be an existing absolute file"
        }
        require(identityFile.parentFile.listFiles()?.map { it.name } == listOf(identityFile.name)) {
            "CI delivery assets directory must contain only the public identity file"
        }
        sourceSets.getByName("main").assets.srcDir(identityFile.parentFile)
    }
    providers.environmentVariable("FLASH_SYNC_ASSETS_DIR").orNull?.let { directory ->
        require(file(directory).isDirectory) { "Syncthing license assets missing" }
        sourceSets.getByName("main").assets.srcDir(file(directory))
    }
    val signingEnvironment = mapOf(
        "keystore" to "CI_ANDROID_KEYSTORE",
        "storePassword" to "CI_ANDROID_STORE_PASSWORD",
        "keyAlias" to "CI_ANDROID_KEY_ALIAS",
        "keyPassword" to "CI_ANDROID_KEY_PASSWORD"
    )
    val signedRelease = providers.gradleProperty("ciSignedRelease").orNull == "true"
    if (signedRelease) {
        fun signingValue(key: String): String {
            val name = signingEnvironment.getValue(key)
            return providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }
                ?: error("Missing release configuration: $name")
        }
        signingConfigs.create("ciRelease") {
            storeFile = file(signingValue("keystore"))
            storePassword = signingValue("storePassword")
            keyAlias = signingValue("keyAlias")
            keyPassword = signingValue("keyPassword")
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signedRelease) signingConfig = signingConfigs.getByName("ciRelease")
        }
    }
    compileSdk = 35
    // Executable native engine is installed by Android, never copied to writable
    // app storage and executed there. CI supplies a directory containing ABI subdirs.
    providers.environmentVariable("FLASH_SYNC_JNI_DIR").orNull?.let { directory ->
        val root = file(directory)
        require(root.isDirectory) { "Syncthing native delivery directory missing" }
        sourceSets.getByName("main").jniLibs.srcDir(root)
        packaging.jniLibs.useLegacyPackaging = true
        packaging.jniLibs.keepDebugSymbols.add("**/libflashnas_syncthing.so")
    }
    buildFeatures { buildConfig = true; compose = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        if (ciAndroidTarget == "android-arm64") {
            ndk { abiFilters += "arm64-v8a" }
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["connectionScheme"] = discoveryBrandId
        manifestPlaceholders["connectionWebHost"] = URI(portal).host
        applicationId = "tech.flashnas.client"
        minSdk = 26
        targetSdk = 35
        versionCode = mobileVersionCode
        versionName = mobileVersionName
        buildConfigField("String", "DISCOVERY_BRAND_ID", JsonOutput.toJson(discoveryBrandId))
        buildConfigField("String", "DISCOVERY_SERVICE_TYPE", JsonOutput.toJson(discoveryServiceType))
        buildConfigField("String", "CLOUD_RPC_URL", JsonOutput.toJson(cloudRpcUrl))
        buildConfigField("long", "UPDATE_CHECK_INTERVAL_MS", "${updateCheckIntervalSeconds * 1000}L")
        buildConfigField("String", "USER_GUIDE_URL", JsonOutput.toJson(userGuideUrl))
        buildConfigField("String", "USER_GUIDE_LANGUAGES", JsonOutput.toJson(userGuideLanguages))
        buildConfigField("String", "LEGAL_MANIFEST_URL", JsonOutput.toJson(legalManifestUrl))
        buildConfigField("String", "LEGAL_PRODUCT_ID", JsonOutput.toJson("flashnas"))
        buildConfigField("String", "LEGAL_VERSION", JsonOutput.toJson(legal["version"] as? String ?: ""))
        buildConfigField("long", "LEGAL_TIMEOUT_MS", "${legalCheckTimeoutMs ?: 0}L")
        buildConfigField("String", "PRIVACY_URL", JsonOutput.toJson(privacyUrl))
        buildConfigField("String", "TERMS_URL", JsonOutput.toJson(termsUrl))
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(libs.androidx.room)
    androidTestImplementation(libs.media3.okhttp)
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation(project(":android-sdk"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.media3:media3-ui:1.7.1")
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core)
    implementation(libs.coroutines.android)
    implementation(libs.media3.exoplayer)
}

androidComponents {
    onVariants(selector().all()) { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(prepareLegalAssets, PrepareLegalAssets::assetsDirectory)
        variant.sources.res?.addGeneratedSourceDirectory(prepareAppResources, PrepareAppResources::resourceDirectory)
        if (embedMiniApps) variant.sources.assets?.addGeneratedSourceDirectory(prepareMiniAppAssets, PrepareMiniAppAssets::assetsDirectory)
    }
}
