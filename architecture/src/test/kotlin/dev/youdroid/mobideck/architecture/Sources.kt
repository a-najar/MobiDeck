package dev.youdroid.mobideck.architecture

import com.lemonappdev.konsist.api.Konsist

/** One Kotlin source file of the project, as the rules see it. */
data class SourceFile(
    /** Project-relative path with `/` separators, e.g. `shared/core/src/commonMain/kotlin/.../Foo.kt`. */
    val path: String,
    /** Module folder, e.g. `shared/core`, `desktop/server`, `androidApp`. */
    val module: String,
    /** Source set folder, e.g. `commonMain`, `androidHostTest`, `main`, `test`, `testFixtures`. */
    val sourceSet: String,
    val packageName: String,
    val imports: List<String>,
    /** Names of the top-level and nested classes declared in the file. */
    val classNames: List<String>,
) {
    val isProduction: Boolean get() = sourceSet.endsWith("Main") || sourceSet == "main"

    fun inPackage(prefix: String): Boolean = packageName == prefix || packageName.startsWith("$prefix.")
}

/** An import that breaks a rule. */
data class Violation(val rule: String, val path: String, val import: String) {
    override fun toString(): String = "[$rule] $path imports $import"
}

/**
 * Every Kotlin source file under `<module>/src/<sourceSet>/` (build output, node_modules and this module
 * excluded), parsed once by Konsist.
 */
object Sources {
    private val SOURCE_PATH = Regex("""^/?(.+?)/src/([^/]+)/.+\.kt$""")

    val all: List<SourceFile> by lazy {
        Konsist.scopeFromProject().files
            .mapNotNull { file ->
                val relative = file.projectPath.replace('\\', '/').removePrefix("/")
                val match = SOURCE_PATH.matchEntire(relative) ?: return@mapNotNull null
                val module = match.groupValues[1]
                if (module.startsWith("architecture") || "/build/" in "/$relative" || "node_modules" in relative) return@mapNotNull null
                SourceFile(
                    path = relative,
                    module = module,
                    sourceSet = match.groupValues[2],
                    packageName = file.packagee?.name.orEmpty(),
                    imports = file.imports.map { it.name },
                    classNames = file.classes(true, false).map { it.name },
                )
            }
    }

    fun production(module: String): List<SourceFile> = all.filter { it.module == module && it.isProduction }
}

/** True when [import] is [prefix] itself or a name inside the package / class [prefix]. */
fun String.isUnder(prefix: String): Boolean = this == prefix || startsWith("$prefix.")

fun String.isUnderAny(prefixes: Collection<String>): Boolean = prefixes.any { isUnder(it) }
