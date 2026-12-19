package li.songe.gkd.util

import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.encodeToStream
import li.songe.gkd.appScope
import li.songe.gkd.data.RawSubscription
import li.songe.gkd.data.SPLASH_GROUP_NAME_PREFIX
import li.songe.gkd.data.SubsConfig
import li.songe.gkd.data.SubsItem
import li.songe.gkd.data.SubsVersion
import li.songe.gkd.db.DbSet
import li.songe.gkd.ui.share.Loadable
import li.songe.json5.decodeFromJson5String
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// 历史版本内置的本地订阅 id, 仅用于清理旧版本残留数据
private const val LEGACY_LOCAL_SUBS_ID = -2L

private const val MAX_SUBSCRIPTION_BYTES = 10 * 1024 * 1024
private const val MAX_VERSION_BYTES = 1024 * 1024
private const val REFRESH_FETCH_PARALLELISM = 4

data class LoadedSubscription(
    val value: RawSubscription,
    val updateError: Exception?,
)

data class SubscriptionSnapshot(
    val subscriptions: Map<Long, RawSubscription> = emptyMap(),
    val loadErrors: Map<Long, Exception> = emptyMap(),
    val updateErrors: Map<Long, Exception> = emptyMap(),
)

sealed interface SubscriptionResult {
    val message: String?

    data object Busy : SubscriptionResult {
        override val message = "正在处理订阅，请稍后重试"
    }

    data class Success(override val message: String?) : SubscriptionResult

    data class Failure(
        override val message: String,
        val cause: Throwable? = null,
    ) : SubscriptionResult
}

object SubscriptionStore {
    private val updateMutex = MutexState()
    private val inFlightCountFlow = MutableStateFlow(0)

    private fun enterInFlight(): Boolean = inFlightCountFlow.compareAndSet(0, 1)

    private fun exitInFlight() {
        inFlightCountFlow.value = 0
    }

    val snapshotFlow: StateFlow<Loadable<SubscriptionSnapshot>>
        field = MutableStateFlow<Loadable<SubscriptionSnapshot>>(Loadable.Loading)
    val updating: StateFlow<Boolean> =
        combine(updateMutex.state, inFlightCountFlow) { locked, inFlightCount ->
            locked || inFlightCount > 0
        }.stateIn(appScope, SharingStarted.Eagerly, false)
    val isBusy: Boolean
        get() = updateMutex.mutex.isLocked || inFlightCountFlow.value > 0

    suspend fun initialize() = withContext(Dispatchers.IO) {
        removeLegacyLocalSubscription()
        updateMutex.withStateLock {
            snapshotFlow.value = Loadable.Loading
            try {
                refreshRawSubscriptions(
                    items = DbSet.subsItemDao.queryAll(),
                    previous = SubscriptionSnapshot(),
                )
            } catch (e: Exception) {
                snapshotFlow.value = Loadable.Failure(e)
                throw e
            }
        }
    }

    // 历史版本内置了本地订阅, 现已移除, 启动时清理残留的订阅项/配置/日志与文件
    private suspend fun removeLegacyLocalSubscription() = withContext(Dispatchers.IO) {
        val id = LEGACY_LOCAL_SUBS_ID
        val deletedSize = try {
            DbSet.withTransaction {
                val size = DbSet.subsItemDao.deleteById(id)
                if (size > 0) {
                    DbSet.subsConfigDao.deleteBySubsId(id)
                    DbSet.appConfigDao.deleteBySubsId(id)
                    DbSet.actionLogDao.deleteBySubsId(id)
                }
                size
            }
        } catch (e: Exception) {
            LogUtils.d("清理本地订阅数据失败", e.message)
            return@withContext
        }
        if (deletedSize == 0) return@withContext
        runCatching {
            val file = subsFolder.resolve("$id.json")
            AtomicFile(file).delete()
            if (file.exists()) throw IOException("无法删除 ${file.name}")
        }.exceptionOrNull()?.let {
            LogUtils.d("清理本地订阅文件失败", it.message)
        }
        LogUtils.d("已清理历史本地订阅")
    }

