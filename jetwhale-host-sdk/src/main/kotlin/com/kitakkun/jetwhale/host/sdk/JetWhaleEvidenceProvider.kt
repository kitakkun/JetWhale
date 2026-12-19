package com.kitakkun.jetwhale.host.sdk

import com.kitakkun.jetwhale.annotations.ExperimentalJetWhaleApi
import kotlinx.serialization.json.JsonElement
import java.io.File

/**
 * Optional interface that a [JetWhaleHostPlugin] implements to hand what it observed to an app QA
 * run. After each step the run asks every enabled plugin instance that implements it, in the step's
 * session and in the host session, and records the entries next to the step; JSON entries can also
 * be what a step's expectation checks.
 *
 * A plugin that keeps a timeline (traffic, logs) returns what falls inside the request's window. A
 * plugin that shows a state (a UI tree, a store) may ignore the window and return how things are now.
 *
 * ```kotlin
 * class MyHostPlugin : JetWhaleHostPlugin(), JetWhaleEvidenceProvider {
 *     override suspend fun provideEvidence(request: JetWhaleEvidenceRequest) = listOf(
 *         JetWhaleEvidence.Json(
 *             kind = "queue",
 *             title = "Job queue",
 *             description = "Jobs waiting in the app's upload queue, oldest first.",
 *             json = queue.toJson(),
 *         ),
 *     )
 * }
 * ```
 */
@ExperimentalJetWhaleApi
public interface JetWhaleEvidenceProvider {
    /**
     * Returns the evidence for [request], or an empty list when there is none. Called off the UI
     * thread; it may suspend while it asks the app.
     */
    public suspend fun provideEvidence(request: JetWhaleEvidenceRequest): List<JetWhaleEvidence>
}

/**
 * @property fromEpochMillis Start of the window the run asks about, inclusive.
 * @property toEpochMillis End of the window, inclusive.
 * @property deviceIds The devices the step ran on, as the Mirror plugin names them, for a plugin
 *   that works per device rather than per session. Empty when the run knows none.
 * @property outputDirectory Where a provider writes a [JetWhaleEvidence.FileContent] it creates.
 */
@ExperimentalJetWhaleApi
public class JetWhaleEvidenceRequest(
    public val fromEpochMillis: Long,
    public val toEpochMillis: Long,
    public val deviceIds: List<String>,
    public val outputDirectory: File,
)

/**
 * One entry of evidence.
 *
 * @property kind What sort of entry it is, stable across calls, such as `screenshot` or
 *   `http-transactions`. A run's config can turn kinds off, and an expectation picks an entry by it.
 * @property title A short label for the entry.
 * @property description What the entry shows, in a sentence, for a reader who does not know the
 *   plugin.
 */
@ExperimentalJetWhaleApi
public sealed class JetWhaleEvidence(
    public val kind: String,
    public val title: String,
    public val description: String,
) {
    public class Json(kind: String, title: String, description: String, public val json: JsonElement) : JetWhaleEvidence(kind, title, description)

    public class Text(kind: String, title: String, description: String, public val text: String) : JetWhaleEvidence(kind, title, description)

    /**
     * A file the provider wrote, such as an image or a video. The run moves it into its own record.
     *
     * @property mediaType The file's media type, such as `image/png` or `video/mp4`.
     */
    public class FileContent(kind: String, title: String, description: String, public val file: File, public val mediaType: String) : JetWhaleEvidence(kind, title, description)
}
