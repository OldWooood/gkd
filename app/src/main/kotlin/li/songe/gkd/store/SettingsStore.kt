package li.songe.gkd.store

import kotlinx.serialization.Serializable
import li.songe.gkd.META
import li.songe.gkd.util.AppGroupOption
import li.songe.gkd.util.AppSortOption
import li.songe.gkd.util.UpdateTimeOption

@Serializable
data class SettingsStore(
    val enableMatch: Boolean = true,
    val excludeFromRecents: Boolean = false,
    val updateSubsInterval: Long = UpdateTimeOption.Everyday.value,
    val toastWhenClick: Boolean = true,
    val actionToast: String = META.appName,
    val subsAppSort: Int = AppSortOption.ByUsedTime.value,
    val subsAppGroupType: Int = AppGroupOption.UserGroup.value or AppGroupOption.SystemGroup.value,
    val subsAppShowBlock: Boolean = false,
    val subsPowerWarn: Boolean = true,
)