    suspend fun awaitSnapshot(): SubscriptionSnapshot {
        return when (val state = snapshotFlow.first { it !is Loadable.Loading }) {
            Loadable.Loading -> error("订阅尚未加载")
            is Loadable.Failure -> throw state.cause
            is Loadable.Ready -> state.value
        }
    }

    suspend fun update(
        id: Long,
        transform: (RawSubscription) -> RawSubscription,
    ): Boolean = withContext(Dispatchers.IO) {
        var changed = false
        updateMutex.withStateLock {
            val snapshot = requireSnapshot(id)
            val current = snapshot.subscriptions[id]
                ?: throw (snapshot.loadErrors[id] ?: IllegalStateException("订阅不存在: $id"))
            val next = transform(current)
            require(next.id == id) { "订阅id不可修改: $id -> ${next.id}" }
            if (next == current) return@withStateLock
            try {
                saveLocked(next)
                changed = true
            } catch (e: Exception) {
                setUpdateError(id, e)
                throw e
            }
        }
        changed
    }

    suspend fun delete(vararg subscriptionIds: Long): SubscriptionResult =
        withContext(Dispatchers.IO) {
            if (subscriptionIds.isEmpty()) return@withContext SubscriptionResult.Success(null)
            var result: SubscriptionResult = SubscriptionResult.Busy
            updateMutex.withStateLock {
                val deleteSize = try {
                    DbSet.withTransaction {
                        val size = DbSet.subsItemDao.deleteById(*subscriptionIds)
                        if (size > 0) {
                            DbSet.subsConfigDao.deleteBySubsId(*subscriptionIds)
                            DbSet.appConfigDao.deleteBySubsId(*subscriptionIds)
                            DbSet.actionLogDao.deleteBySubsId(*subscriptionIds)
                        }
                        size
                    }
                } catch (e: Exception) {
                    result = SubscriptionResult.Failure(
                        "删除订阅数据失败\n${e.message}".trimEnd(),
                        e,
                    )
                    return@withStateLock
                }
                if (deleteSize == 0) {
                    result = SubscriptionResult.Success(null)
                    return@withStateLock
                }
                val snapshot = snapshotFlow.value.value
                if (snapshot != null) {
                    snapshotFlow.value = Loadable.Ready(snapshot.copy(
                        subscriptions = snapshot.subscriptions - subscriptionIds.toSet(),
                        loadErrors = snapshot.loadErrors - subscriptionIds.toSet(),
                        updateErrors = snapshot.updateErrors - subscriptionIds.toSet(),
                    ))
                }
                var fileError: Throwable? = null
                subscriptionIds.forEach { id ->
                    if (fileError != null) return@forEach
                    fileError = runCatching {
                        val file = subsFolder.resolve("$id.json")
                        AtomicFile(file).delete()
                        if (file.exists()) throw IOException("无法删除 ${file.name}")
                    }.exceptionOrNull()
                }
                LogUtils.d("deleteSubscription", subscriptionIds)
                val error = fileError
                result = if (error == null) {
                    SubscriptionResult.Success("删除成功")
                } else {
                    SubscriptionResult.Failure(
                        "订阅数据已删除，但文件清理失败\n${error.message}".trimEnd(),
                        error,
                    )
                }
            }
            result
        }

