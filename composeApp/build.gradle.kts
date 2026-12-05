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
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)

    // QR rendering for the scan-to-sign-in channels.
    implementation(libs.zxing.core)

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
            packageVersion = "0.3.10"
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

/**
 * Copies the application runtime classpath into build/dist-libs.
 *
 * Used by the AUR package, which installs plain jars and runs them with the
 * system JRE instead of a jpackage image. The image's trimmed runtime and native
 * launcher are unnecessary there and the launcher exits the JVM uncleanly.
 *
 * Compose 1.13 splits several artifacts across two modules that publish the
 * **same file name**: `org.jetbrains.compose.runtime:runtime-desktop` is an empty
 * facade, while `androidx.compose.runtime:runtime-desktop` holds the classes.
 * Flattening them with `EXCLUDE` let the empty one win, and the app died at
 * startup with `NoClassDefFoundError: androidx/compose/runtime/MutableState`.
 * Files are therefore grouped by name and the largest (that is, the one with
 * content) is kept, rather than whichever the classpath happened to list first.
 */
val syncRuntimeClasspath by tasks.registering {
    dependsOn(tasks.named("jar"))
    val outputDir = layout.buildDirectory.dir("dist-libs")
    val moduleJar = tasks.named<Jar>("jar").flatMap { it.archiveFile }
    // The module's own jar is not part of runtimeClasspath when it resolves from
    // a project dependency graph, so add it explicitly.
    val runtimeFiles = configurations.getByName("runtimeClasspath").incoming.artifactView {
        attributes { attribute(Attribute.of("artifactType", String::class.java), "jar") }
    }.files
    doLast {
        val target = outputDir.get().asFile
        // Recreate from scratch so a stale empty jar from an earlier layout
        // cannot survive into the package.
        target.deleteRecursively()
        target.mkdirs()
        val byName = sortedMapOf<String, File>()
        (runtimeFiles.files + moduleJar.get().asFile).forEach { file ->
            if (!file.name.endsWith(".jar")) return@forEach
            val existing = byName[file.name]
            val size = file.length()
            if (existing == null || size > existing.length()) byName[file.name] = file
        }
        byName.values.forEach { it.copyTo(File(target, it.name), overwrite = true) }
        logger.lifecycle("Staged {} runtime jars into {}", byName.size, target)
    }
}

tasks.register("distLibs") {
    dependsOn(syncRuntimeClasspath)
    group = "distribution"
    description = "Stage runtime jars for packaging (see the AUR PKGBUILD)."
}
