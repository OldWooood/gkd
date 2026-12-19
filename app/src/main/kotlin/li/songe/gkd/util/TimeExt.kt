package li.songe.gkd.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

fun formatTimeAgo(timestamp: Long): String {
    val currentTime = System.currentTimeMillis()
    val timeDifference = currentTime - timestamp

    val minutes = TimeUnit.MILLISECONDS.toMinutes(timeDifference)
    val hours = TimeUnit.MILLISECONDS.toHours(timeDifference)
    val days = TimeUnit.MILLISECONDS.toDays(timeDifference)
    val weeks = days / 7
    val months = (days / 30)
    val years = (days / 365)
    return when {
        years > 0 -> "${years}年前"
        months > 0 -> "${months}月前"
        weeks > 0 -> "${weeks}周前"
        days > 0 -> "${days}天前"
        hours > 0 -> "${hours}小时前"
        minutes > 0 -> "${minutes}分钟前"
        else -> "刚刚"
    }
}

private val formatDateMap = ThreadLocal.withInitial { hashMapOf<String, SimpleDateFormat>() }

fun Long.format(formatStr: String): String {
    val map = formatDateMap.get() ?: hashMapOf<String, SimpleDateFormat>().also {
        formatDateMap.set(it)
    }
    val df = map.getOrPut(formatStr) {
        SimpleDateFormat(formatStr, Locale.getDefault())
    }
    return df.format(this)
}

data class ThrottleTimer(
    private val interval: Long = 500L,
) {
    private var lastAccessTime: Long = 0L
    fun expired(): Boolean {
        val t = System.currentTimeMillis()
        if (t - lastAccessTime > interval) {
            lastAccessTime = t
            return true
        }
        return false
    }
}

@Composable
fun throttle(
    fn: (() -> Unit),
): (() -> Unit) {
    val timer = remember { ThrottleTimer() }
    val currentFn by rememberUpdatedState(fn)
    return remember(timer) {
        {
            if (timer.expired()) {
                currentFn.invoke()
            }
        }
    }
}

@Composable
fun <T> throttle(
    fn: ((T) -> Unit),
): ((T) -> Unit) {
    val timer = remember { ThrottleTimer() }
    val currentFn by rememberUpdatedState(fn)
    return remember(timer) {
        {
            if (timer.expired()) {
                currentFn.invoke(it)
            }
        }
    }
}
