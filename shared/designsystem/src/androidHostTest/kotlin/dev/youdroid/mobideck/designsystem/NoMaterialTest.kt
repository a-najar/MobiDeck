package dev.youdroid.mobideck.designsystem

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MobiDeck uses its own design system. The Gradle `exclude` (root build.gradle.kts, every module,
 * every target) already keeps Material off the classpath; this test gives a readable failure (with
 * file names) if someone adds the dependency back and starts importing it, or points a theme at
 * Theme.Material*. It scans every production source set of every module (commonMain, androidMain,
 * iosMain, desktopMain, … and :androidApp's main), not just this one.
 */
class NoMaterialTest {

    /** Runs from shared/designsystem; the project root is two levels up. */
    private val projectDir = File("../..")

    private val sourceDirs: List<File> =
        listOf(File(projectDir, "androidApp/src/main")) +
            (File(projectDir, "shared").listFiles().orEmpty().toList())
                .flatMap { module -> File(module, "src").listFiles().orEmpty().toList() }
                .filter { it.isDirectory && it.name.endsWith("Main") }

    private fun sourceFiles(extension: String): Sequence<File> =
        sourceDirs.asSequence().flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == extension } }

    private fun File.display(): String = relativeTo(projectDir).path

    @Test
    fun `no Kotlin source imports Compose Material`() {
        val offenders = sourceFiles("kt")
            .filter { file -> file.readLines().any { MATERIAL_IMPORT.matches(it.trim()) } }
            .map { it.display() }
            .toList()
        assertTrue("Material imports found (use DeckTheme components instead): $offenders", offenders.isEmpty())
    }

    @Test
    fun `no XML theme inherits from a Material theme`() {
        val offenders = sourceFiles("xml")
            .filter { MATERIAL_PARENT.containsMatchIn(it.readText()) }
            .map { it.display() }
            .toList()
        assertTrue("Material parent themes found: $offenders", offenders.isEmpty())
    }

    @Test
    fun `source directories were found`() {
        // Guards the two tests above from passing vacuously if the working directory or layout changes.
        val expected = listOf("androidApp/src/main", "shared/core/src/commonMain", "shared/designsystem/src/commonMain", "shared/app/src/commonMain", "shared/app/src/androidMain", "shared/app/src/iosMain")
        val found = sourceDirs.map { it.display() }
        val missing = expected.filter { it !in found }
        assertTrue("Expected to run from shared/designsystem; missing source dirs $missing (found $found)", missing.isEmpty())
    }

    private companion object {
        val MATERIAL_IMPORT = Regex("""^import\s+androidx\.compose\.material3?\b.*""")
        val MATERIAL_PARENT = Regex("""parent="[^"]*(Theme\.Material|MaterialComponents|Material3)""")
    }
}
