import org.gradle.testing.jacoco.plugins.JacocoTaskExtension
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    jacoco
}

// Release signing comes from keystore.properties (git-ignored) or, in CI, from AETHER_* environment variables.
// With neither present the release build is unsigned, so contributors can still build it.
val keystoreProperties = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.isFile }?.inputStream()?.use(::load)
}

fun signingValue(key: String, env: String): String? = keystoreProperties.getProperty(key) ?: System.getenv(env)

android {
    namespace = "com.aether.nextcloud"
    // Compose 1.13+ / material3 1.6+ require compiling against the 37.2 minor SDK.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.aether.nextcloud"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        val storePath = signingValue("storeFile", "AETHER_KEYSTORE_FILE")
        if (storePath != null) {
            create("release") {
                storeFile = rootProject.file(storePath)
                storePassword = signingValue("storePassword", "AETHER_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "AETHER_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "AETHER_KEY_PASSWORD")
            }
        }
    }

    val coverageEnabled = providers.gradleProperty("coverage").isPresent

    buildTypes {
        debug {
            enableUnitTestCoverage = coverageEnabled
            enableAndroidTestCoverage = coverageEnabled
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    // Exported Room schemas, so the migration test can open the database as an older version created it.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")

    testOptions {
        // android.util.* and friends return defaults instead of throwing in plain JVM tests.
        unitTests.isReturnDefaultValues = true
        // Robolectric needs the merged resources and manifest (ADR-0009: Robolectric/JVM tests).
        unitTests.isIncludeAndroidResources = true
    }

    // Test support shared by the JVM (Robolectric) tests and the instrumented tests: the fake Nextcloud and the account rule.
    sourceSets.getByName("test").kotlin.directories.add("src/sharedTest/kotlin")
    sourceSets.getByName("androidTest").kotlin.directories.add("src/sharedTest/kotlin")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.browser)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
    // Lets XmlPullParserFactory resolve a parser in plain JVM tests (the platform one is compiled into Android).
    testImplementation(libs.kxml2)
    testImplementation(libs.xmlpull)
    // Robolectric: runs the Android-dependent logic and Compose screen tests on the JVM (ADR-0009).
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.androidx.test.espresso.intents)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.androidx.test.espresso.intents)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.work.testing)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

jacoco {
    toolVersion = "0.8.13"
}

// Robolectric loads app classes through its own class loader; without this the JaCoCo agent skips them and the report
// would not count what the JVM Robolectric tests cover. Cap parallel forks at 2 with generous heap so worker JVMs stay
// warm instead of multiplying Robolectric, Hilt, Compose, and MockK cold-start overhead across every core.
tasks.withType<Test>().configureEach {
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 2)
    maxHeapSize = "2g"
    jvmArgs("-XX:+EnableDynamicAgentLoading")
    extensions.findByType(JacocoTaskExtension::class.java)?.apply {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")
    }
}

// One report from both test suites. Run the tests with -Pcoverage first: ./gradlew testDebugUnitTest connectedDebugAndroidTest coverageReport -Pcoverage
tasks.register<JacocoReport>("coverageReport") {
    group = "verification"
    description = "Merges JVM and instrumented test coverage into build/reports/coverage/combined."
    // Reads the test results and the instrumented classes, so it must come after them when run in the same invocation.
    mustRunAfter("testDebugUnitTest", "connectedDebugAndroidTest", "transformDebugClassesWithAsm")

    val generated = listOf(
        "**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
        "**/*_Factory*", "**/Dagger*", "**/AetherApp_*", "**/di/AppModule_*", "**/*_GeneratedInjector*", "**/*_HiltModules*", "**/*_MembersInjector*", "**/*_Impl*", "**/Hilt_*", "**/dagger/**", "**/hilt_aggregated_deps/**",
        "**/*ComposableSingletons*", "**/*\$\$inlined*", "**/*\$Lambda*",
    )
    classDirectories.setFrom(fileTree(layout.buildDirectory.dir("intermediates/classes/debug/transformDebugClassesWithAsm/dirs")) { exclude(generated) })
    sourceDirectories.setFrom(layout.projectDirectory.dir("src/main/kotlin"))
    executionData.setFrom(
        fileTree(layout.buildDirectory) { include("outputs/unit_test_code_coverage/**/*.exec", "outputs/code_coverage/**/*.ec") },
    )
    reports {
        html.required = true
        xml.required = true
        html.outputLocation = layout.buildDirectory.dir("reports/coverage/combined")
        xml.outputLocation = layout.buildDirectory.file("reports/coverage/combined.xml")
    }
}
