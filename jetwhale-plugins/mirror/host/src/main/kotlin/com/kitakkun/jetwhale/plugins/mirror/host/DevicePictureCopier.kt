package com.kitakkun.jetwhale.plugins.mirror.host

/**
 * Copies a device's picture from one view into the other when the other has none of it. The single
 * view keeps its frames in [surface] and the grid keeps its screenshots in [thumbnails]. A paused
 * device sends neither view a new picture, so without a copy a device paused before one view ever
 * showed it would stay blank there.
 */
internal class DevicePictureCopier(private val surface: MirrorSurface, private val thumbnails: DeviceThumbnails) {
    /** Gives the single view the grid's picture of [deviceId] when the single view has none of its own. */
    fun copyThumbnailToSurfaceIfMissing(deviceId: MirrorDeviceId) {
        if (surface.hasFrameOf(deviceId)) return
        val image = thumbnails.thumbnailOf(deviceId).image ?: return
        surface.holdStillFrame(deviceId, image)
    }

    /** Gives the grid the single view's picture of [deviceId] when the grid has none of its own. */
    fun copySurfaceFrameToThumbnailIfMissing(deviceId: MirrorDeviceId) {
        if (thumbnails.thumbnailOf(deviceId).image != null) return
        val image = surface.frameImageOf(deviceId) ?: return
        thumbnails.holdStillImage(deviceId, image)
    }
}