    suspend fun addOrModifyRemote(
        url: String,
        oldItem: SubsItem? = null,
    ): SubscriptionResult = withContext(Dispatchers.IO) {
        fun failure(
            message: String,
            cause: Exception = IllegalArgumentException(message),
        ): SubscriptionResult.Failure {
            oldItem?.id?.let { setUpdateError(it, cause) }
            return SubscriptionResult.Failure(message, cause)
        }

        if (updateMutex.mutex.isLocked) return@withContext SubscriptionResult.Busy
        if (!enterInFlight()) return@withContext SubscriptionResult.Busy
        val initialSnapshot = snapshotFlow.value.value
        val initialSubscription = oldItem?.let { initialSnapshot?.subscriptions?.get(it.id) }
        try {
            // 下载与解析在锁外完成, 锁内只做校验与落盘
            val downloaded = try {
                downloadText(url, MAX_SUBSCRIPTION_BYTES)
            } catch (e: Exception) {
                e.printStackTrace()
                LogUtils.d(e)
                return@withContext failure(
                    "下载订阅文件失败\n${e.message}".trimEnd(),
                    e,
                )
            }
            val responseEtag = downloaded.etag
            val responseLastModified = downloaded.lastModified
            val text = downloaded.text
            val subscription = try {
                filterSplashGroups(RawSubscription.parse(text))
            } catch (e: Exception) {
                e.printStackTrace()
                LogUtils.d(e)
                return@withContext failure(
                    "解析订阅文件失败\n${e.message}".trimEnd(),
                    e,
                )
            }
            var result: SubscriptionResult = SubscriptionResult.Busy
            updateMutex.withStateLock {
                if (oldItem != null) {
                    val currentItem = DbSet.subsItemDao.queryById(oldItem.id)
                    if (currentItem == null) {
                        result = SubscriptionResult.Failure("订阅已被删除")
                        return@withStateLock
                    }
                    if (currentItem.updateUrl != oldItem.updateUrl) {
                        result = SubscriptionResult.Failure("订阅链接已变更，请重试")
                        return@withStateLock
                    }
                    if (initialSnapshot != null) {
                        val currentSubscription = snapshotFlow.value.value
                            ?.subscriptions
                            ?.get(oldItem.id)
                        if (currentSubscription !== initialSubscription) {
                            result = SubscriptionResult.Failure("订阅内容已变更，请重试")
                            return@withStateLock
                        }
                    }
                }
                val duplicateByUrl = DbSet.subsItemDao.queryByUpdateUrl(url)
                if (duplicateByUrl != null && duplicateByUrl.id != oldItem?.id) {
                    result = failure("已有相同链接订阅")
                    return@withStateLock
                }
                if (oldItem == null && DbSet.subsItemDao.queryById(subscription.id) != null) {
                    result = failure("订阅已存在")
                    return@withStateLock
                }
                if (oldItem != null && oldItem.id != subscription.id) {
                    result = failure("订阅id不对应")
                    return@withStateLock
                }
                if (subscription.id < 0) {
                    result = failure(
                        "订阅id不可为${subscription.id}\n负数id为内部使用",
                    )
                    return@withStateLock
                }
                val newItem = oldItem?.copy(
                    updateUrl = url,
                    etag = responseEtag,
                    lastModified = responseLastModified,
                ) ?: SubsItem(
                    id = subscription.id,
                    updateUrl = url,
                    etag = responseEtag,
                    lastModified = responseLastModified,
                    order = (DbSet.subsItemDao.queryMaxOrder() ?: 0) + 1,
                )
                try {
                    saveLocked(
                        subscription = subscription,
                        newItem = newItem,
                        insertItem = oldItem == null,
                    )
                } catch (e: Exception) {
                    setUpdateError(oldItem?.id ?: subscription.id, e)
                    result = SubscriptionResult.Failure(
                        "保存订阅文件失败\n${e.message}".trimEnd(),
                        e,
                    )
                    return@withStateLock
                }
                result = SubscriptionResult.Success(
                    if (oldItem == null) "成功添加订阅" else "成功修改订阅",
                )
            }
            result
        } finally {
            exitInFlight()
        }
    }

