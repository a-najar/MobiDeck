package dev.youdroid.mobideck.desktop.server.strip

import dev.youdroid.mobideck.desktop.server.actions.ActionRunner
import dev.youdroid.mobideck.desktop.server.actions.Command
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.strip.HelperScripts.OSASCRIPT
import dev.youdroid.mobideck.desktop.server.strip.HelperScripts.POWERSHELL
import dev.youdroid.mobideck.desktop.server.strip.HelperScripts.POWERSHELL_FLAGS
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// System sliders: volume and brightness. Port of desktop-companion/src/strip/levels.ts. Reading
// happens in one long-running monitor process per platform (a JSON line whenever a level changes);
// writing is one short command per applied value. Scripts are constants; values travel as
// environment variables (MD_VALUE / MD_STEPS).
//
// macOS volume: absolute (AppleScript `volume settings`). macOS brightness: absolute through the
// private DisplayServices framework (read and set; no Accessibility needed), falling back to
// RELATIVE key codes 144/145 via System Events (16 steps) where that framework is unavailable.
// Windows volume (Core Audio) and brightness (WMI, laptops only) are UNTESTED, as in the reference.

object LevelScripts {
    const val MAC_BRIGHTNESS_STEPS = 16
    const val MAC_KEY_BRIGHTNESS_UP = 144
    const val MAC_KEY_BRIGHTNESS_DOWN = 145
    const val LEVELS_POLL_S = 1

    val MAC_LEVELS_JXA = """ObjC.import('Foundation');
ObjC.import('CoreGraphics');
${HelperScripts.JXA_PARENT_WATCH}
function run() {
  var sa = Application.currentApplication();
  sa.includeStandardAdditions = true;
  var getBrightness = function () { return null; };
  try {
    // Private framework, READ-ONLY use. Missing or failing → brightness is estimated instead.
    if (${'$'}.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/DisplayServices.framework').load) {
      ObjC.bindFunction('DisplayServicesGetBrightness', ['int', ['unsigned int', 'float *']]);
      getBrightness = function () {
        var ref = Ref();
        return ${'$'}.DisplayServicesGetBrightness(${'$'}.CGMainDisplayID(), ref) === 0 ? ref[0] : null;
      };
    }
  } catch (e) {}
  var out = ${'$'}.NSFileHandle.fileHandleWithStandardOutput;
  var last = '';
  while (!mdParentGone()) {
    var volume = null, brightness = null;
    try { var v = sa.getVolumeSettings().outputVolume; volume = typeof v === 'number' ? v / 100 : null; } catch (e) {}
    try { brightness = getBrightness(); } catch (e) {}
    var line = JSON.stringify({ volume: volume, brightness: brightness });
    if (line !== last) {
      last = line;
      out.writeData(${'$'}(line + '\n').dataUsingEncoding(${'$'}.NSUTF8StringEncoding));
    }
    delay($LEVELS_POLL_S);
  }
}"""

    // No ASObjC prelude here: under `use framework "Foundation"`, `set volume` receives an ObjC
    // object and fails (-1700). The value is plain digits we generate, so `system attribute` is safe.
    private val MAC_SET_VOLUME = listOf("set volume output volume ((system attribute \"MD_VALUE\") as integer)")

    private val MAC_ENV_PRELUDE = listOf(
        "use framework \"Foundation\"",
        "use scripting additions",
        "on mdEnv(varName)",
        "return (current application's NSProcessInfo's processInfo()'s environment()'s objectForKey:varName) as text",
        "end mdEnv",
    )

    private fun macBrightnessSteps(keyCode: Int) = MAC_ENV_PRELUDE + listOf(
        "set mdSteps to (mdEnv(\"MD_STEPS\")) as integer",
        "tell application \"System Events\"",
        "repeat mdSteps times",
        "key code $keyCode",
        "end repeat",
        "end tell",
    )

    /** Absolute brightness through DisplayServices; exits non-zero (→ key-step fallback) if it is missing or refuses. */
    val MAC_SET_BRIGHTNESS_JXA = """ObjC.import('Foundation');
ObjC.import('CoreGraphics');
function run() {
  var raw = ${'$'}.NSProcessInfo.processInfo.environment.objectForKey('MD_VALUE');
  var value = parseFloat(ObjC.unwrap(raw));
  if (!(value >= 0 && value <= 1)) throw new Error('bad MD_VALUE');
  if (!${'$'}.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/DisplayServices.framework').load) throw new Error('DisplayServices unavailable');
  ObjC.bindFunction('DisplayServicesSetBrightness', ['int', ['unsigned int', 'float']]);
  var status = ${'$'}.DisplayServicesSetBrightness(${'$'}.CGMainDisplayID(), value);
  if (status !== 0) throw new Error('DisplayServicesSetBrightness returned ' + status);
  return 'ok';
}"""

