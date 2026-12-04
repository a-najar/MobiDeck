// Module dependency rules (guardrails). Applied from the root build.gradle.kts.
//
// `./gradlew checkModuleDependencies` fails when a project depends on a project module it must not
// depend on (docs/kmp-architecture.md, .claude/skills/clean-architecture). It reads the dependencies
// *declared* in every configuration of every project, so it costs no compilation and runs in seconds.
//
// Changing a rule here is an architecture decision: say why in the pull request.

/** Project modules each module's production code may depend on. A module missing here fails the check. */
val allowedMain: Map<String, Set<String>> = mapOf(
    // The wire protocol is the leaf every side shares: no project dependency at all.
    ":shared:protocol" to emptySet(),
    // domain + data: only the protocol.
    ":shared:core" to setOf(":shared:protocol"),
    // The Deck design system is a leaf library: no app, core or protocol code.
    ":shared:designsystem" to emptySet(),
    // Screens, ViewModels, DI, platform ports.
    ":shared:app" to setOf(":shared:core", ":shared:designsystem", ":shared:protocol"),
    // Headless desktop server: protocol only. Never :shared:app, the design system or any UI module.
    ":desktop:server" to setOf(":shared:protocol"),
    // Compose Desktop app.
    ":desktopApp" to setOf(":desktop:server", ":shared:designsystem", ":shared:protocol", ":shared:core"),
    // Thin Android shell: everything it needs comes through :shared:app.
    ":androidApp" to setOf(":shared:app"),
    // Konsist architecture tests: they read sources from disk, they link against no module.
    ":architecture" to emptySet(),
    // Folder-only parent projects (no build file).
    ":shared" to emptySet(),
    ":desktop" to emptySet(),
)

/**
 * Extra project modules allowed in TEST configurations only (commonTest, androidHostTest, test,
 * testFixtures, …). Each entry says why. These are not production dependencies.
 */
val allowedTestOnly: Map<String, Set<String>> = mapOf(
    // commonTest checks that every icon name the domain sends exists in the design system (DeckSymbols).
    ":shared:core" to setOf(":shared:designsystem"),
    // End-to-end tests drive the phone's real client (WebSocketDeckRemote) against the server.
    ":desktop:server" to setOf(":shared:core"),
)

/** Libraries the desktop server must never have on its classpath: Compose / Skia / Material are UI. */
val serverForbiddenGroups: List<Regex> = listOf(
    Regex("""^org\.jetbrains\.compose(\..*)?$"""),
    Regex("""^androidx\.compose(\..*)?$"""),
    Regex("""^org\.jetbrains\.skiko$"""),
)

/** Material must never be declared anywhere (the root build also excludes it from every configuration). */
val materialGroups: List<Regex> = listOf(
    Regex("""^androidx\.compose\.material3?$"""),
    Regex("""^org\.jetbrains\.compose\.material3?$"""),
)

abstract class CheckModuleDependencies : DefaultTask() {
    /** "fromProject|configuration|toProject" for every declared project dependency. */
    @get:Input abstract val projectEdges: ListProperty<String>

    /** "project|configuration|group:name" for every declared external dependency. */
    @get:Input abstract val externalEdges: ListProperty<String>

    /** group:name of every component on :desktop:server's compile and runtime classpaths. */
    @get:Input abstract val serverClasspath: ListProperty<String>

    @get:Input abstract val projects: ListProperty<String>
    @get:Input abstract val mainRules: MapProperty<String, List<String>>
    @get:Input abstract val testOnlyExtras: MapProperty<String, List<String>>
    @get:Input abstract val serverForbidden: ListProperty<String>
    @get:Input abstract val material: ListProperty<String>

