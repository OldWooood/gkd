package li.songe.gkd.util

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import li.songe.gkd.appScope
import li.songe.gkd.ui.share.Loadable
import li.songe.gkd.data.AppConfig
import li.songe.gkd.data.AppInfo
import li.songe.gkd.data.AppRule
import li.songe.gkd.data.GlobalRule
import li.songe.gkd.data.RawSubscription
import li.songe.gkd.data.ResolvedAppGroup
import li.songe.gkd.data.ResolvedGlobalGroup
import li.songe.gkd.data.SPLASH_GROUP_NAME_PREFIX
import li.songe.gkd.data.SubsConfig
import li.songe.gkd.data.SubsItem
import li.songe.gkd.db.DbSet
import java.net.URI

val subsItemsFlow by lazy {
    DbSet.subsItemDao.query()
        .map<List<SubsItem>, Loadable<List<SubsItem>>> { Loadable.Ready(it) }
        .catch { emit(Loadable.Failure(it)) }
        .stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}

private fun getCheckUpdateUrl(
    subsItem: SubsItem,
    subscription: RawSubscription?,
): String? {
    val checkUpdateUrl = subscription?.checkUpdateUrl ?: return null
    val updateUrl = subscription.updateUrl ?: subsItem.updateUrl ?: return checkUpdateUrl
    try {
        return URI(updateUrl).resolve(checkUpdateUrl).toString()
    } catch (e: Exception) {
        e.printStackTrace()
    }
    return null
}

sealed class SubsEntryType {
    abstract val subsItem: SubsItem
    abstract val subscription: RawSubscription?
    val checkUpdateUrl by lazy { getCheckUpdateUrl(subsItem, subscription) }
}

data class SubsEntry(
    override val subsItem: SubsItem,
    override val subscription: RawSubscription?,
) : SubsEntryType()

data class UsedSubsEntry(
    override val subsItem: SubsItem,
    override val subscription: RawSubscription,
) : SubsEntryType()

val subsMapFlow by lazy {
    SubscriptionStore.snapshotFlow.map { snapshot ->
        when (snapshot) {
            Loadable.Loading -> Loadable.Loading
            is Loadable.Failure -> snapshot
            is Loadable.Ready -> Loadable.Ready(snapshot.value.subscriptions)
        }
    }.stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}
val subsLoadErrorsFlow by lazy {
    SubscriptionStore.snapshotFlow.map { snapshot ->
        when (snapshot) {
            Loadable.Loading -> Loadable.Loading
            is Loadable.Failure -> snapshot
            is Loadable.Ready -> Loadable.Ready(snapshot.value.loadErrors)
        }
    }.stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}
val subsRefreshErrorsFlow by lazy {
    SubscriptionStore.snapshotFlow.map { snapshot ->
        when (snapshot) {
            Loadable.Loading -> Loadable.Loading
            is Loadable.Failure -> snapshot
            is Loadable.Ready -> Loadable.Ready(snapshot.value.updateErrors)
        }
    }.stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}

val latestRecordFlow by lazy {
    DbSet.actionLogDao.queryLatest().stateIn(appScope, SharingStarted.Eagerly, null)
}
val latestRecordDescFlow by lazy {
    combine(
        latestRecordFlow,
        subsMapFlow,
        appInfoMapFlow,
    ) { record, subsMapState, appMap ->
        if (record == null) return@combine null
        val subsMap = (subsMapState as? Loadable.Ready)?.value ?: emptyMap()
        val isAppRule = record.groupType == SubsConfig.AppGroupType
        val groupName = if (isAppRule) {
            subsMap[record.subsId]?.apps?.find { a -> a.id == record.appId }?.groups?.find { g -> g.key == record.groupKey }?.name
        } else {
            subsMap[record.subsId]?.globalGroups?.find { g -> g.key == record.groupKey }?.name
        }
        val appName = appMap[record.appId]?.name
        val appShowName = appName ?: record.appId
        if (groupName != null) {
            if (groupName.startsWith(appShowName)) {
                groupName
            } else {
                if (isAppRule) {
                    "$appShowName/$groupName"
                } else {
                    "$groupName/$appShowName"
                }
            }
        } else {
            appShowName
        }
    }.stateIn(appScope, SharingStarted.Eagerly, null)
}

