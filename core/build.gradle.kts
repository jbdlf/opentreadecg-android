plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.kotlin.stdlib)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit5.bom))
    testImplementation(libs.junit5.jupiter)
    testRuntimeOnly(libs.junit5.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

tasks.register<JavaExec>("generateContractFixtures") {
    group = "verification"
    description = "Generates 100% synthetic ECG CSV and FIT Activity fixtures for contract verification."
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("org.opentreadecg.core.cli.ContractFixtureCliKt")
    val outDir = providers.gradleProperty("fixtureOutDir").orElse(
        layout.buildDirectory.dir("contract-fixtures").map { it.asFile.absolutePath },
    )
    args(outDir.get())
}