    private val WINDOWS_AUDIO_TYPE = """Add-Type @'
using System; using System.Runtime.InteropServices;
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdAudioEndpointVolume {
  int RegisterControlChangeNotify(IntPtr p); int UnregisterControlChangeNotify(IntPtr p); int GetChannelCount(out uint c);
  int SetMasterVolumeLevel(float level, Guid ctx); int SetMasterVolumeLevelScalar(float level, Guid ctx);
  int GetMasterVolumeLevel(out float level); int GetMasterVolumeLevelScalar(out float level);
}
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdMMDevice { int Activate(ref Guid iid, int ctx, IntPtr p, [MarshalAs(UnmanagedType.IUnknown)] out object o); }
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMdMMDeviceEnumerator { int EnumAudioEndpoints(int f, int s, out IntPtr d); int GetDefaultAudioEndpoint(int flow, int role, out IMdMMDevice d); }
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")] class MdMMDeviceEnumerator {}
public static class MdAudio {
  static IMdAudioEndpointVolume Endpoint() {
    var e = (IMdMMDeviceEnumerator)(new MdMMDeviceEnumerator());
    IMdMMDevice d; Marshal.ThrowExceptionForHR(e.GetDefaultAudioEndpoint(0, 1, out d));
    var iid = typeof(IMdAudioEndpointVolume).GUID; object o;
    Marshal.ThrowExceptionForHR(d.Activate(ref iid, 23, IntPtr.Zero, out o));
    return (IMdAudioEndpointVolume)o;
  }
  public static float Get() { float v; Marshal.ThrowExceptionForHR(Endpoint().GetMasterVolumeLevelScalar(out v)); return v; }
  public static void Set(float v) { Marshal.ThrowExceptionForHR(Endpoint().SetMasterVolumeLevelScalar(v, Guid.Empty)); }
}
'@;"""

    private val WINDOWS_READ_BRIGHTNESS =
        "\$b = \$null; try { \$b = (Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness -ErrorAction Stop | Select-Object -First 1).CurrentBrightness / 100.0 } catch {}"

    val WINDOWS_LEVELS_SCRIPT = """${'$'}ErrorActionPreference = 'Stop';
$WINDOWS_AUDIO_TYPE
${'$'}last = '';
while (-not ${HelperScripts.POWERSHELL_PARENT_GONE}) {
  ${'$'}v = ${'$'}null; try { ${'$'}v = [MdAudio]::Get() } catch {}
  $WINDOWS_READ_BRIGHTNESS
  ${'$'}line = (@{ volume = ${'$'}v; brightness = ${'$'}b } | ConvertTo-Json -Compress);
  if (${'$'}line -ne ${'$'}last) { ${'$'}last = ${'$'}line; [Console]::Out.WriteLine(${'$'}line); [Console]::Out.Flush() }
  Start-Sleep -Milliseconds ${LEVELS_POLL_S * 1000};
}"""

    private val WINDOWS_SET_VOLUME = """${'$'}ErrorActionPreference = 'Stop';
$WINDOWS_AUDIO_TYPE
[MdAudio]::Set([float]::Parse(${'$'}env:MD_VALUE, [Globalization.CultureInfo]::InvariantCulture))"""

    private val WINDOWS_SET_BRIGHTNESS = """${'$'}ErrorActionPreference = 'Stop';
${'$'}m = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods | Select-Object -First 1;
Invoke-CimMethod -InputObject ${'$'}m -MethodName WmiSetBrightness -Arguments @{ Timeout = [uint32]1; Brightness = [byte][int]${'$'}env:MD_VALUE } | Out-Null"""

    private fun osascript(lines: List<String>, env: Map<String, String>) = Command(OSASCRIPT, lines.flatMap { listOf("-e", it) }, env)

    private fun fixed4(value: Double) = String.format(Locale.ROOT, "%.4f", clamp01(value))

    private fun percent(value: Double) = (clamp01(value) * 100).roundToLong().toString()

    fun macSetVolumeCommand(value: Double): Command = osascript(MAC_SET_VOLUME, mapOf("MD_VALUE" to percent(value)))

    fun macSetBrightnessCommand(value: Double): Command = Command(OSASCRIPT, listOf("-l", "JavaScript", "-e", MAC_SET_BRIGHTNESS_JXA), mapOf("MD_VALUE" to fixed4(value)))

    /** [steps] > 0 brightens, < 0 dims; null for 0. */
    fun macBrightnessCommand(steps: Int): Command? {
        if (steps == 0) return null
        val keyCode = if (steps > 0) MAC_KEY_BRIGHTNESS_UP else MAC_KEY_BRIGHTNESS_DOWN
        return osascript(macBrightnessSteps(keyCode), mapOf("MD_STEPS" to minOf(MAC_BRIGHTNESS_STEPS, abs(steps)).toString()))
    }