fun buildSubsEntries(
    items: List<SubsItem>,
    subscriptions: Map<Long, RawSubscription>,
): List<SubsEntry> = items.map { item ->
    SubsEntry(
        subsItem = item,
        subscription = subscriptions[item.id],
    )
}

fun buildUsedSubsEntries(entries: List<SubsEntry>): List<UsedSubsEntry> =
    entries.mapNotNull { entry ->
        entry.subscription?.takeIf { entry.subsItem.enable && it.hasRule }?.let { subscription ->
            UsedSubsEntry(entry.subsItem, subscription)
        }
    }

val subsEntriesFlow by lazy {
    combine(
        subsItemsFlow,
        subsMapFlow,
    ) { subsItemsState, subsIdToRawState ->
        when {
            subsItemsState is Loadable.Failure -> subsItemsState
            subsIdToRawState is Loadable.Failure -> subsIdToRawState
            subsItemsState is Loadable.Ready && subsIdToRawState is Loadable.Ready ->
                Loadable.Ready(buildSubsEntries(subsItemsState.value, subsIdToRawState.value))

            else -> Loadable.Loading
        }
    }.stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}

val usedSubsEntriesFlow by lazy {
    subsEntriesFlow.map { state ->
        when (state) {
            Loadable.Loading -> Loadable.Loading
            is Loadable.Failure -> state
            is Loadable.Ready -> Loadable.Ready(buildUsedSubsEntries(state.value))
        }
    }.stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}

fun getGroupEnable(
    group: RawSubscription.RawGroupProps,
    subsConfig: SubsConfig?,
): Boolean = group.valid && (subsConfig?.enable ?: group.enable ?: true)

data class RuleSummary(
    val globalRules: List<GlobalRule> = emptyList(),
    val globalGroups: List<ResolvedGlobalGroup> = emptyList(),
    val appIdToRules: Map<String, List<AppRule>> = emptyMap(),
    val appIdToGroups: Map<String, List<RawSubscription.RawAppGroup>> = emptyMap(),
    val appIdToAllGroups: Map<String, List<ResolvedAppGroup>> = emptyMap(),
) {
    val appSize = appIdToRules.keys.size
    val appGroupSize = appIdToGroups.values.sumOf { s -> s.size }

    val numText = if (globalGroups.size + appGroupSize > 0) {
        if (globalGroups.isNotEmpty()) {
            "${globalGroups.size}全局" + if (appGroupSize > 0) {
                "/"
            } else {
                ""
            }
        } else {
            ""
        } + if (appGroupSize > 0) {
            "${appSize}应用/${appGroupSize}规则"
        } else {
            ""
        }
    } else {
        EMPTY_RULE_TIP
    }
}

val ruleSummaryFlow by lazy {
    combine(
        usedSubsEntriesFlow,
        appInfoMapFlow,
        DbSet.appConfigDao.queryUsedList(),
        DbSet.subsConfigDao.queryUsedList(),
    ) { subsEntriesState, appInfoCache, appConfigs, subsConfigs ->
        when (subsEntriesState) {
            Loadable.Loading -> Loadable.Loading
            is Loadable.Failure -> subsEntriesState
            is Loadable.Ready -> Loadable.Ready(
                buildRuleSummary(subsEntriesState.value, appInfoCache, appConfigs, subsConfigs)
            )
        }
    }.flowOn(Dispatchers.Default).stateIn(appScope, SharingStarted.Eagerly, Loadable.Loading)
}

