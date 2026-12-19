@file:OptIn(ExperimentalWasmDsl::class, ExperimentalAbiValidation::class)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.multiplatform)
    alias(libs.plugins.kotlinxSerialization)
    alias(libs.plugins.publish)
}

// Distinct group so this module's coordinates don't collide with the other plugins' `protocol`.
group = "com.kitakkun.jetwhale.plugins.customviews"

kotlin {
    abiValidation()

    android.namespace = "com.kitakkun.jetwhale.plugins.customviews.protocol"
}

dependencies {
    commonMainApi(projects.jetwhaleProtocol.core)
    commonMainApi(libs.kotlinxSerializationJson)
}

jetwhalePublish {
    artifactId = "jetwhale-custom-views-protocol"
    name = "JetWhale Custom Views Protocol"
    description = "Protocol types shared by the JetWhale Custom Views agent and host plugins."
}
