package li.songe.gkd.util

import android.content.Intent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import li.songe.gkd.META
import li.songe.gkd.app
import li.songe.gkd.store.createAnyFlow
import li.songe.gkd.ui.component.AppAlertDialog
import java.io.File
import java.net.URI
import kotlin.time.Duration.Companion.days


private const val UPDATE_URL = "https://github.com/OldWooood/gkd/releases/latest/download/update.json"

private const val MAX_UPDATE_JSON_BYTES = 1024 * 1024

@Serializable
data class NewVersion(
    val versionCode: Int,
    val versionName: String,
    val changelog: String,
    val downloadUrl: String,
    val fileSize: Long,
    val versionLogs: List<VersionLog> = emptyList(),
)

@Serializable
data class VersionLog(
    val name: String,
    val code: Int,
    val desc: String,
)

private var lastCheckTime = 0L

class UpdateStatus(val scope: CoroutineScope) {
    private val checkUpdatingMutex = MutexState()
    val checkUpdatingFlow
        get() = checkUpdatingMutex.state
    private val newVersionFlow = MutableStateFlow<NewVersion?>(null)
    private val downloadStatusFlow = MutableStateFlow<LoadStatus<File>?>(null)
    private var downloadJob: Job? = null

    private val ignoreVersionListFlow by lazy {
        createAnyFlow(
            key = "ignore_version_list",
            default = { emptySet<Int>() },
            scope = scope,
        )
    }
    private var lastManual = false

    val canRecheck get() = System.currentTimeMillis() - lastCheckTime > 1.days.inWholeMilliseconds

    fun checkUpdate(manual: Boolean = false) = scope.launchTry(Dispatchers.IO, silent = !manual) {
        lastManual = manual
        checkUpdatingMutex.whenUnLock {
            if (!NetworkUtils.isAvailable()) {
                error("网络不可用")
            }
            val newVersion = json.decodeFromString<NewVersion>(
                downloadText(UPDATE_URL, MAX_UPDATE_JSON_BYTES).text
            )
            lastCheckTime = System.currentTimeMillis()
            if (newVersion.versionCode <= META.versionCode) {
                if (manual) toast("暂无更新")
                return@launchTry
            }
            if (!manual && ignoreVersionListFlow.value.contains(newVersion.versionCode)) return@launchTry
            newVersionFlow.value = newVersion
        }
    }.let { }

    private fun startDownload(newVersion: NewVersion) {
        if (downloadStatusFlow.value is LoadStatus.Loading) return
        downloadStatusFlow.value = LoadStatus.Loading(0f)
        val apkFile = sharedDir.resolve("gkd-v${newVersion.versionCode}.apk").apply {
            if (exists()) {
                delete()
            }
        }
        downloadJob = scope.launch(Dispatchers.IO) {
            try {
                var lastProgressPercent = -1
                var lastProgressTime = 0L
                val copiedBytes = downloadToFile(
                    url = URI(UPDATE_URL).resolve(newVersion.downloadUrl).toString(),
                    target = apkFile,
                ) { bytesSentTotal ->
                    val downloadStatus = downloadStatusFlow.value
                    if (downloadStatus is LoadStatus.Loading) {
                        val percent = if (newVersion.fileSize > 0) {
                            (bytesSentTotal * 100 / newVersion.fileSize).toInt()
                        } else {
                            -1
                        }
                        val now = System.currentTimeMillis()
                        if (percent != lastProgressPercent && percent >= 0 ||
                            now - lastProgressTime >= 250
                        ) {
                            lastProgressPercent = percent
                            lastProgressTime = now
                            downloadStatusFlow.value = LoadStatus.Loading(
                                if (newVersion.fileSize > 0) {
                                    bytesSentTotal.toFloat() / newVersion.fileSize
                                } else {
                                    0f
                                }
                            )
                        }
                    } else if (downloadStatus is LoadStatus.Failure) {
                        // 提前终止下载
                        throw CancellationException("终止下载")
                    }
                }
                if (downloadStatusFlow.value is LoadStatus.Loading) {
                    val downloadedSize = apkFile.length()
                    if (newVersion.fileSize > 0 &&
                        (copiedBytes != newVersion.fileSize || downloadedSize != newVersion.fileSize)
                    ) {
                        apkFile.delete()
                        downloadStatusFlow.value = LoadStatus.Failure(
                            Exception(
                                "下载文件大小不匹配: 期望 ${newVersion.fileSize}, 实际 $downloadedSize"
                            )
                        )
                    } else {
                        downloadStatusFlow.value = LoadStatus.Success(apkFile)
                    }
                }
            } catch (e: CancellationException) {
                apkFile.delete()
                if (downloadStatusFlow.value is LoadStatus.Loading) {
                    downloadStatusFlow.value = LoadStatus.Failure(Exception("终止下载"))
                }
                throw e
            } catch (e: Exception) {
                apkFile.delete()
                if (downloadStatusFlow.value is LoadStatus.Loading) {
                    downloadStatusFlow.value = LoadStatus.Failure(e)
                }
            } finally {
                downloadJob = null
            }
        }
    }