    fun windowsSetVolumeCommand(value: Double): Command = Command(POWERSHELL, POWERSHELL_FLAGS + WINDOWS_SET_VOLUME, mapOf("MD_VALUE" to fixed4(value)))

    fun windowsSetBrightnessCommand(value: Double): Command = Command(POWERSHELL, POWERSHELL_FLAGS + WINDOWS_SET_BRIGHTNESS, mapOf("MD_VALUE" to percent(value)))

    /** The monitor for [platform], or null where there is none. */
    fun levelsCommand(platform: Platform, parentEnv: Map<String, String> = HelperScripts.parentEnv()): Command? = when (platform) {
        Platform.Mac -> Command(OSASCRIPT, listOf("-l", "JavaScript", "-e", MAC_LEVELS_JXA))
        Platform.Windows -> Command(POWERSHELL, POWERSHELL_FLAGS + WINDOWS_LEVELS_SCRIPT, parentEnv)
        Platform.Unsupported -> null
    }

    /** One monitor line → reading; null / missing / out-of-range values are left out; null for garbage. */
    fun parseLevelsLine(line: String): LevelsReading? {
        val data = runCatching { Json.parseToJsonElement(line) }.getOrNull() as? JsonObject ?: return null
        val reading = mutableMapOf<SliderId, Double>()
        for (id in listOf(SliderId.Volume, SliderId.Brightness)) {
            val primitive = data[id.wire] as? JsonPrimitive ?: continue
            if (primitive.isString) continue
            val value = primitive.content.toDoubleOrNull() ?: continue
            if (value.isFinite() && value >= 0 && value <= 1.0001) reading[id] = clamp01(value)
        }
        return reading
    }
}

/**
 * The real [LevelControl]: the platform's monitor over a [LineWatcher] and its setters through
 * [runner] (a [dev.youdroid.mobideck.desktop.server.actions.DryRunActionRunner] only logs them).
 */
class SystemLevelControl(
    private val platform: Platform,
    private val runner: ActionRunner,
    private val warn: (String) -> Unit = {},
    spawner: LineSpawner = SystemLineSpawner,
    timer: RestartTimer = SystemRestartTimer,
) : LevelControl {
    override val sliders: List<SliderSpec> = when (platform) {
        Platform.Mac -> listOf(SliderSpec(SliderId.Volume, STEP), SliderSpec(SliderId.Brightness, STEP))
        Platform.Windows -> listOf(SliderSpec(SliderId.Volume, STEP), SliderSpec(SliderId.Brightness, STEP, needsReading = true))
        Platform.Unsupported -> emptyList()
    }

    @Volatile private var listener: ((LevelsReading) -> Unit)? = null

    private val watcher: LineWatcher? = LevelScripts.levelsCommand(platform)?.let { command ->
        LineWatcher(
            command = command,
            spawner = spawner,
            onLine = { line -> LevelScripts.parseLevelsLine(line)?.let { reading -> listener?.invoke(reading) } },
            warn = warn,
            name = "Volume/brightness monitor",
            timer = timer,
        )
    }

    override fun start(onReading: (LevelsReading) -> Unit) {
        listener = onReading
        watcher?.start()
    }

    override fun stop() {
        watcher?.stop()
        listener = null
    }

    override suspend fun apply(id: SliderId, target: Double, current: Double): Double = when (platform) {
        Platform.Mac -> when (id) {
            SliderId.Volume -> {
                runOrThrow(LevelScripts.macSetVolumeCommand(target))
                roundToStep(target, STEP)
            }
            SliderId.Brightness -> {
                // Absolute and permission-free first; brightness keys (Accessibility, 1/16 steps) only
                // where DisplayServices isn't available.
                if (runner.run(listOf(LevelScripts.macSetBrightnessCommand(target))).ok) {
                    roundToStep(target, STEP)
                } else {
                    val steps = ((target - current) * LevelScripts.MAC_BRIGHTNESS_STEPS).roundToInt()
                    LevelScripts.macBrightnessCommand(steps)?.let { runOrThrow(it) }
                    clamp01(current + steps.toDouble() / LevelScripts.MAC_BRIGHTNESS_STEPS)
                }
            }
        }
        Platform.Windows -> {
            runOrThrow(if (id == SliderId.Volume) LevelScripts.windowsSetVolumeCommand(target) else LevelScripts.windowsSetBrightnessCommand(target))
            roundToStep(target, STEP)
        }
        Platform.Unsupported -> current
    }

    private suspend fun runOrThrow(command: Command) {
        val result = runner.run(listOf(command))
        if (!result.ok) throw IllegalStateException(result.message ?: "failed")
    }

    private companion object {
        const val STEP = 0.01
    }
}
