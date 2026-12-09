package li.songe.gkd.ui.component

import androidx.annotation.DrawableRes
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics

@Composable
fun PerfIcon(
    imageVector: ImageVector,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = getIconDefaultDesc(imageVector),
) = Icon(
    imageVector = imageVector,
    modifier = modifier,
    contentDescription = contentDescription,
    tint = tint
)

@Composable
fun PerfIconButton(
    imageVector: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    contentDescription: String? = getIconDefaultDesc(imageVector),
    onClickLabel: String? = null,
) = TooltipIconButtonBox(
    contentDescription = contentDescription,
) {
    IconButton(
        modifier = modifier.semantics {
            if (onClickLabel != null) {
                this.onClick(label = onClickLabel, action = null)
            }
        },
        enabled = enabled,
        onClick = onClick,
        colors = colors,
    ) {
        PerfIcon(
            imageVector = imageVector,
            contentDescription = contentDescription,
        )
    }
}

@Composable
fun PerfIcon(
    @DrawableRes id: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null,
) = Icon(
    painter = painterResource(id),
    modifier = modifier,
    contentDescription = contentDescription,
    tint = tint
)

@Composable
fun PerfIconButton(
    @DrawableRes id: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    contentDescription: String? = null,
    onClickLabel: String? = null,
) = TooltipIconButtonBox(
    contentDescription = contentDescription,
) {
    IconButton(
        modifier = modifier.semantics {
            if (onClickLabel != null) {
                this.onClick(label = onClickLabel, action = null)
            }
        },
        enabled = enabled,
        onClick = onClick,
        colors = colors,
    ) {
        PerfIcon(
            id = id,
            contentDescription = contentDescription,
        )
    }
}

fun getIconDefaultDesc(imageVector: ImageVector): String? = when (imageVector) {
    PerfIcon.Add -> "添加"
    PerfIcon.Edit -> "编辑"
    PerfIcon.Save -> "保存"
    PerfIcon.Delete -> "删除"
    PerfIcon.Settings -> "设置"
    PerfIcon.Close -> "关闭"
    PerfIcon.ArrowBack -> "返回"
    PerfIcon.HelpOutline -> "帮助"
    PerfIcon.ToggleOff -> "关闭"
    PerfIcon.ToggleOn -> "开启"
    PerfIcon.History -> "历史记录"
    PerfIcon.Sort -> "排序筛选"
    PerfIcon.ContentCopy -> "复制文本"
    PerfIcon.MoreVert -> "更多操作"
    else -> null
}

object PerfIcon {
    val Block get() = VendoredIcons.Block
    val History get() = VendoredIcons.History
    val Sort get() = VendoredIcons.Sort
    val Add get() = VendoredIcons.Add
    val KeyboardArrowRight get() = VendoredIcons.KeyboardArrowRight
    val ContentCopy get() = VendoredIcons.ContentCopy
    val MoreVert get() = VendoredIcons.MoreVert
    val ArrowBack get() = VendoredIcons.ArrowBack
    val Android get() = VendoredIcons.Android
    val Edit get() = VendoredIcons.Edit
    val Save get() = VendoredIcons.Save
    val Delete get() = VendoredIcons.Delete
    val Close get() = VendoredIcons.Close
    val Settings get() = VendoredIcons.Settings
    val Home get() = VendoredIcons.Home
    val Info get() = VendoredIcons.Info
    val ToggleOff get() = VendoredIcons.ToggleOff
    val ToggleOn get() = VendoredIcons.ToggleOn
    val HelpOutline get() = VendoredIcons.HelpOutline
    val ArrowForward get() = VendoredIcons.ArrowForward
    val WarningAmber get() = VendoredIcons.WarningAmber
    val RocketLaunch get() = VendoredIcons.RocketLaunch
    val VerifiedUser get() = VendoredIcons.VerifiedUser
    val Autorenew get() = VendoredIcons.Autorenew
    val UnfoldMore get() = VendoredIcons.UnfoldMore
    val Memory get() = VendoredIcons.Memory
    val Equalizer get() = VendoredIcons.Equalizer
}
