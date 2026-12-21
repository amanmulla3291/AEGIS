plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.aegis.bastion"
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        applicationId = "com.aegis.bastion"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        // Operator can override at build time:  ./gradlew assembleDebug -PdefaultBaseUrl=http://100.x.y.z:8000/
        buildConfigField(
            "String",
            "DEFAULT_BASE_URL",
            "\"${project.findProperty("defaultBaseUrl") ?: "http://mgmt01.your-tailnet.ts.net:8000/"}\""
        )
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Replace with a real keystore before shipping; see README section 6.
            signingConfig = signingConfigs.getByName("debug")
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

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        resources.excludes += "/META-INF/{INDEX.LIST,DEPENDENCIES,LICENSE.md,NOTICE.md}"
        resources.excludes += "/META-INF/versions/9/OSGI-INF/MANIFEST.MF"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    debugImplementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.tink.android)

    // Background alert checks (every 15 min) and the home-screen widget refresh.
    implementation(libs.androidx.work.runtime)

    // Fingerprint/face/screen-lock confirmation before risky actions.
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment)

    // Console: libvterm terminal (Compose) and SSH client, both Apache-2.0 from ConnectBot.
    implementation(libs.connectbot.termlib)
    implementation(libs.connectbot.sshlib) {
        // sshlib uses the JVM Tink; the app already ships tink-android (same API, Android build).
        exclude(group = "com.google.crypto.tink", module = "tink")
    }

    testImplementation(libs.junit)
}