    @Composable
    fun UpgradeDialog() {
        newVersionFlow.collectAsStateWithLifecycle().value?.let { newVersionVal ->
            val text = remember {
                val logs = newVersionVal.versionLogs.takeWhile { v ->
                    v.code > META.versionCode
                }
                "v${META.versionName} -> v${newVersionVal.versionName}\n\n${
                    if (logs.size > 1) {
                        logs.joinToString("\n\n") { v -> "v${v.name}\n${v.desc}" }
                    } else if (logs.isNotEmpty()) {
                        logs.first().desc
                    } else {
                        ""
                    }
                }".trimEnd()
            }
            val scrollState = rememberScrollState()
            AppAlertDialog(
                title = {
                    Text(text = "新版本")
                },
                text = {
                    Text(
                        text = text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp)
                            .verticalScroll(scrollState)
                    )
                },
                onDismissRequest = { },
                confirmButton = {
                    TextButton(onClick = {
                        newVersionFlow.value = null
                        startDownload(newVersionVal)
                    }) {
                        Text(text = "下载更新")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { newVersionFlow.value = null }) {
                        Text(text = "取消")
                    }
                    if (!lastManual) {
                        TextButton(onClick = {
                            newVersionFlow.value = null
                            ignoreVersionListFlow.update {
                                it + newVersionVal.versionCode
                            }
                            toast("已忽略此版本")
                        }) {
                            Text(text = "忽略")
                        }
                    }
                },
            )
        }

        downloadStatusFlow.collectAsStateWithLifecycle().value?.let { downloadStatusVal ->
            when (downloadStatusVal) {
                is LoadStatus.Loading -> {
                    AppAlertDialog(
                        title = { Text(text = "下载中") },
                        text = {
                            LinearProgressIndicator(
                                progress = { downloadStatusVal.progress },
                            )
                        },
                        onDismissRequest = {},
                        confirmButton = {
                            TextButton(onClick = {
                                downloadJob?.cancel()
                                if (downloadStatusFlow.value is LoadStatus.Loading) {
                                    downloadStatusFlow.value = LoadStatus.Failure(
                                        Exception("终止下载")
                                    )
                                }
                            }) {
                                Text(text = "终止下载")
                            }
                        },
                    )
                }

                is LoadStatus.Failure -> {
                    AppAlertDialog(
                        title = { Text(text = "下载失败") },
                        text = {
                            Text(text = downloadStatusVal.exception.let {
                                it.message ?: it.toString()
                            })
                        },
                        onDismissRequest = { downloadStatusFlow.value = null },
                        confirmButton = {
                            TextButton(onClick = {
                                downloadStatusFlow.value = null
                            }) {
                                Text(text = "关闭")
                            }
                        },
                    )
                }

                is LoadStatus.Success -> {
                    AppAlertDialog(
                        title = { Text(text = "下载完毕") },
                        text = {
                            Text(text = "可继续选择安装新版本")
                        },
                        onDismissRequest = {},
                        dismissButton = {
                            TextButton(onClick = {
                                downloadStatusFlow.value = null
                            }) {
                                Text(text = "关闭")
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = throttle {
                                installApk(downloadStatusVal.result)
                            }) {
                                Text(text = "安装")
                            }
                        })
                }
            }
        }
    }
}


private fun installApk(file: File) {
    val uri = FileProvider.getUriForFile(
        app,
        "${app.packageName}.provider",
        file
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        setDataAndType(uri, "application/vnd.android.package-archive")
    }
    app.tryStartActivity(intent)
}
