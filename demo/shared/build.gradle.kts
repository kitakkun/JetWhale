@file:OptIn(ExperimentalKotlinGradlePluginApi::class, ExperimentalWasmDsl::class)

import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.plugin.mpp.KotlinNativeTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidKotlinMultiplatformLibrary)
    alias(libs.plugins.jetbrainsCompose)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.jetwhaleAgent)
}

kotlin {
    jvm()
    jvmToolchain(17)

    js {
        browser {
            testTask {
                enabled = false
            }
        }
        nodejs()
    }

    wasmJs {
        browser()
    }

    iosArm64()
    iosSimulatorArm64()

    android {
        namespace = "com.kitakkun.jetwhale.demo.shared"
        compileSdk = 37
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.material3)
            implementation(libs.jetbrainsComposeRuntime)
            implementation(libs.jetbrainsComposePreview)
            implementation(projects.jetwhaleAgentRuntime)
            implementation(projects.jetwhaleAgentSdk)
            implementation(projects.jetwhalePlugins.example.agent)
            implementation(projects.jetwhalePlugins.example.protocol)
            implementation(projects.jetwhalePlugins.network.agent)
            implementation(projects.jetwhalePlugins.network.agentKtor)
            implementation(projects.jetwhalePlugins.nav3.agent)
            implementation(libs.navigation3Runtime)
            implementation(libs.navigation3Ui)
            implementation(projects.jetwhalePlugins.semantics.agent)
            implementation(projects.jetwhalePlugins.storage.agent)
            implementation(projects.jetwhalePlugins.actions.agentCompose)
            implementation(projects.jetwhalePlugins.customViews.agent)
            implementation(projects.jetwhalePlugins.background.agent)
            implementation(libs.ktorClientCio)
        }

        androidMain.dependencies {
            implementation(projects.jetwhalePlugins.network.agentOkhttp)
            implementation(libs.okhttp)
            implementation(projects.jetwhalePlugins.background.agentWorkmanager)
            implementation(libs.androidxWorkRuntime)
        }

        webMain.dependencies {
            implementation(libs.kotlinxBrowser)
        }
    }

    val xcFrameworkName = "shared"
    val xcFramework = XCFramework(xcFrameworkName)

    targets.filterIsInstance<KotlinNativeTarget>()
        .forEach {
            it.binaries {
                framework {
                    isStatic = true
                    xcFramework.add(this)
                }
            }
        }
}
