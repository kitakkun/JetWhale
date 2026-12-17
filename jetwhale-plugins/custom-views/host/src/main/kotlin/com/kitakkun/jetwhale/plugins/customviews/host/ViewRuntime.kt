package com.kitakkun.jetwhale.plugins.customviews.host

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import com.kitakkun.jetwhale.protocol.messaging.JetWhaleMessagingException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.time.Duration.Companion.seconds

/** The value of one data source as a view reads it. */
internal sealed interface DataValue {
    data object Loading : DataValue

    /** An event topic that has sent nothing yet. */
    data class Waiting(val topic: String) : DataValue

    data class Loaded(val value: JsonElement) : DataValue

    data class Failed(val message: String) : DataValue
}

/** What a prop or a path resolves to while a view is shown. */
internal sealed interface ResolvedValue {
    data class Found(val value: JsonElement) : ResolvedValue

    data class Missing(val reason: String) : ResolvedValue

    data class Loading(val message: String) : ResolvedValue

    data class Failed(val message: String) : ResolvedValue
}

/** A JSON-defined component's parameter as its instance received it. */
internal sealed interface ParamValue {
    data class Value(val resolved: ResolvedValue) : ParamValue

    /** An action the component's user passed in, run where it was written. */
    data class Action(val action: JsonElement, val scope: EvaluationScope) : ParamValue
}

/**
 * Where paths resolve: the view's data (absent inside a JSON-defined component), the local values
 * of the view or of the component instance, the current item of a repeating component, and a
 * component's parameters.
 */
internal class EvaluationScope(
    val runtime: ViewRuntime,
    val readsData: Boolean,
    val locals: SnapshotStateMap<String, JsonElement>,
    val item: JsonElement?,
    val hasItem: Boolean,
    val params: Map<String, ParamValue>?,
) {
    fun withItem(item: JsonElement): EvaluationScope = EvaluationScope(runtime, readsData, locals, item, hasItem = true, params)

    fun resolve(element: JsonElement?): ResolvedValue = when (val value = element?.toPropValue()) {
        null -> ResolvedValue.Missing("not set")
        is PropValue.Literal -> ResolvedValue.Found(value.value)
        is PropValue.BadPath -> ResolvedValue.Missing(value.reason)
        is PropValue.Bound -> resolvePath(value.path)
    }

    private fun resolvePath(path: ValuePath): ResolvedValue {
        val root: ResolvedValue = when (path.root) {
            PathRoot.DATA -> if (!readsData) ResolvedValue.Missing("a component sees no \$data") else runtime.dataValue(path.name.orEmpty()).toResolvedValue()

            PathRoot.LOCAL -> locals[path.name]?.let(ResolvedValue::Found) ?: ResolvedValue.Missing("'${path.name}' is not a local value")

            PathRoot.ITEM -> if (hasItem) ResolvedValue.Found(item ?: JsonNull) else ResolvedValue.Missing("\$. is used outside a repeating component")

            PathRoot.PARAMS -> when (val param = params?.get(path.name)) {
                null -> ResolvedValue.Found(JsonNull)
                is ParamValue.Value -> param.resolved
                is ParamValue.Action -> ResolvedValue.Missing("'${path.name}' is an action")
            }
        }
        if (root !is ResolvedValue.Found) return root
        return root.value.select(path.steps)?.let(ResolvedValue::Found) ?: ResolvedValue.Missing("'${path.text}' resolves to nothing")
    }

    /** [element] with every path in it replaced by its value, or null where a path resolves to nothing. */
    fun resolveDeep(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(element.mapValues { (_, value) -> resolveDeep(value) })
        is JsonArray -> JsonArray(element.map(::resolveDeep))
        is JsonPrimitive -> (resolve(element) as? ResolvedValue.Found)?.value ?: JsonNull
    }

    /**
     * Whether [condition], the value of a `visible` or `enabled` prop, holds: `{"not": condition}`
     * when the condition does not, `{"equals": [a, b]}` when both sides resolve to equal JSON, and a
     * path or a literal when it is truthy. A path that resolves to nothing is false.
     *
     * A condition that reads data still loading or failed, or compares a side that resolves to
     * nothing, is unknown, and an unknown condition does not hold, under `not` either: a view keeps
     * a control disabled until it knows what the control would act on.
     */
    fun isConditionMet(condition: JsonElement): Boolean = conditionValue(condition) == true

    /** [condition]'s value, or null when it is unknown. */
    private fun conditionValue(condition: JsonElement): Boolean? {
        val operation = (condition as? JsonObject)?.entries?.singleOrNull()
        return when (operation?.key) {
            "not" -> conditionValue(operation.value)?.not()

            "equals" -> {
                val sides = (operation.value as? JsonArray)?.takeIf { it.size == 2 } ?: return null
                val left = (resolve(sides[0]) as? ResolvedValue.Found)?.value ?: return null
                val right = (resolve(sides[1]) as? ResolvedValue.Found)?.value ?: return null
                left.equalsJson(right)
            }

            else -> when (val resolved = resolve(condition)) {
                is ResolvedValue.Found -> resolved.value.isTruthy()
                is ResolvedValue.Missing -> false
                is ResolvedValue.Loading, is ResolvedValue.Failed -> null
            }
        }
    }
}

