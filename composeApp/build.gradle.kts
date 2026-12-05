import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
    // Application module: no public API contract to enforce.
}

dependencies {
    implementation(project(":core"))
    implementation(project(":gateway"))
    implementation(project(":database"))

    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)

    testImplementation(platform(libs.junit.bom))
    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

compose.desktop {
    application {
        mainClass = "dev.providergo.desktop.MainKt"

        // Packaging targets for the three supported desktop platforms.
        // The actual native installers must be produced on the matching host OS.
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "provider-go"
            packageVersion = "0.1.0"
            description = "Manage AI API providers and expose a unified local API gateway."
            vendor = "provider-go"

            // Modules jpackage's jlink step needs for the desktop runtime.
            // java.net.http/JavaMail style modules are not used; these cover AWT,
            // Swing (Compose Desktop), JNA (Credential Manager on Windows),
            // SQLite/JDBC (java.sql) and logging (java.logging, jdk.unsupported).
            modules(
                "java.base",
                "java.desktop",
                "java.logging",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.prefs",
                "java.sql",
                "java.xml",
                "jdk.unsupported",
            )

            linux {
                shortcut = true
                packageName = "provider-go"
            }
            windows {
                menu = true
                shortcut = true
            }
            macOS {
                bundleID = "dev.providergo.desktop"
            }
        }
    }
}
