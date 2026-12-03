package dev.youdroid.mobideck.desktop.app.packaging

import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue

/** The MobiDeck checkout the tests run in (Gradle runs them from desktopApp/). */
internal object PackagingFiles {
    val root: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .firstOrNull { File(it, "scripts/package-mac.sh").isFile && File(it, "desktopApp").isDirectory }
        ?: error("MobiDeck root (scripts/package-mac.sh) not found above ${File("").absolutePath}")

    val infoPlistDir = File(root, "desktopApp/packaging/macos/info-plist")
    val trainingProfile = File(root, "desktopApp/packaging/macos/appcds/training-profile.json")
    fun script(name: String) = File(root, "scripts/$name")

    /** The packaging scripts call plutil / codesign / hdiutil: macOS only. */
    fun assumeMac() = assumeTrue("macOS only", System.getProperty("os.name").startsWith("Mac"))
}

internal data class ScriptRun(val exit: Int, val output: String)

/** Runs a script with bash (stdout + stderr together), a clean set of the variables the scripts read, and a timeout. */
internal fun runScript(script: File, vararg args: String, env: Map<String, String> = emptyMap(), timeoutSeconds: Long = 60): ScriptRun {
    val builder = ProcessBuilder(listOf("/bin/bash", script.absolutePath) + args)
        .directory(PackagingFiles.root)
        .redirectErrorStream(true)
    builder.environment().apply {
        listOf(
            "CSC_NAME", "MOBIDECK_CHANNEL", "MOBIDECK_VERSION", "MOBIDECK_JDK", "MOBIDECK_PORT", "CHECK_PORT", "JAVA_TOOL_OPTIONS",
            "NOTARY_KEYCHAIN_PROFILE", "APPLE_ID", "APPLE_TEAM_ID", "APPLE_APP_SPECIFIC_PASSWORD",
            "NOTARY_API_KEY", "NOTARY_API_KEY_ID", "NOTARY_API_ISSUER",
            "MOBIDECK_TEAM_ID", "MOBIDECK_PROVISION_PROFILE", "MOBIDECK_EXTENSION_PROFILE", "MOBIDECK_SIGN_JARS",
        ).forEach(::remove)
        putAll(env)
    }
    val process = builder.start()
    val output = process.inputStream.bufferedReader().readText()
    check(process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) { "${script.name} timed out" }
    return ScriptRun(process.exitValue(), output)
}
