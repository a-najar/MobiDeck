package dev.youdroid.mobideck.platform.relay

import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid

/**
 * [BackgroundTime] on UIKit background tasks (`beginBackgroundTask` / `endBackgroundTask`): about
 * 30 seconds after the app leaves the foreground on current iOS. No `UIBackgroundModes` entry is
 * needed. Main thread only. Every task is ended exactly once: by [BackgroundTime.Grant.release] or right after the
 * expiration handler, which UIKit calls on the main thread.
 */
object UIKitBackgroundTime : BackgroundTime {

    override fun request(name: String, onExpired: () -> Unit): BackgroundTime.Grant? {
        val task = UIKitTask()
        val id = UIApplication.sharedApplication.beginBackgroundTaskWithName(name) {
            onExpired()
            task.end()
        }
        if (id == UIBackgroundTaskInvalid) return null
        task.started(id)
        return BackgroundTime.Grant(task::end)
    }

    /** UIKit reports `DBL_MAX` while the app is in the foreground. */
    override fun remainingMs(): Long? {
        val seconds = UIApplication.sharedApplication.backgroundTimeRemaining
        return if (seconds >= FOREGROUND_SECONDS) null else (seconds * MS_PER_SECOND).toLong().coerceAtLeast(0)
    }

    /** Anything this long is "no deadline": a background task never gets more than minutes. */
    private const val FOREGROUND_SECONDS = 1.0e6
    private const val MS_PER_SECOND = 1_000.0

    /** One background task id; [end] is idempotent so release and expiry can both call it. */
    private class UIKitTask {
        private var id: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid

        fun started(taskId: UIBackgroundTaskIdentifier) {
            id = taskId
        }

        fun end() {
            val current = id
            if (current == UIBackgroundTaskInvalid) return
            id = UIBackgroundTaskInvalid
            UIApplication.sharedApplication.endBackgroundTask(current)
        }
    }
}
