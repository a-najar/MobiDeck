package dev.youdroid.mobideck.desktop.server.editor

import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.companion.ReferenceActionValidator
import dev.youdroid.mobideck.desktop.server.deck.ConfigResult
import dev.youdroid.mobideck.desktop.server.deck.validateProfileConfig
import dev.youdroid.mobideck.desktop.server.follow.FollowLimits
import dev.youdroid.mobideck.desktop.server.follow.followAppsOf
import dev.youdroid.mobideck.desktop.server.strip.ControlId
import dev.youdroid.mobideck.desktop.server.strip.stripConfigOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Port of the `setStrip` cases of profile-editor.test.ts and the follow-app cases of follow/editor.test.ts. */
class StripFollowEditsTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private val base = json(
        """{"name":"Test","columns":3,"rows":2,"pages":[
          {"id":"main","name":"Main","keys":[{"id":"k1","slot":0,"label":"One","action":{"type":"text","text":"1"}}]},
          {"id":"second","name":"Second","keys":[]}]}""",
    )

    private fun with(field: String, value: String) = JsonObject(base + (field to Json.parseToJsonElement(value)))

    private fun edit(profile: JsonObject, edit: ProfileEdit) = ProfileEdits.apply(profile, edit, Platform.Mac, ReferenceActionValidator)

    private fun ok(outcome: EditOutcome): EditOutcome.Ok {
        if (outcome is EditOutcome.Failed) fail(outcome.message)
        outcome as EditOutcome.Ok
        assertIs<ConfigResult.Ok>(validateProfileConfig(outcome.profile, ReferenceActionValidator))
        return outcome
    }

    private fun refused(outcome: EditOutcome): String = assertIs<EditOutcome.Failed>(outcome).message

    // --- setStrip ---------------------------------------------------------------------------------

    @Test
    fun `setStrip creates the block with only the changed fields when absent`() {
        val out = ok(edit(base, ProfileEdit.SetStrip(functionKeys = false)))
        assertEquals(json("""{"functionKeys":false}"""), out.profile["touchStrip"])
        assertFalse(stripConfigOf(out.config).functionKeys)
        assertTrue(stripConfigOf(out.config).escape)
    }

    @Test
    fun `setStrip keeps user items, per-app lists and unknown fields, and reorders controls`() {
        val p = with("touchStrip", """{"items":["emoji"],"apps":{"Safari":["emoji"]},"x_strip":1,"controls":["volume"]}""")
        val out = ok(edit(p, ProfileEdit.SetStrip(enabled = false, escape = false, controls = listOf("next", "brightness"))))
        assertEquals(
            json("""{"items":["emoji"],"apps":{"Safari":["emoji"]},"x_strip":1,"controls":["next","brightness"],"enabled":false,"escape":false}"""),
            out.profile["touchStrip"],
        )
        assertEquals(listOf(ControlId.Next, ControlId.Brightness), stripConfigOf(out.config).controls)
        assertEquals(json("""{"controls":["volume"]}""")["controls"], p["touchStrip"]!!.jsonObject["controls"], "input not mutated")
        // An empty control strip is allowed.
        assertEquals(emptyList(), stripConfigOf(ok(edit(p, ProfileEdit.SetStrip(controls = emptyList()))).config).controls)
    }

    @Test
    fun `setStrip refuses an invalid starting block, nothing to change, and bad controls`() {
        assertTrue("fix them first" in refused(edit(with("touchStrip", """{"controls":["siri"]}"""), ProfileEdit.SetStrip(escape = false))))
        assertEquals("Nothing to change.", refused(edit(base, ProfileEdit.SetStrip())))
        assertTrue("not available" in refused(edit(base, ProfileEdit.SetStrip(controls = listOf("siri")))))
        assertTrue("once" in refused(edit(base, ProfileEdit.SetStrip(controls = listOf("volume", "volume")))))
        val seven = listOf("brightness", "volume", "mute", "playPause", "previous", "next", "mute")
        assertTrue("at most 6" in refused(edit(base, ProfileEdit.SetStrip(controls = seven))))
    }

    // --- follow-app edits -------------------------------------------------------------------------

    @Test
    fun `setFollowApp adds or reassigns an app (case-insensitive), removeFollowApp removes it`() {
        val a = ok(edit(base, ProfileEdit.SetFollowApp("second", " Safari ")))
        assertEquals(json("""{"apps":[{"match":"Safari","page":"second"}]}"""), a.profile["followApps"])
        assertTrue(followAppsOf(a.config)!!.enabled)
        assertEquals("second", a.pageId)
        val b = ok(edit(a.profile, ProfileEdit.SetFollowApp("main", "safari")))
        assertEquals(json("""{"apps":[{"match":"safari","page":"main"}]}"""), b.profile["followApps"])
        val c = ok(edit(b.profile, ProfileEdit.RemoveFollowApp("SAFARI")))
        assertEquals(json("""{"apps":[]}"""), c.profile["followApps"])
        assertEquals("main", c.pageId)
        assertEquals("That app no longer switches pages.", refused(edit(c.profile, ProfileEdit.RemoveFollowApp("Safari"))))
        assertEquals("That app no longer switches pages.", refused(edit(base, ProfileEdit.RemoveFollowApp("Safari"))))
        assertEquals("That page no longer exists.", refused(edit(base, ProfileEdit.SetFollowApp("nope", "Safari"))))
        assertEquals("Pick an app from the list.", refused(edit(base, ProfileEdit.SetFollowApp("main", "  "))))
        assertEquals("Pick an app from the list.", refused(edit(base, ProfileEdit.SetFollowApp("main", "a\u0000"))))
        assertEquals("Pick an app from the list.", refused(edit(base, ProfileEdit.SetFollowApp("main", "x".repeat(FollowLimits.MAX_MATCH + 1)))))
    }

    @Test
    fun `setFollowApp keeps other entries and unknown keys, and caps the list`() {
        val p = with("followApps", """{"apps":[{"match":"Notes","page":"main","x":1}],"x_follow":true}""")
        val out = ok(edit(p, ProfileEdit.SetFollowApp("second", "Arc")))
        assertEquals(
            json("""{"apps":[{"match":"Notes","page":"main","x":1},{"match":"Arc","page":"second"}],"x_follow":true}"""),
            out.profile["followApps"],
        )
        val many = (0 until FollowLimits.MAX_APPS).joinToString(",", "[", "]") { """{"match":"a$it","page":"main"}""" }
        val fullList = with("followApps", """{"apps":$many}""")
        assertEquals("At most 100 apps can switch pages.", refused(edit(fullList, ProfileEdit.SetFollowApp("second", "New"))))
        // Reassigning an app that is already listed is fine at the cap.
        ok(edit(fullList, ProfileEdit.SetFollowApp("second", "A0")))
    }

    @Test
    fun `setFollowApps switches following off and sets or clears the default page`() {
        val off = ok(edit(base, ProfileEdit.SetFollowApps(enabled = false)))
        assertFalse(followAppsOf(off.config)!!.enabled)
        val def = ok(edit(off.profile, ProfileEdit.SetFollowApps(enabled = true, defaultPage = "main")))
        assertEquals(json("""{"apps":[],"enabled":true,"defaultPage":"main"}"""), def.profile["followApps"])
        val cleared = ok(edit(def.profile, ProfileEdit.SetFollowApps(defaultPage = FollowApps.NO_DEFAULT)))
        assertFalse("defaultPage" in cleared.profile["followApps"]!!.jsonObject)
        assertEquals("That page no longer exists.", refused(edit(base, ProfileEdit.SetFollowApps(defaultPage = "nope"))))
        assertEquals("Nothing to change.", refused(edit(base, ProfileEdit.SetFollowApps())))
    }

    @Test
    fun `removePage also drops the follow-app entries of that page`() {
        val mapped = ok(edit(base, ProfileEdit.SetFollowApp("second", "Code")))
        val def = ok(edit(mapped.profile, ProfileEdit.SetFollowApps(defaultPage = "second")))
        val out = ok(edit(def.profile, ProfileEdit.RemovePage("second")))
        assertEquals(json("""{"apps":[]}"""), out.profile["followApps"])
    }
}
