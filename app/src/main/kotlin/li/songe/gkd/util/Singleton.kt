package li.songe.gkd.util

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.text.Collator
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference


val json by lazy {
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }
}

val httpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
}

class HttpDownloadResult(
    val statusCode: Int,
    val etag: String?,
    val lastModified: String?,
    val text: String,
)

private const val HTTP_MAX_ATTEMPTS = 3

// 流式读取响应体并施加字节上限, 避免用户提供的订阅链接返回超大响应体耗尽内存; 5xx 与 IO 异常重试
suspend fun downloadText(
    url: String,
    maxBytes: Int,
    headers: Map<String, String> = emptyMap(),
): HttpDownloadResult = withContext(Dispatchers.IO) {
    downloadTextBlocking(url, maxBytes, headers)
}

private fun downloadTextBlocking(
    url: String,
    maxBytes: Int,
    headers: Map<String, String>,
): HttpDownloadResult {
    var attempt = 0
    while (true) {
        attempt++
        try {
            val requestBuilder = Request.Builder().url(url)
            headers.forEach { (name, value) -> requestBuilder.header(name, value) }
            httpClient.newCall(requestBuilder.build()).execute().use { response ->
                val bytes = response.body.bytesLimited(maxBytes)
                if (response.code in 500..599 && attempt < HTTP_MAX_ATTEMPTS) {
                    Thread.sleep(200L shl attempt)
                } else {
                    return HttpDownloadResult(
                        statusCode = response.code,
                        etag = response.header("ETag"),
                        lastModified = response.header("Last-Modified"),
                        text = bytes.toString(Charsets.UTF_8),
                    )
                }
            }
        } catch (e: IOException) {
            if (attempt >= HTTP_MAX_ATTEMPTS) throw e
            Thread.sleep(200L shl attempt)
        }
    }
}

// 流式下载到文件并回报进度; onProgress 抛 CancellationException 时终止
suspend fun downloadToFile(
    url: String,
    target: File,
    onProgress: (bytesDownloaded: Long) -> Unit,
): Long = withContext(Dispatchers.IO) {
    val activeCall = AtomicReference<Call?>(null)
    val completion = coroutineContext[Job]?.invokeOnCompletion { cause ->
        if (cause is CancellationException) {
            activeCall.get()?.cancel()
        }
    }
    try {
        runInterruptible {
            downloadToFileBlocking(url, target, onProgress) { call ->
                activeCall.set(call)
            }
        }
    } finally {
        completion?.dispose()
        activeCall.get()?.cancel()
    }
}

private fun downloadToFileBlocking(
    url: String,
    target: File,
    onProgress: (bytesDownloaded: Long) -> Unit,
    onCallCreated: (Call) -> Unit = {},
): Long {
    var attempt = 0
    while (true) {
        attempt++
        if (Thread.currentThread().isInterrupted) {
            throw CancellationException("下载已取消")
        }
        try {
            val call = httpClient.newCall(Request.Builder().url(url).build())
            onCallCreated(call)
            call.execute().use { response ->
                if (response.code in 500..599 && attempt < HTTP_MAX_ATTEMPTS) {
                    sleepBeforeRetry(attempt)
                    return@use
                }
                if (response.code !in 200..299) {
                    throw IOException("HTTP ${response.code}")
                }
                val source = response.body.source()
                var total = 0L
                val buffer = ByteArray(8192)
                target.outputStream().use { out ->
                    while (true) {
                        if (Thread.currentThread().isInterrupted) {
                            throw CancellationException("下载已取消")
                        }
                        val n = source.read(buffer)
                        if (n == -1) break
                        out.write(buffer, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
                return total
            }
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted) {
                throw CancellationException("下载已取消")
            }
            if (attempt >= HTTP_MAX_ATTEMPTS) throw e
            sleepBeforeRetry(attempt)
        }
    }
}

private fun sleepBeforeRetry(attempt: Int) {
    try {
        Thread.sleep(200L shl attempt)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw CancellationException("下载已取消")
    }
}

private fun okhttp3.ResponseBody.bytesLimited(maxBytes: Int): ByteArray {
    val source = source()
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = source.read(buffer)
        if (n == -1) break
        if (out.size() + n > maxBytes) {
            error("响应体超过大小上限: $maxBytes bytes")
        }
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

val collator by lazy { Collator.getInstance(Locale.CHINESE)!! }
