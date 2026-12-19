package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.runtime.Composable
import com.kitakkun.jetwhale.host.ui.JwIcon
import com.kitakkun.jetwhale.host.ui.JwTag
import com.kitakkun.jetwhale.host.ui.JwTagStyle

/**
 * Marks a device whose video is paused, over its last picture in the single view and in the grid.
 * Filled, so that it reads over any picture in either theme.
 */
@Composable
internal fun VideoPausedTag() {
    JwTag(text = "Paused", style = JwTagStyle.Filled, leadingIcon = { JwIcon(imageVector = PauseVideoIcon, contentDescription = null) })
}
