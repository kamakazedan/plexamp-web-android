plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// The app's version. CI checks it matches the newest entry in CHANGELOG.md.
val appVersion = "0.3.3"

android {
    namespace = "io.github.kamakazedan.plexampweb"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.kamakazedan.plexampweb"
        minSdk = 26
        targetSdk = 36
        versionName = appVersion
        // 1.2.3 is 10203: each part under 100, or two versions would share a code (0.1.100 and 0.2.0, say).
        val parts = appVersion.split('.').map { it.toInt() }
        require(parts.size == 3 && parts.all { it in 0..99 }) { "The version must be three numbers under 100: $appVersion" }
        versionCode = parts.fold(0) { code, part -> code * 100 + part }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key, for testing. A release is signed with the release
            // key by CI's release job, which runs none of this, so the key never meets
            // Gradle or its plugins (see .github/workflows/build.yml).
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        // (What it finds, in CI's log too.)
        textReport = true
        textOutput = File("stdout")
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Each test's result, in CI's log too.
tasks.withType<Test>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.media)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    // The real org.json, for the tests (Android's own is only stubs there).
    testImplementation(libs.json)
}