    suspend fun refresh(): SubscriptionResult = withContext(Dispatchers.IO) {
        if (snapshotFlow.value is Loadable.Loading) {
            return@withContext SubscriptionResult.Busy
        }
        if (updateMutex.mutex.isLocked) return@withContext SubscriptionResult.Busy
        if (!enterInFlight()) return@withContext SubscriptionResult.Busy
        try {
            var result: SubscriptionResult = SubscriptionResult.Busy
            var entries: List<SubsEntry> = emptyList()
            updateMutex.withStateLock {
                val items = try {
                    DbSet.subsItemDao.queryAll()
                } catch (e: Exception) {
                    if (snapshotFlow.value !is Loadable.Ready) {
                        snapshotFlow.value = Loadable.Failure(e)
                    }
                    throw e
                }
                val currentSnapshot = snapshotFlow.value.value
                val missingItems = if (currentSnapshot == null) {
                    items
                } else {
                    items.filter { item -> item.id !in currentSnapshot.subscriptions }
                }
                val snapshot = refreshRawSubscriptions(
                    items = missingItems,
                    previous = currentSnapshot ?: SubscriptionSnapshot(),
                )
                entries = buildSubsEntries(items, snapshot.subscriptions)
                if (entries.isNotEmpty() && !NetworkUtils.isAvailable()) {
                    result = SubscriptionResult.Failure("网络不可用")
                    return@withStateLock
                }
            }
            if (result is SubscriptionResult.Failure) return@withContext result
            if (entries.isEmpty()) {
                return@withContext SubscriptionResult.Success("暂无更新")
            }
            // 并行下载在锁外完成, 锁内只提交仍有效的条目
            LogUtils.d("开始检测更新")
            val semaphore = Semaphore(REFRESH_FETCH_PARALLELISM)
            val fetched = coroutineScope {
                entries.map { entry ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            entry to runCatching { fetchUpdate(entry) }
                        }
                    }
                }.awaitAll()
            }
            updateMutex.withStateLock {
                val currentItems = DbSet.subsItemDao.queryAll().associateBy { it.id }
                var successCount = 0
                fetched.forEach { (entry, fetchResult) ->
                    val currentItem = currentItems[entry.subsItem.id]
                    val currentSubscription = snapshotFlow.value.value
                        ?.subscriptions
                        ?.get(entry.subsItem.id)
                    // 下载期间条目可能被删除、换链接或编辑，旧结果不能覆盖新状态
                    if (
                        currentItem == null ||
                        currentItem.updateUrl != entry.subsItem.updateUrl ||
                        currentSubscription !== entry.subscription
                    ) {
                        return@forEach
                    }
                    val fetchedUpdate = fetchResult.getOrElse { e ->
                        val error = (e as? Exception) ?: Exception(e)
                        setUpdateError(entry.subsItem.id, error)
                        LogUtils.d("检测更新失败", e.message)
                        return@forEach
                    }
                    if (fetchedUpdate != null) {
                        try {
                            saveLocked(fetchedUpdate.subscription)
                            DbSet.subsItemDao.updateConditionalHeaders(
                                id = entry.subsItem.id,
                                etag = fetchedUpdate.etag,
                                lastModified = fetchedUpdate.lastModified,
                            )
                            successCount++
                        } catch (e: Exception) {
                            setUpdateError(entry.subsItem.id, e)
                            LogUtils.d("保存更新失败", e.message)
                        }
                    } else {
                        clearUpdateError(entry.subsItem.id)
                    }
                }
                result = SubscriptionResult.Success(
                    if (successCount > 0) "更新 $successCount 条订阅" else "暂无更新",
                )
                LogUtils.d("结束检测更新")
            }
            result
        } finally {
            exitInFlight()
        }
    }

    private suspend fun saveLocked(
        subscription: RawSubscription,
        newItem: SubsItem? = null,
        insertItem: Boolean = false,
    ) {
        val id = subscription.id
        val snapshot = snapshotFlow.value.value
            ?: refreshRawSubscriptions(
                items = DbSet.subsItemDao.queryAll(),
                previous = SubscriptionSnapshot(),
            )
        val file = subsFolder.resolve("$id.json")
        val backupFile = File("${file.absolutePath}.prev")
        var backupMade = false
        if (file.exists()) {
            backupFile.delete()
            file.copyTo(backupFile, overwrite = true)
            backupMade = true
        }
        try {
            writeAtomic(file) { output -> json.encodeToStream(subscription, output) }
            DbSet.withTransaction {
                if (newItem != null) {
                    if (insertItem) {
                        DbSet.subsItemDao.insert(newItem)
                    } else {
                        DbSet.subsItemDao.update(newItem)
                    }
                }
                DbSet.subsItemDao.updateMtime(id, System.currentTimeMillis())
                val previousSubscription = snapshot.subscriptions[id]
                if (previousSubscription == null ||
                    groupKeySignature(previousSubscription) != groupKeySignature(subscription)
                ) {
                    cleanupConfigs(id, subscription)
                }
            }
        } catch (e: Exception) {
            runCatching {
                if (backupMade) {
                    Files.move(
                        backupFile.toPath(),
                        file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                } else {
                    AtomicFile(file).delete()
                }
            }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
        backupFile.delete()
        snapshotFlow.value = Loadable.Ready(snapshot.copy(
            subscriptions = snapshot.subscriptions.toMutableMap().apply {
                set(id, subscription)
            },
            loadErrors = snapshot.loadErrors.toMutableMap().apply { remove(id) },
            updateErrors = snapshot.updateErrors.toMutableMap().apply { remove(id) },
        ))
        LogUtils.d("更新订阅文件:id=$id,name=${subscription.name}")
    }

    private fun filterSplashGroups(subscription: RawSubscription): RawSubscription {
        var changed = false
        val globalGroups = subscription.globalGroups.filter { g ->
            val keep = g.name.startsWith(SPLASH_GROUP_NAME_PREFIX)
            changed = changed || !keep
            keep
        }
        val apps = subscription.apps.mapNotNull { app ->
            val groups = app.groups.filter { g ->
                val keep = g.name.startsWith(SPLASH_GROUP_NAME_PREFIX)
                changed = changed || !keep
                keep
            }
            when {
                groups.isEmpty() -> {
                    changed = true
                    null
                }

                groups.size == app.groups.size -> app
                else -> {
                    changed = true
                    app.copy(groups = groups)
                }
            }
        }
        if (!changed) return subscription
        return subscription.copy(
            globalGroups = globalGroups,
            apps = apps,
        )
    }

    private fun writeAtomic(file: File, write: (FileOutputStream) -> Unit) {
        val atomicFile = AtomicFile(file)
        var output: FileOutputStream? = null
        try {
            output = atomicFile.startWrite()
            write(output)
            atomicFile.finishWrite(output)
        } catch (e: Exception) {
            atomicFile.failWrite(output)
            throw e
        }
    }

    private fun groupKeySignature(
        subscription: RawSubscription,
    ): Pair<Set<Int>, Map<String, Set<Int>>> =
        subscription.globalGroups.map { it.key }.toHashSet() to
            subscription.apps.associate { app -> app.id to app.groups.map { it.key }.toHashSet() }

    private fun load(id: Long): RawSubscription {
        val file = subsFolder.resolve("$id.json")
        if (!file.exists()) error("订阅文件不存在")
        val subscription = try {
            RawSubscription.parse(file.readText(), json5 = false)
        } catch (e: Exception) {
            throw Exception("订阅文件解析失败", e)
        }
        if (subscription.id != id) error("订阅文件id不一致")
        return subscription
    }

    private suspend fun refreshRawSubscriptions(
        items: List<SubsItem>,
        previous: SubscriptionSnapshot = snapshotFlow.value.value ?: SubscriptionSnapshot(),
    ): SubscriptionSnapshot = coroutineScope {
        val loaded = items.map { item ->
            async(Dispatchers.Default) {
                item.id to runCatching { load(item.id) }
            }
        }.awaitAll()
        val subscriptions = previous.subscriptions.toMutableMap()
        val errors = previous.loadErrors.toMutableMap()
        loaded.forEach { (id, result) ->
            result.onSuccess { subscription ->
                subscriptions[id] = subscription
                errors.remove(id)
            }.onFailure { e ->
                errors[id] = (e as? Exception) ?: Exception(e)
            }
        }
        val nextSnapshot = previous.copy(
            subscriptions = subscriptions,
            loadErrors = errors,
        )
        snapshotFlow.value = Loadable.Ready(nextSnapshot)
        nextSnapshot
    }

    private fun clearUpdateError(id: Long) = updateUpdateError(id, null)

    private fun setUpdateError(id: Long, error: Exception) = updateUpdateError(id, error)

    private fun updateUpdateError(id: Long, error: Exception?) {
        snapshotFlow.update { state ->
            val snapshot = state.value ?: return@update state
            val current = snapshot.updateErrors[id]
            if (error == null && current == null) return@update state
            if (error != null && current === error) return@update state
            Loadable.Ready(snapshot.copy(
                updateErrors = snapshot.updateErrors.toMutableMap().apply {
                    if (error == null) {
                        remove(id)
                    } else {
                        set(id, error)
                    }
                },
            ))
        }
    }

    private fun requireSnapshot(id: Long): SubscriptionSnapshot {
        return when (val state = snapshotFlow.value) {
            Loadable.Loading -> error("订阅尚未加载: $id")
            is Loadable.Failure -> throw state.cause
            is Loadable.Ready -> state.value
        }
    }

    private suspend fun cleanupConfigs(id: Long, subscription: RawSubscription): Int {
        val globalKeys = subscription.globalGroups.map { it.key }.toHashSet()
        val appKeys = subscription.apps.associate { app ->
            app.id to app.groups.map { it.key }.toHashSet()
        }
        val configs = DbSet.subsConfigDao.querySubsItemConfig(listOf(id))
        val obsolete = configs.filter { config ->
            when (config.type) {
                SubsConfig.AppGroupType -> appKeys[config.appId]?.contains(config.groupKey) != true
                SubsConfig.GlobalGroupType -> config.groupKey !in globalKeys
                else -> false
            }
        }
        if (obsolete.isNotEmpty()) {
            DbSet.subsConfigDao.delete(*obsolete.toTypedArray())
            LogUtils.d("清理已移除规则配置", "subsId=$id, delete=${obsolete.size}")
        }
        val validAppIds = subscription.apps.map { it.id }.toHashSet()
        val obsoleteAppConfigs = DbSet.appConfigDao.querySubsItemConfig(listOf(id))
            .filter { it.appId !in validAppIds }
        if (obsoleteAppConfigs.isNotEmpty()) {
            DbSet.appConfigDao.delete(*obsoleteAppConfigs.toTypedArray())
            LogUtils.d("清理已移除应用配置", "subsId=$id, delete=${obsoleteAppConfigs.size}")
        }
        return obsolete.size
    }

    private data class FetchedUpdate(
        val subscription: RawSubscription,
        val etag: String?,
        val lastModified: String?,
    )

    private suspend fun fetchUpdate(entry: SubsEntry): FetchedUpdate? {
        val item = entry.subsItem
        val current = entry.subscription
        if (item.updateUrl == null) return null
        val checkUrl = entry.checkUpdateUrl
        if (checkUrl != null && current != null) {
            try {
                val version = json.decodeFromJson5String<SubsVersion>(
                    downloadText(checkUrl, MAX_VERSION_BYTES).text,
                )
                if (version.id == current.id && version.version <= current.version) return null
            } catch (e: Exception) {
                LogUtils.d("快速检测更新失败", item, e.message)
            }
        }
        val updateUrl = current?.updateUrl ?: item.updateUrl
        val conditionalHeaders = if (updateUrl == item.updateUrl) {
            buildMap {
                item.etag?.let { put("If-None-Match", it) }
                item.lastModified?.let { put("If-Modified-Since", it) }
            }
        } else {
            emptyMap()
        }
        val downloaded = try {
            downloadText(updateUrl, MAX_SUBSCRIPTION_BYTES, conditionalHeaders)
        } catch (e: Exception) {
            throw Exception("请求更新链接失败", e)
        }
        if (downloaded.statusCode == 304) return null
        val etag = downloaded.etag
        val lastModified = downloaded.lastModified
        val text = downloaded.text
        val parsed = try {
            RawSubscription.parse(text)
        } catch (e: Exception) {
            throw Exception("解析文本失败", e)
        }
        if (parsed.id != item.id) {
            error("新id=${parsed.id}不匹配旧id=${item.id}")
        }
        if (current != null && parsed.version <= current.version) {
            LogUtils.d(
                "版本号不满足条件:id=${item.id}",
                "${current.version} -> ${parsed.version}",
            )
            return null
        }
        val subscription = filterSplashGroups(parsed)
        return FetchedUpdate(subscription, etag, lastModified)
    }
}