/** JSON equality: numbers are equal by value, so 1 equals 1.0, and objects whatever the order of their keys. */
private fun JsonElement.equalsJson(other: JsonElement): Boolean = when {
    this is JsonObject && other is JsonObject -> keys == other.keys && all { (key, value) -> value.equalsJson(other.getValue(key)) }

    this is JsonArray && other is JsonArray -> size == other.size && zip(other).all { (a, b) -> a.equalsJson(b) }

    this is JsonPrimitive && other is JsonPrimitive && !isString && !other.isString -> {
        val number = content.toBigDecimalOrNull()
        val otherNumber = other.content.toBigDecimalOrNull()
        if (number != null && otherNumber != null) number.compareTo(otherNumber) == 0 else this == other
    }

    else -> this == other
}

private fun DataValue.toResolvedValue(): ResolvedValue = when (this) {
    is DataValue.Loading -> ResolvedValue.Loading("loading")
    is DataValue.Waiting -> ResolvedValue.Loading("waiting for '$topic'")
    is DataValue.Loaded -> ResolvedValue.Found(value)
    is DataValue.Failed -> ResolvedValue.Failed(message)
}

/** A destructive request waiting for the user to confirm it. */
internal class DestructiveConfirmation(val topic: String, val description: String?) {
    val answer = CompletableDeferred<Boolean>()
}

/**
 * One view while it is shown or read: its data sources, its local values (saved as they change),
 * the actions it runs, and the problems found while showing it. Lives in the app's session.
 */
