import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// MobiDeck wire protocol (PROTOCOL.md): message types for BOTH directions, the JSON codec and the
// pairing link. Pure Kotlin + kotlinx.serialization — no networking, no domain mapping. Used by the
// phone (:shared:core, client role) and the desktop companion (:desktop:server, server role).
plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.kotlin.serialization)
}

// Embeds `protocol/fixtures/**.json` into a generated `GoldenFixtures` object for commonTest, so the
// same files the Node suite reads are checked on every target (Android host, iOS simulator, desktop
// JVM) without file-system access. Never copy fixtures by hand: a stale copy is the failure mode.
// (A plain task, not a custom task class: a class in this script breaks the android {} DSL.)
val goldenFixturesDir: File = rootProject.layout.projectDirectory.dir("protocol/fixtures").asFile
val goldenFixturesOut: Provider<Directory> = layout.buildDirectory.dir("generated/goldenFixtures/commonTest")
val generateGoldenFixtures = tasks.register("generateGoldenFixtures") {
    val source = goldenFixturesDir
    val outDir = goldenFixturesOut
    inputs.dir(source).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(outDir)
    doLast {
        fun literal(text: String): String = buildString {
            append('"')
            for (c in text) {
                when (c) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    '$' -> append("\\$")
                    else -> append(c)
                }
            }
            append('"')
        }
        val entries = source.walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .map { it.relativeTo(source).invariantSeparatorsPath.removeSuffix(".json") to it.readText() }
            .sortedBy { it.first }
            .joinToString("") { (name, text) -> "        ${literal(name)} to ${literal(text)},\n" }
        val out = outDir.get().asFile.resolve("dev/youdroid/mobideck/protocol/GoldenFixtures.kt")
        out.parentFile.mkdirs()
        out.writeText(
            "// GENERATED from MobiDeck/protocol/fixtures by :shared:protocol:generateGoldenFixtures. Do not edit.\n" +
                "package dev.youdroid.mobideck.protocol\n\n" +
                "internal object GoldenFixtures {\n" +
                "    /** `<directory>/<name>` (without `.json`) to the file's contents. */\n" +
                "    val all: Map<String, String> = mapOf(\n" +
                entries +
                "    )\n" +
                "}\n",
        )
    }
}

kotlin {
    android {
        namespace = "dev.youdroid.mobideck.protocol"
        compileSdk = 37
        minSdk = 24
        withHostTest {}
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    iosArm64()
    iosSimulatorArm64()
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }

    compilerOptions {
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.serialization.json)
        }
        commonTest {
            kotlin.srcDir(generateGoldenFixtures)
            dependencies {
                implementation(kotlin("test"))
            }
        }
        getByName("androidHostTest").dependencies {
            implementation(libs.junit)
        }
    }
}
