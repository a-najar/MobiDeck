package dev.youdroid.mobideck.designsystem

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MobiDeck uses its own design system. The Gradle `exclude` already keeps Material off the
 * classpath; this test gives a readable failure (with file names) if someone adds the
 * dependency back and starts importing it, or points a theme at Theme.Material*.
 */
class NoMaterialTest {

    private val mainDir = File("src/main")

    @Test
    fun `no Kotlin source imports Compose Material`() {
        val offenders = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file -> file.readLines().any { MATERIAL_IMPORT.matches(it.trim()) } }
            .map { it.relativeTo(mainDir).path }
            .toList()
        assertTrue("Material imports found (use DeckTheme components instead): $offenders", offenders.isEmpty())
    }

    @Test
    fun `no XML theme inherits from a Material theme`() {
        val offenders = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "xml" }
            .filter { MATERIAL_PARENT.containsMatchIn(it.readText()) }
            .map { it.relativeTo(mainDir).path }
            .toList()
        assertTrue("Material parent themes found: $offenders", offenders.isEmpty())
    }

    @Test
    fun `source directory was found`() {
        // Guards the two tests above from passing vacuously if the working directory changes.
        assertTrue("Expected to run from the :app module dir, missing ${mainDir.absolutePath}", mainDir.isDirectory)
    }

    private companion object {
        val MATERIAL_IMPORT = Regex("""^import\s+androidx\.compose\.material3?\b.*""")
        val MATERIAL_PARENT = Regex("""parent="[^"]*(Theme\.Material|MaterialComponents|Material3)""")
    }
}
