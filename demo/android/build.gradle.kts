plugins {
    alias(libs.plugins.androidApplication)
    alias(libs.plugins.composeCompiler)
}

kotlin {
    jvmToolchain(17)
}

android {
    namespace = "com.kitakkun.jetwhale.demo"
    compileSdk = 37

    defaultConfig {
        minSdk = 23
        targetSdk = 36
    }

    buildFeatures {
        compose = true
    }

    buildTypes {
        create("qa") {
            initWith(getByName("release"))
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
}

dependencies {
    implementation(projects.demo.shared)
    implementation(projects.jetwhalePlugins.semantics.agent)
    implementation(libs.jetbrainsComposeFoundation)
    implementation(libs.androidxActivityCompose)
    implementation(libs.androidxActivityKtx)
    implementation(libs.androidxCoreKtx)
}
