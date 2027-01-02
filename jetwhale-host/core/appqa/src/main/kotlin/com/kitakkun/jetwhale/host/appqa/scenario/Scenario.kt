package com.kitakkun.jetwhale.host.appqa.scenario

/** The actor a scenario has when it declares none. */
const val DEFAULT_ACTOR = "app"

/** How a capability that names a platform starts, as in `platform:android`. */
const val PLATFORM_PREFIX = "platform:"

/**
 * One scenario file: items that each check one expectation of the change under test.
 *
 * @property actors The apps the scenario drives, by name. A scenario that declares none drives one
 *   actor, [DEFAULT_ACTOR], bound by the config's session settings.
 * @property coveredByTests Diff hunks whose logic an existing unit test already covers, cited instead
 *   of a UI item.
 * @property unitTestCandidates Pure-logic expectations with no test yet, listed for a test to be
 *   written rather than checked through the UI.
 */
data class Scenario(
    val id: String,
    val title: String,
    val actors: Map<String, ActorBinding>,
    val items: List<ScenarioItem>,
    val coveredByTests: List<TestCitation>,
    val unitTestCandidates: List<UnitTestCandidate>,
)

/**
 * The bindings this scenario runs with: each of its own actors, with what its binding leaves out taken
 * from the default of the same name. A default no actor of the scenario names is not bound, since no
 * step of the scenario can run on it.
 */
fun Scenario.actorBindingsOver(defaults: Map<String, ActorBinding>): Map<String, ActorBinding> = actors.mapValues { (actor, binding) -> defaults[actor]?.let(binding::withDefaultsFrom) ?: binding }

/**
 * Which session an actor drives. Every attribute given has to match, and exactly one session may
 * match; two actors never share one.
 *
 * @property deviceSerial The device's id in the Mirror plugin (an adb serial on Android), for
 *   gestures, screenshots, video and the built-in states. It only names that device: it is not
 *   matched against sessions, and preflight checks that Mirror lists it.
 * @property androidPackage The app's package, for the built-in states on Android.
 * @property requires Capabilities the actor's session has to offer, such as `plugin:<id>`. A
 *   `platform:<name>` matches only a session whose app reports that platform, or reports none.
 */
data class ActorBinding(
    val appName: String?,
    val sessionName: String?,
    val deviceName: String?,
    val deviceId: String?,
    val deviceSerial: String?,
    val androidPackage: String?,
    val requires: List<String>,
) {
    /** This binding, with each attribute it leaves out taken from [defaults] and both sets of requirements. */
    fun withDefaultsFrom(defaults: ActorBinding): ActorBinding = ActorBinding(
        appName = appName ?: defaults.appName,
        sessionName = sessionName ?: defaults.sessionName,
        deviceName = deviceName ?: defaults.deviceName,
        deviceId = deviceId ?: defaults.deviceId,
        deviceSerial = deviceSerial ?: defaults.deviceSerial,
        androidPackage = androidPackage ?: defaults.androidPackage,
        requires = (defaults.requires + requires).distinct(),
    )
}

/** A named state to reach on an actor, with its arguments. */
data class StateRef(val on: String, val state: String, val args: Map<String, TemplatedText>)

/**
 * @property id Stable across edits of the scenario, and unique within the project's scenarios.
 * @property intent One plain sentence of what the item shows, for a reviewer reading the JSON.
 * @property hypothesis What the writer suspects might break; an item that has one is a probe, written
 *   to try to break the change rather than to confirm it.
 * @property given Named states that the runner reaches before the first step, so the item runs on
 *   its own.
 * @property requires Capabilities the environment has to offer; the runner skips the item when one
 *   is missing.
 * @property skip Set when the writer knows in advance the item cannot be verified here.
 * @property cleanup Ops that run after the item whatever its outcome. They never change its verdict.
 */
data class ScenarioItem(
    val id: String,
    val title: String,
    val intent: String,
    val hypothesis: String?,
    val sources: List<ScenarioSource>,
    val given: List<StateRef>,
    val requires: List<String>,
    val skip: SkipDeclaration?,
    val steps: List<ScenarioStep>,
    val cleanup: List<OpCall>,
) {
    /** Every actor the item's states, steps, waits, expectations and node captures name. */
    val actorsUsed: Set<String>
        get() = (
            given.map(StateRef::on) +
                steps.flatMap { step -> listOf(step.on) + (listOfNotNull(step.until) + step.expectations.map(Expectation::condition)).mapNotNull(Condition::actor) + step.captures.mapNotNull { (it as? Capture.FromNode)?.on } }
            ).toSet()
}

/** Where an item's expectation came from. */
sealed interface ScenarioSource {
    /** Lines of a file on the new side of the diff; for a file the change deletes, on the old side. */
    data class DiffHunk(val path: String, val lines: IntRange) : ScenarioSource

    /**
     * Code the item exercises: lines of a file as the change leaves it, or the whole file when [lines]
     * is null.
     */
    data class CodeLocation(val path: String, val lines: IntRange?) : ScenarioSource

    /** A spec section, as `file#section`. */
    data class SpecSection(val ref: String) : ScenarioSource

    /** Words from the pull request or a linked issue. */
    data class PullRequestText(val quote: String) : ScenarioSource
}

data class SkipDeclaration(val reason: SkipReason, val needs: String)

enum class SkipReason(val wireName: String) {
    PlatformUnavailable("platform-unavailable"),
    HardwareUnavailable("hardware-unavailable"),
    DevicesUnavailable("devices-unavailable"),
    ExternalDependency("external-dependency"),
    TimeDependent("time-dependent"),
    NotObservable("not-observable"),
    ForbiddenByGuard("forbidden-by-guard"),
    ;

    companion object {
        fun ofWireName(wireName: String): SkipReason? = entries.firstOrNull { it.wireName == wireName }
    }
}

data class TestCitation(val source: ScenarioSource.DiffHunk, val test: String)

data class UnitTestCandidate(val source: ScenarioSource, val expectation: String)
