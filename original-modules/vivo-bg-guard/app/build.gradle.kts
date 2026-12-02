import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.ganvivo.bgguard"
    compileSdk = 37

    defaultConfig {
        applicationId = "dev.ganvivo.bgguard"
        minSdk = 31
        targetSdk = 35
        versionCode = 7
        versionName = "0.4.1"

        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        create("persistent") {
            val envRoot = System.getenv("SIGNING_DIR")?.let(::File)
            storeFile = envRoot?.resolve("vivobgguard.keystore")
                ?: rootProject.file("../../shared/signing/vivobgguard.keystore")
            storePassword = "vivobgguard"
            keyAlias = "vivobgguard"
            keyPassword = "vivobgguard"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("persistent")
            isMinifyEnabled = false
        }
        release {
            signingConfig = signingConfigs.getByName("persistent")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "META-INF/versions/**",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*"
            )
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    // 运行时由 Vector / LSPosed 提供（绝不打入 DEX）
    compileOnly(files("../../../shared/libs/libxposed-api-102.jar"))

    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3:1.5.0-alpha24")
    implementation("androidx.compose.ui:ui")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation(files("../../../shared/libs/libxposed-api-102.jar"))
}

tasks.register<Copy>("exportReleaseApk") {
    dependsOn("assembleRelease")
    from(layout.buildDirectory.dir("outputs/apk/release")) {
        include("*.apk")
        rename { "OriginOSPerfSavior-${android.defaultConfig.versionName}.apk" }
    }
    into(rootProject.layout.projectDirectory.dir("dist"))
}
