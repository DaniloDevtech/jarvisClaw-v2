import java.io.File
import java.net.URI
import java.util.Properties
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Needle 3 on-device engine (Apache-2.0, https://huggingface.co/Cactus-Compute/needle3).
val needleRevision = "b274efcb211a9eef48c9a88da4b43bd569696a39"
val needleEngines = mapOf(
    "arm64-v8a" to ("android-arm64" to "5e0a5daaadca1fbe1c518110bee6bbb1cc97a5e53a16a1e964d0af0186eac60a"),
    "armeabi-v7a" to ("android-armv7" to "40e8dcf4440281fc248302c25f0ddc87fcc9d52a210a216f06f2aad3de42c86c"),
)
val needleDir = layout.buildDirectory.dir("needle")

tasks.register("downloadNeedleEngine") {
    description = "Downloads and verifies the prebuilt Needle 3 static engines."
    outputs.dir(needleDir)
    doLast {
        needleEngines.forEach { (abi, source) ->
            val (platform, sha256) = source
            val target = needleDir.get().file("$abi/libneedle.a").asFile
            fun digest() = MessageDigest.getInstance("SHA-256")
                .digest(target.readBytes())
                .joinToString("") { "%02x".format(it) }
            if (target.isFile && digest() == sha256) return@forEach
            target.parentFile.mkdirs()
            val url = "https://huggingface.co/Cactus-Compute/needle3/resolve/$needleRevision/$platform/libneedle.a"
            logger.lifecycle("Downloading Needle engine for $abi")
            URI(url).toURL().openStream().use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            check(digest() == sha256) { "Needle engine checksum mismatch for $abi" }
        }
    }
}

// llama.cpp prebuilt server for arm64-v8a — Snapdragon build carries CPU + OpenCL + Hexagon.
val llamaTag = "b13492"
val llamaTarball = "llama-$llamaTag-bin-android-arm64-snapdragon.tar.gz"
val llamaSha256 = "07f6717379ef0c4827f235a51c11a0ebada6443fc216fb0c30f89fb16db48702"
val llamaDir = layout.buildDirectory.dir("llama-server")

fun sha256Of(file: File): String = MessageDigest.getInstance("SHA-256")
    .digest(file.readBytes())
    .joinToString("") { "%02x".format(it) }

tasks.register("downloadLlamaServer") {
    description = "Downloads and extracts the prebuilt llama.cpp Android arm64 Snapdragon server."
    outputs.dir(llamaDir)
    doLast {
        val target = llamaDir.get().asFile.apply { mkdirs() }
        val archive = File(target, llamaTarball)
        if (!archive.isFile || (llamaSha256 != "SKIP" && sha256Of(archive) != llamaSha256)) {
            val url = "https://github.com/ggml-org/llama.cpp/releases/download/$llamaTag/$llamaTarball"
            logger.lifecycle("Downloading $url")
            URI(url).toURL().openStream().use { input ->
                archive.outputStream().use { input.copyTo(it) }
            }
            if (llamaSha256 != "SKIP") check(sha256Of(archive) == llamaSha256) { "llama tarball checksum mismatch" }
        }
        val extract = File(target, "extract").apply { deleteRecursively(); mkdirs() }
        copy {
            from(tarTree(archive))
            into(extract)
        }
        val outDir = File(projectDir, "src/main/jniLibs/arm64-v8a").apply { mkdirs() }
        val server = extract.walkTopDown().firstOrNull { it.isFile && it.name == "llama-server" }
            ?: error("llama-server not found in tarball")
        server.copyTo(File(outDir, "libllama-server.so"), overwrite = true)
        extract.walkTopDown().filter { it.isFile && it.name.endsWith(".so") }.forEach { lib ->
            val dest = File(outDir, if (lib.name.startsWith("lib")) lib.name else "lib${lib.name}")
            lib.copyTo(dest, overwrite = true)
        }
        logger.lifecycle("llama-server staged in $outDir")
    }
}

val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}

fun versionCodeOf(version: String): Int {
    val parts = version.substringBefore('-').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
    return parts.getOrElse(0) { 0 } * 10_000 + parts.getOrElse(1) { 0 } * 100 + parts.getOrElse(2) { 0 }
}

android {
    namespace = "com.farzanshibu.meowclaw"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.farzanshibu.meowclaw"
        minSdk = 26
        targetSdk = 37
        val release = (findProperty("releaseVersion") as String?)?.removePrefix("v")?.takeIf { it.isNotBlank() }
        versionName = release ?: "2.0.0"
        versionCode = release?.let(::versionCodeOf) ?: 3000

        // DISABLED: Prevents overwriting Jarvis with original MeowClaw
        buildConfigField("String", "UPDATE_URL", "\"\"")

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += "-DNEEDLE_LIB_DIR=${needleDir.get().asFile.absolutePath}"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    splits {
        abi {
            isEnable = project.hasProperty("splitAbi")
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        val ciKeystore = System.getenv("JARVIS_KEYSTORE_FILE")
            ?.let { rootProject.file(it) }
            ?.takeIf { it.isFile }
        if (ciKeystore != null) {
            // CI provides a fixed keystore so every build has the same signature.
            create("release") {
                storeFile = ciKeystore
                storeType = "PKCS12"
                storePassword = System.getenv("JARVIS_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("JARVIS_KEY_ALIAS")
                keyPassword = System.getenv("JARVIS_KEY_PASSWORD")
            }
        } else if (keystoreProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Sign debug builds with the same fixed key as CI so updates install in place.
            if (System.getenv("JARVIS_KEYSTORE_FILE") != null) {
                signingConfigs.findByName("release")?.let { signingConfig = it }
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        // llama-server runs as a child process; its .so files must be real files on disk.
        jniLibs.useLegacyPackaging = true
    }
}

kotlin {
    jvmToolchain(17)
}

tasks.named("preBuild") { dependsOn("downloadNeedleEngine", "downloadLlamaServer") }
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }
    .configureEach { dependsOn("downloadNeedleEngine") }

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.markdown.m3)

    testImplementation(libs.junit)
    implementation(libs.kotlinx.coroutines.test)
}
