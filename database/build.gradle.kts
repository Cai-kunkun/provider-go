plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin {
    jvmToolchain(21)
    explicitApi()
}

sqldelight {
    databases {
        create("ProviderGoDatabase") {
            // Generated types live in their own package, separate from hand-written code.
            packageName.set("dev.providergo.database.generated")
            // Schema snapshots are checked in so migrations can be verified in CI.
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            // Fail the build if `.sq` files and migrations drift apart.
            verifyMigrations.set(true)
            generateAsync.set(false)
        }
    }
}

dependencies {
    implementation(libs.sqldelight.runtime)
    implementation(libs.sqldelight.coroutines)
    implementation(libs.kotlinx.serialization.json)
    implementation(project(":core"))

    // The SQLite JDBC driver must be present at runtime on every desktop platform.
    implementation(libs.sqldelight.sqlite.driver)
    implementation(libs.sqlite.jdbc)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
