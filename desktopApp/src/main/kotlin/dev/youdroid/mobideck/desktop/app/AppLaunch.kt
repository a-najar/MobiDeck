package dev.youdroid.mobideck.desktop.app

import dev.youdroid.mobideck.desktop.server.CliCommand
import dev.youdroid.mobideck.desktop.server.ReleaseChannel
import dev.youdroid.mobideck.desktop.server.actions.Platform
import dev.youdroid.mobideck.desktop.server.parseCli
import dev.youdroid.mobideck.desktop.server.settings.AT_LOGIN_ARGUMENT
import dev.youdroid.mobideck.desktop.server.settings.InstanceLock

/**
 * How the app was launched (phase 6), from its command line. Pure; [main] acts on it.
 *
 * - `--headless <server command>`: the packaged app runs the companion with no window, tray or
 *   AWT at all, e.g. `MobiDeck Beta.app/Contents/MacOS/MobiDeck Beta --headless start --port 7712`
 *   (CI and agent checks of the bundle; same commands as `mobideck-server`, default port = the
 *   channel's).
 * - [AT_LOGIN_FLAG]: started by the login item: tray only, no window.
 * - anything else is ignored (macOS can add its own arguments, e.g. `-psn_…`).
 */
internal sealed interface AppLaunch {
    data class Windowed(val options: AppLaunchOptions, val trayOnly: Boolean = false) : AppLaunch {
        /**
         * LOGIN-SWITCH: whether this launch goes ahead, given the app's [InstanceLock]. A login
         * launch (`SMAppService.agent` runs the executable directly, and loads the job the moment it
         * is registered) quits quietly when a copy already runs; any other launch takes the lock if it
         * can and starts regardless (LaunchServices already keeps those to one copy).
         */
        fun proceeds(lock: InstanceLock): Boolean = lock.tryAcquire() || !trayOnly

        /**
         * Phase 7 WIN-PACKAGING: [proceeds] per OS. Windows has no LaunchServices, so a second
         * launch by the user while a copy runs [LaunchDecision.HandOver]s (the running copy shows its
         * window) instead of starting a second server on the busy port. Elsewhere as [proceeds].
         */
        fun decide(lock: InstanceLock, platform: Platform): LaunchDecision = when {
            lock.tryAcquire() -> LaunchDecision.Run
            trayOnly -> LaunchDecision.QuitQuietly
            platform == Platform.Windows -> LaunchDecision.HandOver
            else -> LaunchDecision.Run
        }
    }

    data class Headless(val command: CliCommand) : AppLaunch

    /** Phase 7 WIN-PACKAGING: what a windowed launch does, given the instance lock ([Windowed.decide]). */
    enum class LaunchDecision {
        /** Start the app (this copy holds the lock, or the OS keeps launches to one copy). */
        Run,

        /** A login launch meeting a running copy: exit without a word. */
        QuitQuietly,

        /** Windows: ask the running copy to show its window ([ShowRequests]), then exit. */
        HandOver,
    }

    companion object {
        const val HEADLESS_FLAG = "--headless"
        /** What both login items pass (the bundled agent plist and the LaunchAgent fallback). */
        const val AT_LOGIN_FLAG = AT_LOGIN_ARGUMENT

        fun parse(
            args: List<String>,
            channel: ReleaseChannel = ReleaseChannel.DEFAULT,
            env: (String) -> String? = System::getenv,
        ): AppLaunch {
            if (args.firstOrNull() == HEADLESS_FLAG) return Headless(parseCli(args.drop(1), defaultPort = channel.defaultPort))
            return Windowed(AppLaunchOptions.from(channel.defaultPort, env), trayOnly = AT_LOGIN_FLAG in args)
        }
    }
}