private fun buildRuleSummary(
    subsEntries: List<UsedSubsEntry>,
    appInfoCache: Map<String, AppInfo>,
    appConfigs: List<AppConfig>,
    subsConfigs: List<SubsConfig>,
): RuleSummary {
        val globalConfigBySubs = subsConfigs
            .filter { c -> c.type == SubsConfig.GlobalGroupType }
            .groupBy({ it.subsId }, { it })
            .mapValues { (_, list) -> list.associateBy { it.groupKey } }
        val appConfigBySubs = appConfigs
            .groupBy({ it.subsId }, { it })
            .mapValues { (_, list) -> list.associateBy { it.appId } }
        val groupConfigBySubsApp = subsConfigs
            .filter { c -> c.type == SubsConfig.AppGroupType }
            .groupBy({ it.subsId }, { it })
            .mapValues { (_, bySubs) ->
                bySubs.groupBy({ it.appId }, { it })
                    .mapValues { (_, list) -> list.associateBy { it.groupKey } }
            }
        val appRules = HashMap<String, MutableList<AppRule>>()
        val appGroups = HashMap<String, List<RawSubscription.RawAppGroup>>()
        val appAllGroups =
            HashMap<String, List<ResolvedAppGroup>>()
        val globalRules = mutableListOf<GlobalRule>()
        val globalGroups = mutableListOf<ResolvedGlobalGroup>()
        subsEntries.forEach { (subsItem, rawSubs) ->
            // global scope
            val globalConfigByKey = globalConfigBySubs[subsItem.id] ?: emptyMap()
            val subGlobalGroupToRules =
                mutableMapOf<RawSubscription.RawGlobalGroup, List<GlobalRule>>()
            rawSubs.globalGroups.filter { g ->
                // fork 仅保留开屏广告规则
                g.name.startsWith(SPLASH_GROUP_NAME_PREFIX) &&
                        (globalConfigByKey[g.key]?.enable
                            ?: g.enable ?: true) && g.valid
            }.forEach { groupRaw ->
                val config = globalConfigByKey[groupRaw.key]
                val g = ResolvedGlobalGroup(
                    group = groupRaw,
                    subscription = rawSubs,
                    subsItem = subsItem,
                    config = config
                )
                globalGroups.add(g)
                val subRules = groupRaw.rules.map { ruleRaw ->
                    GlobalRule(
                        rule = ruleRaw,
                        g = g,
                        appInfoCache = appInfoCache,
                    )
                }
                subGlobalGroupToRules[groupRaw] = subRules
                globalRules.addAll(subRules)
            }
            subGlobalGroupToRules.values.forEach {
                it.forEach { r ->
                    r.groupToRules = subGlobalGroupToRules
                }
            }
            subGlobalGroupToRules.clear()

            // app scope
            val appConfigByAppId = appConfigBySubs[subsItem.id] ?: emptyMap()
            rawSubs.apps.filter { appRaw ->
                // 筛选 当前启用的 app 订阅规则
                appRaw.groups.isNotEmpty() && (appConfigByAppId[appRaw.id]?.enable
                    ?: (appInfoCache[appRaw.id] != null))
            }.forEach { appRaw ->
                val subAppGroups = mutableListOf<RawSubscription.RawAppGroup>()
                val appGroupConfigByKey =
                    groupConfigBySubsApp[subsItem.id]?.get(appRaw.id) ?: emptyMap()
                val subAppGroupToRules = mutableMapOf<RawSubscription.RawAppGroup, List<AppRule>>()
                val groupAndEnables = appRaw.groups.map { group ->
                    val config = appGroupConfigByKey[group.key]
                    val enable = getGroupEnable(group, config) && group.valid
                    ResolvedAppGroup(
                        group = group,
                        subscription = rawSubs,
                        subsItem = subsItem,
                        config = config,
                        app = appRaw,
                        enable = enable,
                    )
                }
                appAllGroups[appRaw.id] = (appAllGroups[appRaw.id] ?: emptyList()) + groupAndEnables
                groupAndEnables.forEach { g ->
                    // fork 仅保留开屏广告规则
                    if (g.enable && g.group.name.startsWith(SPLASH_GROUP_NAME_PREFIX)) {
                        subAppGroups.add(g.group)
                        val subRules = g.group.rules.map { ruleRaw ->
                            AppRule(
                                rule = ruleRaw,
                                g = g,
                                appInfo = appInfoCache[appRaw.id]
                            )
                        }.filter { r -> r.enable }
                        subAppGroupToRules[g.group] = subRules
                        if (subRules.isNotEmpty()) {
                            val rules = appRules[appRaw.id] ?: mutableListOf()
                            appRules[appRaw.id] = rules
                            rules.addAll(subRules)
                        }
                    }
                }
                if (subAppGroups.isNotEmpty()) {
                    appGroups[appRaw.id] = subAppGroups
                }
                subAppGroupToRules.values.forEach {
                    it.forEach { r ->
                        r.groupToRules = subAppGroupToRules
                    }
                }
            }
        }
        return RuleSummary(
            globalRules = globalRules,
            globalGroups = globalGroups,
            appIdToRules = appRules,
            appIdToGroups = appGroups,
            appIdToAllGroups = appAllGroups
        )
}

fun getSubsStatus(ruleSummary: RuleSummary, count: Long): String {
    return if (count > 0) {
        "${ruleSummary.numText}/${count}触发"
    } else {
        ruleSummary.numText
    }
}
