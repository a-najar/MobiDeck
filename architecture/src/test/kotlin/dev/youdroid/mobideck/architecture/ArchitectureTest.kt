package dev.youdroid.mobideck.architecture

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Import and layer rules over every module's Kotlin sources (see [Rules]). A failure lists each
 * offending file and import. Fix the code; [AllowList] is only for known, temporary exceptions.
 */
class ArchitectureTest {

    private val violations: List<Violation> by lazy { Rules.allViolations(Sources.all) }

    private fun assertRule(vararg rules: String) {
        val offenders = violations.filter { it.rule in rules && !AllowList.allows(it) }
        if (offenders.isNotEmpty()) {
            fail(
                "${offenders.size} architecture violation(s). Fix the code (see .claude/skills/clean-architecture, " +
                    "AGENTS.md); do not widen the rule:\n" + offenders.joinToString("\n") { "  $it" },
            )
        }
    }

    @Test fun `no Compose Material import anywhere`() = assertRule(Rules.NO_MATERIAL)

    @Test fun `common source sets import no android java javax okhttp3 or platform APIs`() =
        assertRule(Rules.COMMON_PLATFORM_FREE)

    @Test fun `the protocol imports no other MobiDeck module and no platform`() = assertRule(Rules.PROTOCOL_LEAF)

    @Test fun `the design system imports nothing app specific`() = assertRule(Rules.DESIGNSYSTEM_LEAF)

    @Test fun `the domain is plain Kotlin and depends on no other layer`() = assertRule(Rules.DOMAIN_PURE)

    @Test fun `the domain does not see wire protocol types`() = assertRule(Rules.DOMAIN_NO_PROTOCOL)

    @Test fun `data does not import ui di platform ports or Compose`() = assertRule(Rules.DATA_NO_UI)

    @Test fun `phone ui goes through the domain and never imports data`() = assertRule(Rules.UI_NO_DATA)

    @Test fun `phone view models import no platform API Compose UI or data`() = assertRule(Rules.PHONE_VM_NO_PLATFORM)

    @Test fun `desktop view models import no Compose UI Swing or AWT`() = assertRule(Rules.DESKTOP_VM_NO_UI)

    @Test fun `the desktop server is headless`() = assertRule(Rules.SERVER_HEADLESS)

    @Test fun `the desktop app does not import the phone app`() = assertRule(Rules.DESKTOP_APP_NOT_PHONE)

    @Test
    fun `allow-list has no stale entries`() {
        val stale = AllowList.entries.filter { entry ->
            violations.none { it.rule == entry.rule && it.path == entry.path && it.import == entry.import }
        }
        assertTrue(stale.isEmpty(), "These allow-list entries no longer match a violation; remove them: $stale")
    }

    @Test
    fun `the scan sees every module and source set`() {
        // Guards every rule above from passing vacuously if the layout changes or parsing finds nothing.
        val seen = Sources.all.map { "${it.module}/${it.sourceSet}" }.toSet()
        val expected = listOf(
            "shared/protocol/commonMain", "shared/core/commonMain", "shared/core/androidMain", "shared/core/iosMain",
            "shared/designsystem/commonMain", "shared/app/commonMain", "shared/app/androidMain", "shared/app/iosMain",
            "androidApp/main", "desktop/server/main", "desktopApp/main",
        )
        val missing = expected.filterNot { it in seen }
        assertTrue(missing.isEmpty(), "Source sets not found by the scan: $missing (seen: ${seen.sorted()})")
        assertTrue(Sources.all.size > 500, "Only ${Sources.all.size} Kotlin files found")
        val viewModels = Sources.all.count { it.isProduction && it.classNames.any { name -> name.endsWith("ViewModel") } }
        assertTrue(viewModels >= 10, "Only $viewModels view model files found")
    }
}
