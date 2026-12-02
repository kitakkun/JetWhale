plugins {
    alias(libs.plugins.jvm)
    alias(libs.plugins.metro)
    alias(libs.plugins.kotlinxSerialization)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.add("-opt-in=com.kitakkun.jetwhale.annotations.InternalJetWhaleApi")
        freeCompilerArgs.add("-opt-in=com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi")
    }
}

dependencies {
    implementation(projects.jetwhaleHostSdk)
    implementation(projects.jetwhaleHost.core.model)
    implementation(projects.jetwhaleHost.core.mcp)

    implementation(libs.kotlinxCoroutinesCore)
    implementation(libs.soilQueryCore)
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.kotlinxCollectionsImmutable)
    implementation(libs.logbackClassic)
    compileOnly(libs.androidxAnnotation)

    testImplementation(libs.kotlinTest)
    testImplementation(libs.kotlinxCoroutinesTest)
}

tasks.test {
    inputs.dir(rootProject.layout.projectDirectory.dir("plugins/jetwhale/skills/app-qa/schemas"))
        .withPropertyName("appQaSchemas")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
