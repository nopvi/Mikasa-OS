import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mikasaos.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mikasaos.app"
        minSdk = 28
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.2"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        aidl = true
    }

    androidResources {
        noCompress += listOf("xz")
    }

    packaging {
        resources {
            excludes += setOf("META-INF/*.kotlin_module")
        }
    }
}

val prepareBundledRootfs = tasks.register("prepareBundledRootfs") {
    val partsDir = rootProject.layout.projectDirectory.dir("rootfs").asFile
    val archiveAsset = rootProject.layout.projectDirectory
        .file("app/src/main/assets/rootfs/parrot-arm64.tar.xz").asFile
    val checksumAsset = rootProject.layout.projectDirectory
        .file("app/src/main/assets/rootfs/parrot-arm64.sha256").asFile

    inputs.dir(partsDir).withPropertyName("rootfsParts").optional()
    outputs.file(archiveAsset)

    doLast {
        val parts = partsDir
            .listFiles { file -> file.name.startsWith("parrot-arm64.tar.xz.part-") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (parts.isEmpty()) {
            if (archiveAsset.exists()) return@doLast
            throw org.gradle.api.GradleException("Missing bundled rootfs parts in rootfs/")
        }

        val expectedSize = parts.sumOf { it.length() }
        if (archiveAsset.exists() && archiveAsset.length() == expectedSize) return@doLast

        archiveAsset.parentFile.mkdirs()
        archiveAsset.outputStream().use { output ->
            parts.forEach { part -> part.inputStream().use { it.copyTo(output) } }
        }

        val expectedHash = checksumAsset.readLines().first().substringBefore(' ').trim()
        val digest = MessageDigest.getInstance("SHA-256")
        archiveAsset.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actualHash.equals(expectedHash, ignoreCase = true)) {
            archiveAsset.delete()
            throw org.gradle.api.GradleException("Bundled rootfs checksum mismatch: $actualHash")
        }
        println("Prepared bundled rootfs: ${archiveAsset.length()} bytes ($actualHash)")
    }
}

tasks.named("preBuild") {
    dependsOn(prepareBundledRootfs)
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.tukaani:xz:1.10")
}
