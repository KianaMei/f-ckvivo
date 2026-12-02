plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val scopeTemplate = layout.projectDirectory.file("xposed-scope.list")
val generatedScope = layout.buildDirectory.dir("generated/liquidtabScope")
val generatedLegacyScope = layout.buildDirectory.dir("generated/liquidtabLegacyScope")
val generateLiquidTabScope by tasks.registering {
    inputs.file(scopeTemplate)
    outputs.dirs(generatedScope, generatedLegacyScope)
    doLast {
        val entries = scopeTemplate.asFile.readLines()
        val output = generatedScope.get().file("META-INF/xposed/scope.list").asFile
        output.parentFile.mkdirs()
        val scopeText = entries.joinToString(separator = "\n", postfix = "\n")
        output.writeText(scopeText)
        val legacy = generatedLegacyScope.get().file("xposed_scope").asFile
        legacy.parentFile.mkdirs()
        legacy.writeText(scopeText)
    }
}

android {
    sourceSets.getByName("main").resources.srcDir(generatedScope.get().asFile)
    sourceSets.getByName("main").assets.srcDir(generatedLegacyScope.get().asFile)
    namespace = "io.github.offlineglass"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.offlineglass"
        minSdk = 35
        targetSdk = 37
        versionCode = 299
        versionName = "2.2.0-mine6"
        buildConfigField("Boolean", "BETA_BUILD", "false")

        vectorDrawables.useSupportLibrary = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    lint {
        // Xposed hooks touch non-SDK interfaces by design; lintVital is a false positive here.
        checkReleaseBuilds = false
        abortOnError = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    kotlin {
        jvmToolchain(21)
    }

    packaging {
        jniLibs.useLegacyPackaging = false
        jniLibs.keepDebugSymbols += "**/libliquidtab_home_*.so"
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "META-INF/versions/**"
        )
    }

    signingConfigs {
        // Signed with the SAME identity as the installed build (debug key
        // 11:5E:D9:8E…, registered in repo signing/README.md as "debug B") so
        // release can adb install -r over debug without an uninstall round
        // (PACKAGE_* broadcast risk). Resolution order keeps every machine on
        // one identity: ANDROID_DEBUG_KEYSTORE -> repo signing/ copy -> user
        // ~/.android/debug.keystore.
        create("installOver") {
            val repoKey = rootProject.file("../../shared/signing/debug-115ed9.keystore")
            val envKey = System.getenv("ANDROID_DEBUG_KEYSTORE")?.let(::File)
            storeFile = envKey ?: repoKey.takeIf { it.exists() }
                ?: File(System.getProperty("user.home") + "/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ""
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("installOver")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

val homeNativeSource = file("src/main/java/io/github/offlineglass/hook/adapters/mi_home/native")
val buildHomeLspNative by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    val pythonExe = listOfNotNull(
        System.getenv("PYTHON"),
        "python",
        "py",
        "python3",
    ).firstOrNull { candidate ->
        runCatching { ProcessBuilder(candidate, "--version").start().waitFor() == 0 }.getOrDefault(false)
    } ?: "python"
    commandLine(pythonExe, File(homeNativeSource, "inprocess/build.py").absolutePath)
    inputs.dir(homeNativeSource)
    outputs.dir(file("src/main/assets/mi_home_inprocess"))
    outputs.dir(file("src/main/jniLibs/arm64-v8a"))
}
val hiddenStubsSrc = layout.projectDirectory.dir("src/stubs/java")
val hiddenStubsClasses = layout.buildDirectory.dir("generated/hiddenStubsClasses")
val compileHiddenStubs = tasks.register<JavaCompile>("compileHiddenStubs") {
    source = fileTree(hiddenStubsSrc)
    destinationDirectory.set(hiddenStubsClasses)
    classpath = files(androidComponents.sdkComponents.bootClasspath)
    sourceCompatibility = JavaVersion.VERSION_21.toString()
    targetCompatibility = JavaVersion.VERSION_21.toString()
}
val packageHiddenStubsJar = tasks.register<Jar>("packageHiddenStubsJar") {
    dependsOn(compileHiddenStubs)
    from(hiddenStubsClasses)
    archiveFileName.set("hidden-stubs.jar")
    destinationDirectory.set(layout.buildDirectory.dir("generated/hiddenStubsJar"))
}

tasks.named("preBuild").configure { dependsOn(buildHomeLspNative, generateLiquidTabScope, packageHiddenStubsJar) }

dependencies {
    testImplementation("junit:junit:4.13.2")
    compileOnly(files(packageHiddenStubsJar))
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3:1.5.0-alpha24")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    // Canonical smoothed-corner geometry shared by View/Canvas and Compose.
    implementation("androidx.graphics:graphics-shapes:1.1.0")

    // Navigation 3 owns the secondary-page back stack and predictive-back transition.
    implementation("androidx.navigation3:navigation3-runtime:1.1.4")
    implementation("androidx.navigationevent:navigationevent-compose:1.1.2")

    implementation("top.yukonga.miuix.kmp:miuix-ui-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-icons-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-preference-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-blur-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-squircle-android:0.9.3")
    implementation("top.yukonga.miuix.kmp:miuix-navigation3-ui-android:0.9.3")

    compileOnly("io.github.libxposed:api:101.0.1")
    implementation("io.github.libxposed:service:101.0.0")
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
}
