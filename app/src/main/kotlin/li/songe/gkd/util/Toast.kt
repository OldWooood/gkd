package li.songe.gkd.util

import android.content.ClipData
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.text.LineBreaker
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import li.songe.gkd.app
import li.songe.gkd.data.ResolvedRule
import li.songe.gkd.isActivityVisible
import li.songe.gkd.permission.PermissionStates
import li.songe.gkd.service.A11yService
import li.songe.gkd.store.actionCountFlow
import li.songe.gkd.store.storeFlow

fun toast(
    text: CharSequence,
    forced: Boolean = false,
    delayMillis: Long = 0L,
    loc: String = "",
) {
    if (!isMainThread) {
        // 系统 Toast 必须在有 Looper 的线程(主线程)调用
        runMainPost {
            toast(text = text, forced = forced, delayMillis = delayMillis, loc = loc)
        }
        return
    }
    if (delayMillis > 0) {
        runMainPost(delayMillis) {
            toast(text = text, forced = forced, loc = loc)
        }
        return
    }
    if (forced || isActivityVisible) {
        showSystemToast(text)
    }
    if (loc.isNotEmpty()) {
        LogUtils.d(text, loc = loc)
    }
}

private val darkTheme: Boolean
    get() = app.resources.configuration.let {
        it.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

private val toastYOffset: Int
    get() = (ScreenUtils.getScreenHeight() * 0.12f).toInt()

private val circleOutlineProvider by lazy {
    object : ViewOutlineProvider() {
        override fun getOutline(view: View?, outline: Outline?) {
            if (view != null && outline != null) {
                // 20.sp : line height, 12.dp : top/bottom padding
                outline.setRoundRect(
                    0,
                    0,
                    view.width,
                    view.height,
                    (12.dp.px * 2 + 20.sp.px) / 2f
                )
            }
        }
    }
}

private fun View.updateToastView() {
    setPaddingRelative(
        16.dp.px.toInt(),
        12.dp.px.toInt(),
        16.dp.px.toInt(),
        12.dp.px.toInt(),
    )
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    )
    if (this is TextView) {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 14.sp.px)
        setTextColor(if (darkTheme) Color.WHITE else Color.BLACK)
        breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
    }
    background = GradientDrawable().apply {
        setColor((if (darkTheme) "#303030" else "#fafafa").toColorInt())
    }
    outlineProvider = circleOutlineProvider
    clipToOutline = true
    elevation = 2.dp.px
}

private var triggerTime = 0L
private const val triggerInterval = 2000L
fun showActionToast(rule: ResolvedRule) {
    if (!storeFlow.value.toastWhenClick) return
    runMainPost {
        val t = System.currentTimeMillis()
        if (t - triggerTime > triggerInterval + 100) { // 100ms 保证二次显示的时候上一次已经完全消失
            triggerTime = t
            val text = storeFlow.value.actionToast
                .replace($$"${1}", rule.rule.name.toString())
                .replace($$"${2}", rule.g.group.name)
                .replace($$"${3}", actionCountFlow.value.toString())
            showA11yToast(text)
        }
    }
}

private var cacheToast: Toast? = null
private fun showSystemToast(message: CharSequence) {
    cacheToast?.cancel()
    cacheToast = Toast.makeText(app, message, Toast.LENGTH_SHORT).apply {
        show()
    }
    runMainPost(Toast.LENGTH_SHORT.toLong()) { cacheToast = null }
}

// 1.使用 WeakReference<View> 在某些机型上导致无法取消
// 2.使用协程 delay + cacheView 也可能导致无法取消
// https://github.com/gkd-kit/gkd/issues/697
// https://github.com/gkd-kit/gkd/issues/698
private fun showA11yToast(message: CharSequence) {
    val wm = A11yService.instance?.wm
        ?: if (PermissionStates.drawOverlays.updateAndGet()) app.windowManager else null
    if (wm == null) {
        showSystemToast(message)
        return
    }
    val textView = TextView(app).apply {
        text = message
        id = android.R.id.message
        gravity = Gravity.CENTER
        updateToastView()
    }
    val layoutParams = WindowManager.LayoutParams().apply {
        type = if (wm == app.windowManager) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        format = PixelFormat.TRANSLUCENT
        flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        packageName = app.packageName
        width = WindowManager.LayoutParams.WRAP_CONTENT
        height = WindowManager.LayoutParams.WRAP_CONTENT
        gravity = Gravity.BOTTOM
        y = toastYOffset
        windowAnimations = android.R.style.Animation_Toast
    }
    try {
        wm.addView(textView, layoutParams)
    } catch (e: Throwable) {
        LogUtils.d("showA11yToast addView failed", e)
        showSystemToast(message)
        return
    }
    runMainPost(triggerInterval) {
        try {
            wm.removeViewImmediate(textView)
        } catch (_: Exception) {
        }
    }
}

fun copyText(text: String) {
    app.clipboardManager.setPrimaryClip(ClipData.newPlainText(app.packageName, text))
    toast("复制成功")
}
