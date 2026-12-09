package li.songe.gkd.ui.share

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import li.songe.gkd.data.AppInfo
import li.songe.gkd.data.RawSubscription
import li.songe.gkd.db.DbSet
import li.songe.gkd.store.SettingsStore
import li.songe.gkd.store.blockMatchAppListFlow
import li.songe.gkd.store.storeFlow
import li.songe.gkd.util.AppGroupOption
import li.songe.gkd.util.AppSortOption
import li.songe.gkd.util.appInfoMapFlow
import li.songe.gkd.util.collator

fun BaseViewModel.subsAppActionOrderMapState(
    subsId: Long,
): StateFlow<Loadable<Map<String, Int>>> =
    DbSet.actionLogDao.queryLatestUniqueAppIds(subsId).map { appIds ->
        appIds.mapIndexed { index, appId -> appId to index }.toMap()
    }.stateLoadable()

fun BaseViewModel.useSubsAppFilter(
    appsFlow: Flow<List<RawSubscription.RawApp>>,
    appGroupType: (SettingsStore) -> Int,
    sortType: (SettingsStore) -> AppSortOption,
    showBlockApps: (SettingsStore) -> Boolean,
    appActionOrderMapState: StateFlow<Loadable<Map<String, Int>>>,
): Flow<List<RawSubscription.RawApp>> {
    val filterInputsFlow = combine(
        appInfoMapFlow,
        storeFlow,
        appActionOrderMapState,
        blockMatchAppListFlow,
    ) { appMap, settings, appActionOrderMap, blockSet ->
        SubsAppFilterInputs(
            appMap = appMap,
            settings = settings,
            appActionOrderMap = appActionOrderMap.value.orEmpty(),
            blockSet = blockSet,
        )
    }
    return combine(appsFlow, filterInputsFlow) { apps, inputs ->
        filterSubsApps(
            apps = apps,
            appMap = inputs.appMap,
            settings = inputs.settings,
            appActionOrderMap = inputs.appActionOrderMap,
            blockSet = inputs.blockSet,
            appGroupType = appGroupType,
            sortType = sortType,
            showBlockApps = showBlockApps,
        )
    }.flowOn(Dispatchers.Default)
}

private data class SubsAppFilterInputs(
    val appMap: Map<String, AppInfo>,
    val settings: SettingsStore,
    val appActionOrderMap: Map<String, Int>,
    val blockSet: Set<String>,
)

fun filterSubsApps(
    apps: List<RawSubscription.RawApp>,
    appMap: Map<String, AppInfo>,
    settings: SettingsStore,
    appActionOrderMap: Map<String, Int>,
    blockSet: Set<String>,
    appGroupType: (SettingsStore) -> Int,
    sortType: (SettingsStore) -> AppSortOption,
    showBlockApps: (SettingsStore) -> Boolean,
): List<RawSubscription.RawApp> {
    var result = apps.sortedWith { a, b ->
        // 默认顺序: 已安装(有名字->无名字)->未安装(有名字(来自订阅)->无名字)
        val x = appMap[a.id]?.name ?: a.name?.let { "\uFFFF" + it }
        ?: ("\uFFFF\uFFFF" + a.id)
        val y = appMap[b.id]?.name ?: b.name?.let { "\uFFFF" + it }
        ?: ("\uFFFF\uFFFF" + b.id)
        collator.compare(x, y)
    }
    result = when (sortType(settings)) {
        AppSortOption.ByActionTime -> {
            result.sortedBy { appActionOrderMap[it.id] ?: Int.MAX_VALUE }
        }

        AppSortOption.ByAppName -> result

        // 无访问次数数据源, 保持默认名称顺序
        AppSortOption.ByUsedTime -> result
    }
    val groupType = appGroupType(settings)
    result = when {
        groupType == 0 -> emptyList()
        AppGroupOption.allObjects.all { it.include(groupType) } -> result
        else -> result.filter { app ->
            val appInfo = appMap[app.id]
            when {
                appInfo == null -> AppGroupOption.UnInstalledGroup.include(groupType)
                appInfo.isSystem -> AppGroupOption.SystemGroup.include(groupType)
                else -> AppGroupOption.UserGroup.include(groupType)
            }
        }
    }
    if (!showBlockApps(settings)) {
        result = result.filterNot { it.id in blockSet }
    }
    return result
}
