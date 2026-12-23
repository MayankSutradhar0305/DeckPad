import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("../keystore/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.deck.pad"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.deck.pad"
        minSdk = 19
        targetSdk = 34
        versionCode = 15
        versionName = "1.0.0"
        testInstrumentationRunner = "android.test.InstrumentationTestRunner"
    }

    useLibrary("android.test.runner", false)
    useLibrary("android.test.base", false)

    signingConfigs {
        create("release") {
            val sf = System.getenv("KEYSTORE_FILE") ?: keystoreProps.getProperty("storeFile")
            val sp = System.getenv("KEYSTORE_PASSWORD") ?: keystoreProps.getProperty("storePassword")
            val ka = System.getenv("KEY_ALIAS") ?: keystoreProps.getProperty("keyAlias")
            val kp = System.getenv("KEY_PASSWORD") ?: keystoreProps.getProperty("keyPassword")
            if (sf != null && sp != null && ka != null && kp != null) {
                val f = rootProject.file(sf)
                if (f.exists()) {
                    storeFile = f
                    storePassword = sp
                    keyAlias = ka
                    keyPassword = kp
                }
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
        freeCompilerArgs += listOf("-Xno-param-assertions", "-Xno-call-assertions")
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/*.kotlin_module",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "DebugProbesKt.bin"
            )
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlin:kotlin-stdlib:2.0.21")
    implementation("com.google.zxing:core:3.5.3")
    androidTestImplementation("junit:junit:4.13.2")
}

gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any {
        it.project == project && (
            it.name == "assembleRelease" ||
            it.name == "bundleRelease" ||
            it.name == "installRelease" ||
            it.name.startsWith("packageRelease") ||
            it.name.startsWith("signRelease") ||
            it.name == "validateSigningRelease"
        )
    }
    if (wantsRelease) {
        val rel = android.signingConfigs.getByName("release")
        if (rel.storeFile == null || !rel.storeFile!!.exists()) {
            throw GradleException(
                "Release signing keystore not configured. Set KEYSTORE_FILE/KEYSTORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD or ../keystore/keystore.properties."
            )
        }
    }
}
