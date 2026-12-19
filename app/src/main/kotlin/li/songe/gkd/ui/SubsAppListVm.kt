package li.songe.gkd.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import li.songe.gkd.MainViewModel
import li.songe.gkd.data.AppConfig
import li.songe.gkd.data.AppInfo
import li.songe.gkd.data.RawSubscription
import li.songe.gkd.data.SubsConfig
import li.songe.gkd.db.DbSet
import li.songe.gkd.store.storeFlow
import li.songe.gkd.ui.share.BaseViewModel
import li.songe.gkd.ui.share.subsAppActionOrderMapState
import li.songe.gkd.ui.share.useSubsAppFilter
import li.songe.gkd.util.AppSortOption
import li.songe.gkd.util.appInfoMapFlow
import li.songe.gkd.util.findOption
import li.songe.gkd.util.getGroupEnable

data class SubsAppListUiItem(
    val app: RawSubscription.RawApp,
    val appInfo: AppInfo?,
    val appConfig: AppConfig?,
    val enableSize: Int,
)

data class SubsAppListUiState(
    val apps: List<SubsAppListUiItem>,
    val showAllApps: Boolean,
    val switchEnabled: Boolean = true,
)

class SubsAppListVm(
    val route: SubsAppListRoute,
    private val mainVm: MainViewModel,
) : BaseViewModel() {

    private val subscription = requiredSubscription(route.subsItemId)

    private val appConfigsFlow = DbSet.appConfigDao.queryAppTypeConfig(route.subsItemId)

    private val groupSubsConfigsFlow =
        DbSet.subsConfigDao.querySubsGroupTypeConfig(route.subsItemId)

    val searchStrFlow: StateFlow<String>
        field = MutableStateFlow("")
    val showSearchBarFlow: StateFlow<Boolean>
        field = MutableStateFlow(false)
    private val debounceSearchStr = searchStrFlow.debounce(200)
    private val appActionOrderMapState = subsAppActionOrderMapState(route.subsItemId)

    val uiState = subscription.buildUiState { rawSubscription ->
        val sortedAppsFlow = useSubsAppFilter(
            appsFlow = flowOf(rawSubscription.apps),
            appGroupType = { it.subsAppGroupType },
            sortType = { AppSortOption.objects.findOption(it.subsAppSort) },
            showBlockApps = { it.subsAppShowBlock },
            appActionOrderMapState = appActionOrderMapState,
        )
        combine(
            sortedAppsFlow,
            appInfoMapFlow,
            debounceSearchStr,
            appConfigsFlow,
            groupSubsConfigsFlow,
        ) { apps, appMap, searchStr, appConfigs, groupSubsConfigs ->
            buildUiState(rawSubscription, apps, appMap, searchStr, appConfigs, groupSubsConfigs)
        }.flowOn(Dispatchers.Default)
    }

    private fun buildUiState(
        rawSubscription: RawSubscription,
        apps: List<RawSubscription.RawApp>,
        appMap: Map<String, AppInfo>,
        searchStr: String,
        appConfigs: List<AppConfig>,
        groupSubsConfigs: List<SubsConfig>,
    ): SubsAppListUiState {
        val query = searchStr.trim()
        val filteredApps = if (query.isEmpty()) {
            apps
        } else {
            val byInstalledName = mutableListOf<RawSubscription.RawApp>()
            val byRawName = mutableListOf<RawSubscription.RawApp>()
            val byId = mutableListOf<RawSubscription.RawApp>()
            for (app in apps) {
                val appInfo = appMap[app.id]
                when {
                    appInfo?.name?.contains(query, true) == true ->
                        byInstalledName.add(app)

                    appInfo == null && app.name?.contains(query, true) == true ->
                        byRawName.add(app)

                    app.id.contains(query, true) -> byId.add(app)
                }
            }
            byInstalledName + byRawName + byId
        }
        val appConfigMap = appConfigs.associateBy { it.appId }
        val groupConfigByApp = groupSubsConfigs
            .groupBy { it.appId }
            .mapValues { (_, list) -> list.associateBy { it.groupKey } }
        val items = filteredApps.map { app ->
            val configByGroupKey = groupConfigByApp[app.id] ?: emptyMap()
            SubsAppListUiItem(
                app = app,
                appInfo = appMap[app.id],
                appConfig = appConfigMap[app.id],
                enableSize = app.groups.count { group ->
                    getGroupEnable(group, configByGroupKey[group.key])
                },
            )
        }
        return SubsAppListUiState(
            apps = items,
            showAllApps = rawSubscription.apps.size == apps.size,
        )
    }

    fun setSearchText(value: String) {
        searchStrFlow.value = value
    }

    fun setSearchBarVisible(visible: Boolean) {
        showSearchBarFlow.value = visible
        if (!visible) {
            searchStrFlow.value = ""
        }
    }

    fun setSortType(value: AppSortOption) {
        storeFlow.update { it.copy(subsAppSort = value.value) }
    }

    fun setAppGroupType(value: Int) {
        storeFlow.update { it.copy(subsAppGroupType = value) }
    }

    fun toggleShowBlockApps() {
        storeFlow.update { it.copy(subsAppShowBlock = !it.subsAppShowBlock) }
    }

    suspend fun setAppEnabled(appId: String, enabled: Boolean) {
        val currentConfig = appConfigsFlow.first().find { it.appId == appId }
        val newConfig = currentConfig?.copy(enable = enabled) ?: AppConfig(
            enable = enabled,
            subsId = route.subsItemId,
            appId = appId,
        )
        DbSet.appConfigDao.insert(newConfig)
    }
}
