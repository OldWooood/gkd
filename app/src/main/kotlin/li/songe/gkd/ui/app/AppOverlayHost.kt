package li.songe.gkd.ui.app

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import li.songe.gkd.a11y.accessRestrictedSettingsShowFlow
import li.songe.gkd.service.A11yService
import li.songe.gkd.ui.PrivilegeServiceRoute
import li.songe.gkd.ui.component.AppAlertDialog
import li.songe.gkd.ui.component.TermsAcceptDialog
import li.songe.gkd.ui.share.LocalMainViewModel

@Composable
fun AppOverlayHost() {
    val mainVm = LocalMainViewModel.current
    if (!mainVm.termsAcceptedFlow.collectAsStateWithLifecycle().value) {
        TermsAcceptDialog()
    } else {
        // Sheet
        mainVm.subsSheet.Render()

        // Dialog
        AccessRestrictedSettingsDlg()
        mainVm.dialogRequests.Render()
        mainVm.updateStatus?.UpgradeDialog()
        mainVm.subsLinkDialog.Render()
        mainVm.ruleGroupState.Render()
        mainVm.textDialog.Render()
    }
}

@Composable
private fun AccessRestrictedSettingsDlg() {
    val a11yRunning by A11yService.isRunning.collectAsStateWithLifecycle()
    val accessRestrictedSettingsShow by accessRestrictedSettingsShowFlow.collectAsStateWithLifecycle()
    val mainVm = LocalMainViewModel.current
    val isPrivilegeServicePage = mainVm.topRoute is PrivilegeServiceRoute
    if (accessRestrictedSettingsShow && !isPrivilegeServicePage && !a11yRunning) {
        AppAlertDialog(
            title = {
                Text(text = "权限受限")
            },
            text = {
                Text(text = "当前操作权限「访问受限设置」已被限制，请前往特权服务重新授权")
            },
            onDismissRequest = {
                accessRestrictedSettingsShowFlow.value = false
            },
            confirmButton = {
                TextButton({
                    accessRestrictedSettingsShowFlow.value = false
                    mainVm.navigatePage(PrivilegeServiceRoute)
                }) {
                    Text(text = "前往授权")
                }
            },
            dismissButton = {
                TextButton({
                    accessRestrictedSettingsShowFlow.value = false
                }) {
                    Text(text = "关闭")
                }
            },
        )
    }
}
