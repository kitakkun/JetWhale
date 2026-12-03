package com.kitakkun.jetwhale.host.appqa.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.tooling.preview.Preview
import com.kitakkun.jetwhale.host.ui.JwMetrics
import com.kitakkun.jetwhale.host.ui.JwProgressIndicator
import com.kitakkun.jetwhale.host.ui.JwShapes
import com.kitakkun.jetwhale.host.ui.JwText
import com.kitakkun.jetwhale.host.ui.JwTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.skia.Image as SkiaImage

/**
 * An evidence image from a run directory, decoded off the UI thread. A file that is missing or does
 * not decode shows its caption instead, since evidence of another platform can be in any format.
 */
@Composable
internal fun AppQaRunImage(
    image: AppQaImageUiState,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
) {
    val decodeStatus by produceState<EvidenceImageDecodeStatus>(initialValue = EvidenceImageDecodeStatus.InProgress, image.file) {
        value = withContext(Dispatchers.IO) {
            runCatching { SkiaImage.makeFromEncoded(Files.readAllBytes(Path.of(image.file))).toComposeImageBitmap() }
                .fold(onSuccess = EvidenceImageDecodeStatus::Decoded, onFailure = { EvidenceImageDecodeStatus.Failed })
        }
    }
    Box(
        modifier = modifier
            .clip(JwShapes.small)
            .background(JwTheme.colors.panelBackground)
            .border(JwMetrics.borderWidth, JwTheme.colors.border, JwShapes.small)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = decodeStatus) {
            is EvidenceImageDecodeStatus.InProgress -> JwProgressIndicator()
            is EvidenceImageDecodeStatus.Decoded -> Image(bitmap = current.bitmap, contentDescription = image.caption, contentScale = contentScale)
            is EvidenceImageDecodeStatus.Failed -> JwText(text = image.caption, style = JwTheme.textStyles.bodySmall, color = JwTheme.colors.textSecondary)
        }
    }
}

private sealed interface EvidenceImageDecodeStatus {
    data object InProgress : EvidenceImageDecodeStatus

    data class Decoded(val bitmap: ImageBitmap) : EvidenceImageDecodeStatus

    data object Failed : EvidenceImageDecodeStatus
}

@Preview
@Composable
private fun AppQaRunImageMissingPreview() {
    JwTheme(darkTheme = false) {
        AppQaRunImage(image = AppQaImageUiState(file = "/nonexistent/screen.png", caption = "Screen after the step"), onClick = null)
    }
}
