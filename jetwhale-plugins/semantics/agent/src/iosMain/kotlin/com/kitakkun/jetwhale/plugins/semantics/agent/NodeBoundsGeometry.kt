package com.kitakkun.jetwhale.plugins.semantics.agent

import com.kitakkun.jetwhale.plugins.semantics.protocol.NodeBounds
import kotlinx.cinterop.CValue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRect

@OptIn(ExperimentalForeignApi::class)
internal fun CValue<CGRect>.toNodeBounds(): NodeBounds = useContents {
    NodeBounds(
        left = origin.x.toFloat(),
        top = origin.y.toFloat(),
        right = (origin.x + size.width).toFloat(),
        bottom = (origin.y + size.height).toFloat(),
    )
}
