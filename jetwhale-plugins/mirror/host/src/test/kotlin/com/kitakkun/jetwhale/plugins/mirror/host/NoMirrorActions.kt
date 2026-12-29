package com.kitakkun.jetwhale.plugins.mirror.host

import androidx.compose.ui.geometry.Offset

internal object NoMirrorActions : MirrorActions {
    override fun select(deviceId: MirrorDeviceId) = Unit

    override fun tap(x: Int, y: Int) = Unit

    override fun longPress(x: Int, y: Int, durationMillis: Int) = Unit

    override fun swipe(fromX: Int, fromY: Int, toX: Int, toY: Int, durationMillis: Int) = Unit

    override fun pressButton(button: DeviceButton) = Unit

    override fun inputText(text: String) = Unit

    override fun saveScreenshot() = Unit

    override fun recordSelectedDevice() = Unit

    override fun stopSelectedRecording() = Unit

    override fun wake() = Unit

    override fun sleep() = Unit

    override fun turnXrViewWithDrag(dragFromInScreenWidths: Offset, dragToInScreenWidths: Offset) = Unit

    override fun moveXrViewForward(meters: Double) = Unit

    override fun recenterXrView() = Unit

    override fun setXrPassthrough(on: Boolean) = Unit

    override fun retryLiveVideo() = Unit

    override fun pauseVideo(deviceId: MirrorDeviceId) = Unit

    override fun resumeVideo(deviceId: MirrorDeviceId) = Unit

    override val developmentTeam: String? get() = null

    override fun updateDevelopmentTeam(team: String?) = Unit
}