    @TaskAction
    fun check() {
        val main = mainRules.get()
        val extras = testOnlyExtras.get()
        val problems = mutableListOf<String>()

        projects.get().filter { it !in main }.forEach {
            problems += "$it has no entry in gradle/module-rules.gradle.kts: add its allowed dependencies there."
        }
        projectEdges.get().map { it.split("|") }.forEach { (from, configuration, to) ->
            if (from == to) return@forEach // e.g. testImplementation(testFixtures(project(":desktop:server")))
            val testScope = TEST_CONFIGURATION.containsMatchIn(configuration)
            val allowed = main[from].orEmpty() + if (testScope) extras[from].orEmpty() else emptyList()
            if (to !in allowed) {
                val scope = if (testScope) "test" else "production"
                problems += "$from -> $to ($configuration, $scope) is not allowed. $from may depend on " +
                    "${main[from].orEmpty().ifEmpty { listOf("no project module") }}" +
                    (if (testScope && extras[from].orEmpty().isNotEmpty()) " (+ in tests: ${extras[from]})" else "") + "."
            }
        }
        val materialRegexes = material.get().map(::Regex)
        externalEdges.get().map { it.split("|") }.forEach { (from, configuration, module) ->
            val group = module.substringBefore(':')
            if (materialRegexes.any { it.matches(group) }) {
                problems += "$from declares $module ($configuration): Material is banned, use the Deck design system."
            }
        }
        val serverRegexes = serverForbidden.get().map(::Regex)
        serverClasspath.get().filter { module -> serverRegexes.any { it.matches(module.substringBefore(':')) } }.forEach {
            problems += ":desktop:server has the UI library $it on its classpath: the server must stay headless."
        }

        if (problems.isNotEmpty()) {
            throw GradleException(
                "Module dependency rules violated (gradle/module-rules.gradle.kts, docs/kmp-architecture.md):\n" +
                    problems.joinToString("\n") { "  - $it" },
            )
        }
        logger.lifecycle("Module dependency rules: ${projectEdges.get().size} project dependencies checked, all allowed.")
    }

    private companion object {
        val TEST_CONFIGURATION = Regex("(?i)test")
    }
}

fun ResolvedComponentResult.allModules(): List<String> {
    val seen = linkedSetOf<String>()
    val queue = ArrayDeque(listOf(this))
    val visited = mutableSetOf<ComponentIdentifier>()
    while (queue.isNotEmpty()) {
        val component = queue.removeFirst()
        if (!visited.add(component.id)) continue
        component.moduleVersion?.let { seen += "${it.group}:${it.name}" }
        component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue += it.selected }
    }
    return seen.toList()
}

val serverProject = project(":desktop:server")

tasks.register<CheckModuleDependencies>("checkModuleDependencies") {
    group = "verification"
    description = "Fails when a module depends on a module the architecture rules forbid (gradle/module-rules.gradle.kts)."
    val all = rootProject.subprojects
    projects.set(provider { all.map { it.path } })
    projectEdges.set(
        provider {
            all.flatMap { p ->
                p.configurations.flatMap { c ->
                    c.dependencies.withType<ProjectDependency>().map { d -> "${p.path}|${c.name}|${d.path}" }
                }
            }.distinct()
        },
    )
    externalEdges.set(
        provider {
            all.flatMap { p ->
                p.configurations.flatMap { c ->
                    c.dependencies.withType<ExternalModuleDependency>().map { d -> "${p.path}|${c.name}|${d.group}:${d.name}" }
                }
            }.distinct()
        },
    )
    serverClasspath.set(
        provider {
            listOf("compileClasspath", "runtimeClasspath").flatMap { name ->
                serverProject.configurations.getByName(name).incoming.resolutionResult.rootComponent.get().allModules()
            }.distinct()
        },
    )
    mainRules.set(allowedMain.mapValues { it.value.toList() })
    testOnlyExtras.set(allowedTestOnly.mapValues { it.value.toList() })
    serverForbidden.set(serverForbiddenGroups.map { it.pattern })
    material.set(materialGroups.map { it.pattern })
}
