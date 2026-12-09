package li.songe.gkd.priv

import android.app.ActivityManager
import android.app.ITaskStackListener
import android.content.ComponentName
import android.os.Parcel
import android.view.Display
import li.songe.gkd.a11y.ActivityScene
import li.songe.gkd.a11y.topActivityFlow
import li.songe.gkd.a11y.updateTopActivity

object CompatTaskStackListener : ITaskStackListener.Stub() {

    // https://github.com/gkd-kit/gkd/issues/941#issuecomment-2784035441
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean = try {
        super.onTransact(code, data, reply, flags)
    } catch (_: Throwable) {
        true
    }

    override fun onTaskStackChanged() {
        val cpn = privilegeContextFlow.value?.topCpn() ?: return
        synchronized(topActivityFlow) {
            if (lastFront.first > 0) {
                val skip = lastFront.second == cpn && System.currentTimeMillis() - lastFront.first < 200
                lastFront = defaultFront
                if (skip) return
            }
            updateTopActivity(
                appId = cpn.packageName,
                activityId = cpn.className,
                scene = ActivityScene.TaskStack,
            )
        }
    }

    private val defaultFront = 0L to ComponentName("", "")
    private var lastFront = defaultFront
    private fun onTaskMovedToFrontCompat(
        cpn: ComponentName? = null
    ) {
        val resolvedCpn = cpn ?: privilegeContextFlow.value?.topCpn() ?: return
        synchronized(topActivityFlow) {
            lastFront = System.currentTimeMillis() to resolvedCpn
            updateTopActivity(
                appId = resolvedCpn.packageName,
                activityId = resolvedCpn.className,
                scene = ActivityScene.TaskStack,
            )
        }
    }

    override fun onTaskMovedToFront(taskId: Int) {
        val taskInfo = privilegeContextFlow.value?.topTask() ?: return
        @Suppress("DEPRECATION")
        if (taskInfo.id != taskId) {
            return
        }
        onTaskMovedToFrontCompat(taskInfo.topActivity)
    }

    override fun onTaskMovedToFront(taskInfo: ActivityManager.RunningTaskInfo) {
        if (taskInfo.toHidden.displayId != Display.DEFAULT_DISPLAY) {
            return
        }
        onTaskMovedToFrontCompat(taskInfo.topActivity)
    }
}