internal class ViewRuntime(
    val viewId: String,
    val definition: JsonObject,
    private val client: TopicClient,
    private val keptTopics: KeptTopics,
    private val store: DefinitionStore,
    parentCoroutineScope: CoroutineScope,
    private val catalog: () -> TopicCatalog?,
) {
    private val coroutineScope = CoroutineScope(parentCoroutineScope.coroutineContext + Job(parentCoroutineScope.coroutineContext[Job]))
    private val dataSources: Map<String, JsonObject> = (definition["data"] as? JsonObject).orEmpty().mapNotNull { (name, source) -> (source as? JsonObject)?.let { name to it } }.toMap()
    private val requestDataValues = mutableStateMapOf<String, DataValue>()
    private val refreshCount = MutableStateFlow(0)
    private val instanceLocalsByPointer = mutableStateMapOf<String, SnapshotStateMap<String, JsonElement>>()
    private val sourceRefreshCounts: Map<String, MutableStateFlow<Int>> = dataSources.keys.associateWith { MutableStateFlow(0) }
    private var storedInstanceLocals: Map<String, Map<String, JsonElement>> = emptyMap()
    private val viewLocals = mutableStateMapOf<String, JsonElement>()

    /** Problems found while showing the view, such as a path that resolves to nothing. */
    val problems = mutableStateListOf<CheckProblem>()

    /** The last actions that failed, newest last. */
    val actionErrors = mutableStateListOf<String>()

    var confirmation: DestructiveConfirmation? by mutableStateOf(null)
        private set

    private val confirmationMutex = Mutex()

    var started: Boolean by mutableStateOf(false)
        private set

    val rootScope: EvaluationScope get() = EvaluationScope(this, readsData = true, locals = viewLocals, item = null, hasItem = false, params = null)

    /** The event topics this view's data sources read. */
    val readTopics: Set<String> = dataSources.values.mapNotNull { (it["event"] as? JsonPrimitive)?.contentOrNull }.toSet()

    val localValues: Map<String, JsonElement> get() = viewLocals.toMap()

    /** Loads the saved local values and sends the requests. */
    fun start() {
        coroutineScope.launch {
            val stored = store.readLocalValues(viewId)
            val declared = (definition["local"] as? JsonObject).orEmpty()
            storedInstanceLocals = stored?.instances.orEmpty()
            // Written off the UI thread in a mutable snapshot, so the view follows at once instead
            // of waiting for the scene's next apply notifications.
            Snapshot.withMutableSnapshot {
                viewLocals.putAll(declared.mapValues { (name, initial) -> stored?.view?.get(name) ?: initial })
                started = true
            }
            dataSources.forEach { (name, source) -> if (source["request"] != null) launchRequestSource(name, source) }
            saveLocalValuesAsTheyChange()
        }
    }

    private fun launchRequestSource(name: String, source: JsonObject) {
        val topic = (source["request"] as? JsonPrimitive)?.contentOrNull ?: return
        val sourceRefreshCount = sourceRefreshCounts.getValue(name)
        coroutineScope.launch {
            combine(snapshotFlow { rootScope.resolveDeep(source["payload"] ?: JsonObject(emptyMap())) }.distinctUntilChanged(), sourceRefreshCount, refreshCount) { payload, _, _ -> payload }
                .collectLatest { payload ->
                    if (requestDataValues[name] !is DataValue.Loaded) Snapshot.withMutableSnapshot { requestDataValues[name] = DataValue.Loading }
                    val dataValue = try {
                        val reply = client.request(topic, payload, confirmedDestructive = false)
                        reply.error?.let(DataValue::Failed) ?: DataValue.Loaded(reply.payload ?: JsonNull)
                    } catch (e: JetWhaleMessagingException) {
                        DataValue.Failed(e.message ?: "the app did not answer")
                    }
                    Snapshot.withMutableSnapshot { requestDataValues[name] = dataValue }
                }
        }
    }

    @OptIn(FlowPreview::class)
    private fun saveLocalValuesAsTheyChange() {
        coroutineScope.launch {
            snapshotFlow { StoredLocalValues(view = viewLocals.toMap(), instances = storedInstanceLocals + instanceLocalsByPointer.mapValues { (_, values) -> values.toMap() }) }
                .distinctUntilChanged()
                .drop(1)
                .debounce(LOCAL_VALUES_SAVE_DEBOUNCE_MILLIS)
                .collect { store.writeLocalValues(viewId, it) }
        }
    }

    fun close() {
        coroutineScope.cancel()
    }

    /** Waits until the saved local values are loaded and every request has answered once, or a few seconds have passed. */
    suspend fun awaitFirstLoad() {
        withTimeoutOrNull(FIRST_LOAD_TIMEOUT) {
            snapshotFlow { started && dataSources.keys.none { dataValue(it) == DataValue.Loading } }.first { it }
        }
    }

    /** Sends the requests again. */
    fun refresh() {
        refreshCount.update { it + 1 }
    }

    /** Sends again the requests whose `refreshOn` lists [topic]. */
    fun refreshRequestsOnEvent(topic: String) {
        dataSources.forEach { (name, source) ->
            val refreshOn = (source["refreshOn"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            if (topic in refreshOn) sourceRefreshCounts.getValue(name).update { it + 1 }
        }
    }

    fun dataValue(name: String): DataValue {
        val source = dataSources[name] ?: return DataValue.Failed("'$name' is not a data source of this view")
        (source["event"] as? JsonPrimitive)?.contentOrNull?.let { topic ->
            val kept = keptTopics[topic]
            val historySize = (source["keep"] as? JsonPrimitive)?.intOrNull
            return when {
                historySize != null -> DataValue.Loaded(JsonArray(kept?.history.orEmpty().takeLast(historySize.coerceAtLeast(0))))
                kept?.latest != null -> DataValue.Loaded(kept.latest)
                else -> DataValue.Waiting(topic)
            }
        }
        return requestDataValues[name] ?: DataValue.Loading
    }

    /**
     * The local values of the component instance at [pointer]. A local in [declared] that the
     * instance does not have yet starts from what was saved, or else from its initial value.
     */
    fun instanceLocals(pointer: String, declared: JsonObject): SnapshotStateMap<String, JsonElement> {
        val locals = instanceLocalsByPointer.getOrPut(pointer) { mutableStateMapOf() }
        declared.forEach { (name, initial) -> if (name !in locals) locals[name] = storedInstanceLocals[pointer]?.get(name) ?: initial }
        return locals
    }

    fun reportProblem(at: String, message: String) {
        val problem = CheckProblem(at, message)
        if (problem !in problems) Snapshot.withMutableSnapshot { problems += problem }
    }

    /** Runs [action] in [scope], reporting a failure in [actionErrors]. */
    fun runAction(action: JsonElement, scope: EvaluationScope) {
        coroutineScope.launch {
            try {
                sendOrSet(action, scope)
            } catch (e: ActionFailure) {
                reportActionError(e.message.orEmpty())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportActionError("the action failed: ${e.message ?: e::class.simpleName}")
            }
        }
    }

    private fun reportActionError(message: String) {
        Snapshot.withMutableSnapshot {
            actionErrors += message
            while (actionErrors.size > MAX_ACTION_ERRORS) actionErrors.removeAt(0)
        }
    }

    fun clearActionErrors() {
        actionErrors.clear()
    }

    private suspend fun sendOrSet(action: JsonElement, scope: EvaluationScope) {
        when (action) {
            is JsonArray -> action.forEach { sendOrSet(it, scope) }

            is JsonPrimitive -> {
                val name = ((action.toPropValue() as? PropValue.Bound)?.path)?.takeIf { it.root == PathRoot.PARAMS }?.name
                val param = scope.params?.get(name) as? ParamValue.Action ?: throw ActionFailure("'${action.content}' is not an action")
                sendOrSet(param.action, param.scope)
            }

            is JsonObject -> when {
                "send" in action -> send(action, scope)

                "set" in action -> {
                    val name = (action["set"] as? JsonPrimitive)?.contentOrNull ?: throw ActionFailure("set names no local value")
                    val value = (scope.resolve(action["value"]) as? ResolvedValue.Found)?.value ?: JsonNull
                    Snapshot.withMutableSnapshot { scope.locals[name] = value }
                }

                else -> throw ActionFailure("an action sends or sets")
            }
        }
    }

    private suspend fun send(action: JsonObject, scope: EvaluationScope) {
        val topic = (action["send"] as? JsonPrimitive)?.contentOrNull ?: throw ActionFailure("send names no topic")
        val payload = action["payload"]?.let(scope::resolveDeep) ?: JsonObject(emptyMap())
        val catalog = catalog()
        val requestTopic = catalog?.requestTopics?.firstOrNull { it.topic == topic }
        when {
            requestTopic != null -> {
                var confirmed = false
                if (requestTopic.destructive) {
                    confirmed = confirmationMutex.withLock {
                        val pending = DestructiveConfirmation(topic, requestTopic.description)
                        Snapshot.withMutableSnapshot { confirmation = pending }
                        try {
                            pending.answer.await()
                        } finally {
                            Snapshot.withMutableSnapshot { confirmation = null }
                        }
                    }
                    if (!confirmed) throw ActionFailure("'$topic' was not sent: it is destructive and was not confirmed")
                }
                val reply = try {
                    client.request(topic, payload, confirmedDestructive = confirmed)
                } catch (e: JetWhaleMessagingException) {
                    throw ActionFailure("'$topic' failed: ${e.message}")
                }
                reply.error?.let { throw ActionFailure("'$topic' failed: $it") }
                (action["replyInto"] as? JsonPrimitive)?.contentOrNull?.let { name -> Snapshot.withMutableSnapshot { scope.locals[name] = reply.payload ?: JsonNull } }
            }

            catalog?.receivedEventTopics?.any { it.topic == topic } == true -> if (!client.sendEvent(topic, payload)) throw ActionFailure("'$topic' could not be sent")

            else -> throw ActionFailure("the app offers no request or event '$topic'")
        }
    }

    /** Answers the pending confirmation. */
    fun answerConfirmation(send: Boolean) {
        confirmation?.answer?.complete(send)
    }

    private class ActionFailure(message: String) : Exception(message)

    private companion object {
        const val MAX_ACTION_ERRORS = 10
        const val LOCAL_VALUES_SAVE_DEBOUNCE_MILLIS = 300L
        val FIRST_LOAD_TIMEOUT = 5.seconds
    }
}
