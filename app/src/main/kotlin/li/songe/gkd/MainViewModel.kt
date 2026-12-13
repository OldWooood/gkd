package li.songe.gkd

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import kotlinx.coroutines.Dispatchers
import li.songe.gkd.a11y.accessRestrictedSettingsShowFlow
import li.songe.gkd.a11y.useA11yServiceEnabledFlow
import li.songe.gkd.a11y.useEnabledA11yServicesFlow
import li.songe.gkd.data.RawSubscription
import li.songe.gkd.permission.PermissionStates
import li.songe.gkd.service.A11yService
import li.songe.gkd.ui.PrivilegeServiceRoute
import li.songe.gkd.ui.component.DialogRequests
import li.songe.gkd.ui.component.RuleGroupState
import li.songe.gkd.ui.component.ShowGroupState
import li.songe.gkd.ui.component.SubsLinkDialogState
import li.songe.gkd.ui.component.SubsSheetState
import li.songe.gkd.ui.component.TextDialogState
import li.songe.gkd.ui.home.HomeRoute
import li.songe.gkd.ui.share.BaseViewModel
import li.songe.gkd.ui.share.ActivityResultRequests
import li.songe.gkd.util.DefaultSimpleLifeImpl
import li.songe.gkd.util.LogUtils
import li.songe.gkd.util.OnSimpleLife
import li.songe.gkd.util.ShortUrlSet
import li.songe.gkd.util.ThrottleTimer
import li.songe.gkd.util.UpdateStatus
import li.songe.gkd.util.appIconMapFlow
import li.songe.gkd.util.clearCache
import li.songe.gkd.util.launchTry
import li.songe.gkd.util.openUri
import li.songe.gkd.util.runMainPost
import li.songe.gkd.util.toast

class MainViewModel : BaseViewModel(), OnSimpleLife by DefaultSimpleLifeImpl() {
    init {
        LogUtils.d("MainViewModel:init")
        addCloseable {
            LogUtils.d("MainViewModel:close")
        }
    }

    override val scope get() = super.scope

    val activityResults = ActivityResultRequests()

    val backStack: NavBackStack<NavKey> = NavBackStack(HomeRoute)
    val topRoute get() = backStack.last()

    private val backThrottleTimer = ThrottleTimer()

    fun popPage(loc: String = "") = runMainPost {
        if (backThrottleTimer.expired() && backStack.size > 1) {
            val old = backStack.last()
            backStack.removeAt(backStack.lastIndex)
            LogUtils.d("popPage", "$old -> ${backStack.last()}", loc = loc)
        }
    }

    fun navigatePage(
        navKey: NavKey,
        replaced: Boolean = false,
        loc: String = "",
    ) = runMainPost {
        if (navKey is PrivilegeServiceRoute &&
            accessRestrictedSettingsShowFlow.value &&
            !A11yService.isRunning.value
        ) {
            toast("请重新授权以解除限制")
            accessRestrictedSettingsShowFlow.value = false
        }
        if (navKey != backStack.last()) {
            val old = backStack.last()
            if (replaced) {
                backStack[backStack.lastIndex] = navKey
            } else {
                backStack.add(navKey)
            }
            LogUtils.d("navigatePage", "$old -> ${backStack.last()}", loc = loc)
        }
    }

    fun openWebPage(url: String) = openUri(url)

    val dialogRequests = DialogRequests()

    val updateStatus = UpdateStatus(scope)

    val subsLinkDialog = SubsLinkDialogState(
        onOpenHelp = { openWebPage(ShortUrlSet.URL5) },
        requestLocalNetworkPermission = {
            PermissionStates.localNetwork.updateAndGet().also { granted ->
                if (!granted) toast("未授予本地网络权限, 请先连接特权服务")
            }
        },
    )

    val subsSheet = SubsSheetState()

    val ruleGroupState = RuleGroupState(this)

    fun showRuleGroup(
        subscriptionId: Long,
        appId: String?,
        group: RawSubscription.RawGroupProps,
        pageAppId: String? = appId,
    ) {
        ruleGroupState.showGroup(
            ShowGroupState(
                subsId = subscriptionId,
                appId = if (group is RawSubscription.RawAppGroup) appId else null,
                groupKey = group.key,
                pageAppId = pageAppId,
            ),
        )
    }

    val textDialog = TextDialogState()

    fun openUrl(url: String) {
        textDialog.showUrl(url)
    }

    private val a11yServicesFlow = useEnabledA11yServicesFlow()
    val a11yServiceEnabledFlow = useA11yServiceEnabledFlow(a11yServicesFlow)

    init {
        // preload
        appIconMapFlow.value
        scope.launchTry(Dispatchers.IO) {
            // 每次进入删除缓存
            clearCache()
        }

        if (updateStatus.canRecheck) {
            updateStatus.checkUpdate()
        }

        // for OnSimpleLife
        onCreated()
        addCloseable { onDestroyed() }
    }
}
