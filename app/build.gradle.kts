import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.androidx.room)
    alias(libs.plugins.kotlin.ksp)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val testerVersion = Properties().apply {
    rootProject.file("gradle/prplus-tester.properties").inputStream().use { load(it) }
}

android {
    namespace = "pl.prplus.archive"
    compileSdk = 36
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "pl.prplus.archive"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"

        testInstrumentationRunner = "pl.prplus.archive.OfflineAndroidTestRunner"
    }

    buildTypes {
        create("candidate") {
            initWith(getByName("release"))
            applicationIdSuffix = ".candidate"
            isDebuggable = false
            // Installable for the owner without production signing credentials.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    // A tester build uses the real production source, never the debug fixture.
    sourceSets.named("candidate") { java.srcDir("src/release/kotlin") }

    buildFeatures {
        compose = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// This APK is never distributed through Play. Omit its per-build encrypted
// Play SDK inventory so identical inputs can produce identical APK bytes.
androidComponents.beforeVariants(androidComponents.selector().withBuildType("candidate")) {
    it.dependenciesInfo.includeInApk = false
}

androidComponents.onVariants(androidComponents.selector().withBuildType("candidate")) { variant ->
    variant.outputs.forEach {
        it.versionName.set(testerVersion.getProperty("versionName"))
        it.versionCode.set(testerVersion.getProperty("versionCode").toInt())
    }
}

// Only the opt-in private packager asks for this receipt. Resolve the SDK
// Gradle/AGP actually use (including ignored Studio overrides), not a guessed
// path from the shell that invoked the wrapper.
val candidateSdk = androidComponents.sdkComponents.sdkDirectory
val candidateBuildTools = android.buildToolsVersion
val candidateCompileSdk = android.compileSdk
val candidateGradle = gradle.gradleVersion
tasks.register("recordCandidateBuildEnvironment") {
    val report = layout.buildDirectory.file("outputs/candidate-toolchain.properties")
    outputs.file(report)
    doLast {
        report.get().asFile.apply {
            parentFile.mkdirs()
            writeText(
                "androidSdk=${candidateSdk.get().asFile.canonicalPath}\n" +
                    "javaHome=${File(System.getProperty("java.home")).canonicalPath}\n" +
                    "gradleVersion=$candidateGradle\n" +
                    "buildTools=$candidateBuildTools\n" +
                    "compileSdk=$candidateCompileSdk\n",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

room { schemaDirectory("$projectDir/schemas") }

dependencies {
    coreLibraryDesugaring(libs.desugar.nio)
    implementation(libs.jsoup)
    implementation(libs.room.runtime)
    ksp(libs.room.compiler)
    implementation(platform(libs.compose.bom))
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.activity.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui)

    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.mockwebserver)
    androidTestImplementation(libs.okhttp.tls)
}
