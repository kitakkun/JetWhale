package com.kitakkun.jetwhale.plugins.customviews.host

import com.kitakkun.jetwhale.plugins.customviews.protocol.EventTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.RequestTopic
import com.kitakkun.jetwhale.plugins.customviews.protocol.TopicCatalog
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** One problem in a definition, located by a JSON Pointer into the submitted document. */
internal data class CheckProblem(val at: String, val message: String)

internal data class CheckResult(val errors: List<CheckProblem>, val warnings: List<CheckProblem>)

/**
 * Checks view and component definitions against the components that exist and the app's catalog,
 * reporting every problem rather than the first.
 *
 * @param jsonComponents The JSON-defined components to check against, by name; a component being
 *   saved is checked against this map with itself in it.
 * @param undeclaredTopics Event topics the app sent without declaring them.
 */
internal class DefinitionChecker(
    private val catalog: TopicCatalog,
    private val jsonComponents: Map<String, JsonObject>,
    private val undeclaredTopics: Set<String>,
) {
    fun checkView(view: JsonObject): CheckResult = Problems().apply {
        checkSize(view)
        checkKeys(view, "", setOf("id", "title", "data", "local", "root"))
        val id = view["id"]
        if (id !is JsonPrimitive || !id.isString || !VIEW_ID_PATTERN.matches(id.content)) addError("/id", "a view needs an id of letters, digits, '.', '_' or '-'")
        view["title"]?.let { if (it !is JsonPrimitive || !it.isString) addError("/title", "title is a string") }
        val data = view["data"]?.let { it as? JsonObject ?: null.also { addError("/data", "data is an object of named data sources") } }.orEmpty()
        val locals = view["local"]?.let { it as? JsonObject ?: null.also { addError("/local", "local is an object of named values and their initial values") } }.orEmpty()
        data.forEach { (name, source) -> checkDataSource(source, "/data/${pointerKey(name)}", locals.keys) }
        val scope = Scope(dataSchemas = data.mapValues { (_, source) -> (source as? JsonObject)?.let(::schemaOfDataSource) }, localNames = locals.keys, params = null, item = null)
        val root = view["root"] ?: return@apply addError("/root", "a view needs a root component")
        checkNode(root, "/root", scope)
        checkDepth(root, "/root")
    }.toResult()

    fun checkComponent(component: JsonObject): CheckResult = Problems().apply {
        checkSize(component)
        checkKeys(component, "", setOf("component", "description", "params", "local", "root"))
        val name = (component["component"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
        when {
            name == null || !COMPONENT_NAME_PATTERN.matches(name) -> addError("/component", "a component needs a name that starts with an uppercase letter, of letters and digits")
            name in BUILT_IN_COMPONENTS_BY_NAME -> addError("/component", "'$name' is a built-in component; choose another name")
        }
        component["description"]?.let { if (it !is JsonPrimitive || !it.isString) addError("/description", "description is a string") }
        val params = component["params"]?.let { it as? JsonObject ?: null.also { addError("/params", "params is an object of named parameters") } }.orEmpty()
        params.forEach { (paramName, declaration) -> checkParamDeclaration(declaration, "/params/${pointerKey(paramName)}") }
        val locals = component["local"]?.let { it as? JsonObject ?: null.also { addError("/local", "local is an object of named values and their initial values") } }.orEmpty()
        val root = component["root"] ?: return@apply addError("/root", "a component needs a root component")
        val scope = Scope(dataSchemas = null, localNames = locals.keys, params = params.mapValues { (_, declaration) -> ParamDeclaration.parse(declaration as? JsonObject) }, item = null)
        checkNode(root, "/root", scope)
        if (name != null) {
            findCycle(name, jsonComponents + (name to component))?.let { cycle -> addError("/root", "'$name' uses itself through ${cycle.joinToString(" → ")}") }
        }
        checkDepth(root, "/root")
    }.toResult()

    private fun Problems.checkSize(definition: JsonObject) {
        if (definition.toString().length > MAX_DEFINITION_CHARS) addError("", "the definition is over $MAX_DEFINITION_CHARS characters of JSON; split it into components")
    }

    private fun Problems.checkDepth(root: JsonElement, at: String) {
        if (expandedDepth(root, mutableSetOf()) > MAX_TREE_DEPTH) addError(at, "the component tree, with its components expanded, is deeper than $MAX_TREE_DEPTH levels")
    }

    private fun expandedDepth(node: JsonElement, expanding: MutableSet<String>): Int {
        val nodeObject = node as? JsonObject ?: return 0
        val type = (nodeObject["type"] as? JsonPrimitive)?.contentOrNull
        val component = type?.let(jsonComponents::get)
        val expansion = if (component != null && expanding.add(type)) {
            (component["root"]?.let { expandedDepth(it, expanding) } ?: 0).also { expanding.remove(type) }
        } else {
            0
        }
        return 1 + maxOf(expansion, childNodesOf(nodeObject, ::componentSpecOf).maxOfOrNull { expandedDepth(it, expanding) } ?: 0)
    }

    private fun Problems.checkParamDeclaration(declaration: JsonElement, at: String) {
        val declarationObject = declaration as? JsonObject ?: return addError(at, "a parameter is declared as {\"type\": …}")
        checkKeys(declarationObject, at, setOf("type", "required", "description"))
        val type = (declarationObject["type"] as? JsonPrimitive)?.contentOrNull
        if (type !in ParamDeclaration.TYPES) addError("$at/type", "a parameter's type is one of ${ParamDeclaration.TYPES.joinToString()}")
        declarationObject["required"]?.let { if ((it as? JsonPrimitive)?.booleanOrNull == null) addError("$at/required", "required is true or false") }
    }

    private fun Problems.checkDataSource(source: JsonElement, at: String, localNames: Set<String>) {
        val sourceObject = source as? JsonObject ?: return addError(at, "a data source is {\"request\": …} or {\"event\": …}")
        val request = sourceObject["request"]
        val event = sourceObject["event"]
        when {
            request != null && event != null -> addError(at, "a data source has either request or event, not both")

            request != null -> {
                checkKeys(sourceObject, at, setOf("request", "payload", "refreshOn"))
                val topic = checkTopicName(request, "$at/request") ?: return
                val requestTopic = catalog.requestTopics.firstOrNull { it.topic == topic }
                when {
                    requestTopic == null -> addUnknownTopicError(at = "$at/request", topic = topic, expected = "a request the app answers", known = catalog.requestTopics.map(RequestTopic::topic))
                    requestTopic.destructive -> addError("$at/request", "'$topic' is destructive, so it is not a data source; a view sends it from an action ({\"send\": \"$topic\"}), where the user confirms it")
                }
                val payload = sourceObject["payload"]
                payload?.let { checkPaths(it, "$at/payload", Scope(dataSchemas = null, localNames = localNames, params = null, item = null)) }
                checkPayloadAgainstSchema(payload ?: JsonObject(emptyMap()), requestTopic?.payloadSchema, "$at/payload")
                sourceObject["refreshOn"]?.let { refreshOn ->
                    val topics = refreshOn as? JsonArray ?: return@let addError("$at/refreshOn", "refreshOn is an array of event topics")
                    topics.forEachIndexed { index, element -> checkTopicName(element, "$at/refreshOn/$index")?.let { checkSentEvent(it, "$at/refreshOn/$index") } }
                }
            }

            event != null -> {
                checkKeys(sourceObject, at, setOf("event", "keep"))
                checkTopicName(event, "$at/event")?.let { checkSentEvent(it, "$at/event") }
                sourceObject["keep"]?.let { keep ->
                    val count = (keep as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull
                    if (count == null || count !in 1..MAX_KEEP) addError("$at/keep", "keep is a number of entries from 1 to $MAX_KEEP")
                }
            }

            else -> addError(at, "a data source is {\"request\": …} or {\"event\": …}")
        }
    }

    private fun Problems.checkSentEvent(topic: String, at: String) {
        when {
            catalog.sentEventTopics.any { it.topic == topic } -> Unit
            topic in undeclaredTopics -> addWarning(at, "'$topic' was sent by the app without being declared, so its payload is not described")
            else -> addUnknownTopicError(at = at, topic = topic, expected = "an event the app sends", known = catalog.sentEventTopics.map(EventTopic::topic) + undeclaredTopics)
        }
    }

    private fun Problems.checkTopicName(element: JsonElement, at: String): String? = (element as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
        ?: null.also { addError(at, "a topic is a string") }

    private fun Problems.addUnknownTopicError(at: String, topic: String, expected: String, known: Collection<String>) {
        val suggestion = closestTo(topic, known)?.let { "; did you mean '$it'?" } ?: if (known.isEmpty()) "; the app offers none" else "; it offers: ${known.joinToString()}"
        addError(at, "'$topic' is not $expected$suggestion")
    }

    private fun Problems.checkNode(node: JsonElement, at: String, scope: Scope) {
        val nodeObject = node as? JsonObject ?: return addError(at, "a component is an object with a type")
        val type = (nodeObject["type"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return addError("$at/type", "a component needs a type")
        val spec = componentSpecOf(type)
        if (spec == null) {
            if ('/' in type) {
                addWarning("$at/type", "'$type' is a component contributed by a plugin, which this host does not have; it shows as a placeholder")
            } else {
                addError("$at/type", "'$type' is not a component" + (closestTo(type, BUILT_IN_COMPONENTS_BY_NAME.keys + jsonComponents.keys)?.let { "; did you mean '$it'?" } ?: ""))
            }
            checkNodesInside(nodeObject, at, scope)
            return
        }
        checkKeys(nodeObject, at, spec.props.map(PropSpec::name).toSet() + "type", what = "a prop of $type")
        spec.props.filter { it.required && it.name !in nodeObject }.forEach { addError("$at/${it.name}", "$type needs ${it.name}: ${it.description}") }
        val itemScope = spec.itemsPropName?.let { itemsPropName -> scope.copy(item = ItemContext(nodeObject[itemsPropName]?.let { schemaOfValue(it, scope)?.itemsSchema() })) }
        nodeObject.forEach { (name, value) ->
            val prop = spec.prop(name) ?: return@forEach
            checkProp(value, prop, "$at/${pointerKey(name)}", if (prop.perItem) itemScope ?: scope else scope, itemScope)
        }
    }

    /**
     * Checks the components inside a component whose props are not known, so that one wrong type
     * does not hide the problems below it. Any object with a type is taken for a component.
     */
    private fun Problems.checkNodesInside(value: JsonElement, at: String, scope: Scope) {
        when (value) {
            is JsonObject -> value.forEach { (key, element) ->
                val elementAt = "$at/${pointerKey(key)}"
                if (key != "type" && element is JsonObject && element["type"] is JsonPrimitive) {
                    checkNode(element, elementAt, scope)
                } else if (key != "type") {
                    checkNodesInside(element, elementAt, scope)
                }
            }

            is JsonArray -> value.forEachIndexed { index, element ->
                if (element is JsonObject && element["type"] is JsonPrimitive) checkNode(element, "$at/$index", scope) else checkNodesInside(element, "$at/$index", scope)
            }

            is JsonPrimitive -> Unit
        }
    }

    private fun Problems.checkProp(value: JsonElement, prop: PropSpec, at: String, scope: Scope, itemScope: Scope?) {
        val parsed = value.toPropValue()
        if (parsed !is PropValue.Literal && prop.type.acceptsPath) {
            checkPath(parsed, at, scope)
            if (prop.type == PropType.LocalTarget) checkLocalTarget(parsed, at, scope)
            return
        }
        when (val type = prop.type) {
            is PropType.Text -> if (value !is JsonPrimitive || !value.isString) addError(at, "${prop.name} is a string or a path")
            is PropType.Number -> if ((value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.doubleOrNull == null) addError(at, "${prop.name} is a number or a path")
            is PropType.Bool -> if ((value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull == null) addError(at, "${prop.name} is true, false or a path")
            is PropType.Condition -> checkCondition(value, at, scope)
            is PropType.Value -> Unit
            is PropType.LocalTarget -> addError(at, "${prop.name} is a \$local.<name> path the input writes to")
            is PropType.Action -> checkAction(value, at, scope)
            is PropType.Child -> checkNode(value, at, scope)
            is PropType.Children -> checkChildren(value, at, scope, prop.name)
            is PropType.Choice -> checkChoice(value, type.values, at, prop.name)
            is PropType.ChoiceOrPath -> checkChoice(value, type.values, at, prop.name)
            is PropType.ObjectList -> checkObjectList(value, type.fields, at, scope, itemScope, prop.name)
            is PropType.Object -> checkFields(value, type.fields, at, scope, itemScope)
        }
    }

    private fun Problems.checkCondition(value: JsonElement, at: String, scope: Scope) {
        val parsed = value.toPropValue()
        val operation = (value as? JsonObject)?.entries?.singleOrNull()
        when {
            parsed !is PropValue.Literal -> checkPath(parsed, at, scope)

            (value as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull != null -> Unit

            operation?.key == "not" -> checkCondition(operation.value, "$at/not", scope)

            operation?.key == "equals" -> {
                val sides = operation.value as? JsonArray
                if (sides == null || sides.size != 2) return addError("$at/equals", "equals compares two values: [a, b], each a path or a literal")
                sides.forEachIndexed { index, side -> checkPath(side.toPropValue(), "$at/equals/$index", scope) }
            }

            value is JsonObject && value.keys.any { it !in CONDITION_OPERATORS } -> checkKeys(value, at, CONDITION_OPERATORS, what = "a condition operator")

            value is JsonObject -> addError(at, "a condition object has exactly one key, not or equals")

            else -> addError(at, "a condition is true, false, a path, {\"not\": condition} or {\"equals\": [a, b]}")
        }
    }

    private fun Problems.checkChildren(value: JsonElement, at: String, scope: Scope, propName: String) {
        val children = value as? JsonArray ?: return addError(at, "$propName is an array of components")
        children.forEachIndexed { index, child -> checkNode(child, "$at/$index", scope) }
    }

    private fun Problems.checkObjectList(value: JsonElement, fields: List<PropSpec>, at: String, scope: Scope, itemScope: Scope?, propName: String) {
        val elements = value as? JsonArray ?: return addError(at, "$propName is an array of objects")
        elements.forEachIndexed { index, element -> checkFields(element, fields, "$at/$index", scope, itemScope) }
    }

    private fun Problems.checkFields(value: JsonElement, fields: List<PropSpec>, at: String, scope: Scope, itemScope: Scope?) {
        val valueObject = value as? JsonObject ?: return addError(at, "an object with ${fields.joinToString(transform = PropSpec::name)}")
        checkKeys(valueObject, at, fields.map(PropSpec::name).toSet())
        fields.filter { it.required && it.name !in valueObject }.forEach { addError("$at/${it.name}", "${it.name} is required: ${it.description}") }
        valueObject.forEach { (name, fieldValue) ->
            val field = fields.firstOrNull { it.name == name } ?: return@forEach
            checkProp(fieldValue, field, "$at/${pointerKey(name)}", if (field.perItem) itemScope ?: scope else scope, itemScope)
        }
    }

    private fun Problems.checkChoice(value: JsonElement, values: List<String>, at: String, propName: String) {
        val text = (value as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
        if (text !in values) addError(at, "$propName is one of ${values.joinToString()}")
    }

    private fun Problems.checkLocalTarget(parsed: PropValue, at: String, scope: Scope) {
        val path = (parsed as? PropValue.Bound)?.path ?: return
        if (path.root != PathRoot.LOCAL || path.steps.isNotEmpty()) addError(at, "an input writes to a \$local.<name> path, not '${path.text}'")
    }

    private fun Problems.checkAction(value: JsonElement, at: String, scope: Scope) {
        when (value) {
            is JsonArray -> value.forEachIndexed { index, action -> if (action is JsonArray) addError("$at/$index", "a list of actions holds action objects") else checkAction(action, "$at/$index", scope) }

            is JsonPrimitive -> {
                val path = (value.toPropValue() as? PropValue.Bound)?.path
                val param = path?.takeIf { it.root == PathRoot.PARAMS && it.steps.isEmpty() }?.name?.let { scope.params?.get(it) }
                if (param?.type != "action") addError(at, "an action is {\"send\": …}, {\"set\": …}, a list of them, or a \$params path to an action parameter")
            }

            is JsonObject -> when {
                "send" in value && "set" in value -> addError(at, "an action either sends or sets, not both")

                "send" in value -> checkSendAction(value, at, scope)

                "set" in value -> {
                    checkKeys(value, at, setOf("set", "value"))
                    val name = (value["set"] as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
                    if (name == null || name !in scope.localNames) addError("$at/set", "set names a declared local value" + declaredList(scope.localNames))
                    value["value"]?.let { checkPaths(it, "$at/value", scope) } ?: addError("$at/value", "set needs a value")
                }

                else -> addError(at, "an action is {\"send\": …} or {\"set\": …}")
            }
        }
    }

    private fun Problems.checkSendAction(action: JsonObject, at: String, scope: Scope) {
        checkKeys(action, at, setOf("send", "payload", "replyInto"))
        val topic = checkTopicName(action.getValue("send"), "$at/send") ?: return
        val requestTopic = catalog.requestTopics.firstOrNull { it.topic == topic }
        val receivedEventTopic = catalog.receivedEventTopics.firstOrNull { it.topic == topic }
        when {
            requestTopic != null || receivedEventTopic != null -> Unit
            catalog.sentEventTopics.any { it.topic == topic } -> addError("$at/send", "'$topic' is an event the app sends; a view can send only requests and events the app receives")
            else -> addUnknownTopicError(at = "$at/send", topic = topic, expected = "a request or an event the app receives", known = catalog.requestTopics.map(RequestTopic::topic) + catalog.receivedEventTopics.map(EventTopic::topic))
        }
        val payload = action["payload"]
        payload?.let { checkPaths(it, "$at/payload", scope) }
        checkPayloadAgainstSchema(payload ?: JsonObject(emptyMap()), requestTopic?.payloadSchema ?: receivedEventTopic?.payloadSchema, "$at/payload")
        action["replyInto"]?.let { replyInto ->
            val name = (replyInto as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
            when {
                receivedEventTopic != null -> addError("$at/replyInto", "'$topic' is an event, which has no reply")
                name == null || name !in scope.localNames -> addError("$at/replyInto", "replyInto names a declared local value" + declaredList(scope.localNames))
            }
        }
    }

    /** Checks the literal fields of a payload against its schema: no unknown field, every required one there. */
    private fun Problems.checkPayloadAgainstSchema(payload: JsonElement, schema: JsonObject?, at: String) {
        val properties = schema?.get("properties") as? JsonObject ?: return
        val payloadObject = payload as? JsonObject ?: return run { if (payload.toPropValue() is PropValue.Literal) addError(at, "the payload is an object with ${properties.keys.joinToString()}") }
        payloadObject.keys.filter { it !in properties }.forEach { addError("$at/${pointerKey(it)}", "the payload has no field '$it'; its fields are ${properties.keys.joinToString()}") }
        (schema["required"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.filter { it !in payloadObject }
            ?.forEach { addError(at, "the payload needs '$it'") }
    }

    /** Checks every path inside [value], however deep. */
    private fun Problems.checkPaths(value: JsonElement, at: String, scope: Scope) {
        when (value) {
            is JsonObject -> value.forEach { (key, element) -> checkPaths(element, "$at/${pointerKey(key)}", scope) }
            is JsonArray -> value.forEachIndexed { index, element -> checkPaths(element, "$at/$index", scope) }
            is JsonPrimitive -> value.toPropValue().takeUnless { it is PropValue.Literal }?.let { checkPath(it, at, scope) }
        }
    }

    private fun Problems.checkPath(parsed: PropValue, at: String, scope: Scope) {
        when (parsed) {
            is PropValue.BadPath -> addError(at, parsed.reason)

            is PropValue.Literal -> Unit

            is PropValue.Bound -> {
                val path = parsed.path
                val rootSchema = when (path.root) {
                    PathRoot.DATA -> {
                        val dataSchemas = scope.dataSchemas ?: return addError(at, "'${path.text}': " + if (scope.params != null) "a component sees only its \$params and \$local" else "a data source's payload reads only \$local")
                        if (path.name !in dataSchemas) return addError(at, "'${path.text}': '${path.name}' is not declared" + declaredList(dataSchemas.keys, "data"))
                        dataSchemas[path.name]
                    }

                    PathRoot.LOCAL -> {
                        if (path.name !in scope.localNames) return addError(at, "'${path.text}': '${path.name}' is not declared" + declaredList(scope.localNames))
                        null
                    }

                    PathRoot.PARAMS -> {
                        val params = scope.params ?: return addError(at, "'${path.text}': \$params is used only inside a component")
                        val param = params[path.name] ?: return addError(at, "'${path.text}': '${path.name}' is not a parameter" + declaredList(params.keys, "parameters"))
                        if (param.type == "action") return addError(at, "'${path.text}' is an action parameter; use it as an action")
                        null
                    }

                    PathRoot.ITEM -> {
                        val item = scope.item ?: return addError(at, "'${path.text}': \$. is the current item, used only in the per-item props of Table, List and Tree")
                        item.schema
                    }
                }
                schemaMismatchReason(rootSchema, path.steps)?.let { addError(at, "'${path.text}': $it") }
            }
        }
    }

    private fun schemaOfValue(value: JsonElement, scope: Scope): JsonObject? {
        val path = (value.toPropValue() as? PropValue.Bound)?.path ?: return null
        val rootSchema = when (path.root) {
            PathRoot.DATA -> scope.dataSchemas?.get(path.name)
            PathRoot.ITEM -> scope.item?.schema
            PathRoot.LOCAL, PathRoot.PARAMS -> null
        }
        return path.steps.fold(rootSchema) { schema, step -> schema?.childSchema(step) }
    }

    private fun schemaOfDataSource(source: JsonObject): JsonObject? {
        (source["request"] as? JsonPrimitive)?.contentOrNull?.let { topic -> return catalog.requestTopics.firstOrNull { it.topic == topic }?.replySchema }
        val topic = (source["event"] as? JsonPrimitive)?.contentOrNull ?: return null
        val payloadSchema = catalog.sentEventTopics.firstOrNull { it.topic == topic }?.payloadSchema ?: return null
        return if (source["keep"] != null) JsonObject(mapOf("type" to JsonPrimitive("array"), "items" to payloadSchema)) else payloadSchema
    }

    private fun componentSpecOf(type: String): ComponentSpec? = BUILT_IN_COMPONENTS_BY_NAME[type] ?: jsonComponents[type]?.let(::jsonComponentSpec)

    private fun findCycle(start: String, components: Map<String, JsonObject>): List<String>? {
        fun visit(name: String, trail: List<String>): List<String>? {
            val root = components[name]?.get("root") ?: return null
            usedTypes(root) { type -> BUILT_IN_COMPONENTS_BY_NAME[type] ?: components[type]?.let(::jsonComponentSpec) }.filter { it in components }.forEach { used ->
                if (used == start) return trail + used
                if (used !in trail) visit(used, trail + used)?.let { return it }
            }
            return null
        }
        return visit(start, listOf(start))
    }

    private fun Problems.checkKeys(value: JsonObject, at: String, allowed: Set<String>, what: String = "a field") {
        value.keys.filter { it !in allowed }.forEach { key ->
            addError("$at/${pointerKey(key)}", "'$key' is not $what" + (closestTo(key, allowed)?.let { "; did you mean '$it'?" } ?: "; expected one of ${allowed.joinToString()}"))
        }
    }

    private fun declaredList(names: Collection<String>, what: String = "local values"): String = if (names.isEmpty()) "; there are no declared $what" else "; declared $what: ${names.joinToString()}"

    /** A step down [steps] that the schema says cannot exist, or null when the path fits or the schema is not known. */
    private fun schemaMismatchReason(schema: JsonObject?, steps: List<PathStep>): String? {
        var current = schema
        steps.forEach { step ->
            val node = current ?: return null
            val types = node.schemaTypes()
            when (step) {
                is PathStep.Field -> {
                    val properties = node["properties"] as? JsonObject
                    // Unlike JSON Schema's default, an object without additionalProperties is
                    // closed: the agent describes a class by its properties alone and sets
                    // additionalProperties only for a map.
                    if (properties != null && step.name !in properties && node["additionalProperties"] == null) {
                        return "there is no field '${step.name}'" + (closestTo(step.name, properties.keys)?.let { "; did you mean '$it'?" } ?: "; the fields are ${properties.keys.joinToString()}")
                    }
                    if (types.isNotEmpty() && "object" !in types) return "'${step.name}' is read from ${types.joinToString(" or ")}, which has no fields"
                }

                is PathStep.Index -> if (types.isNotEmpty() && "array" !in types) return "[${step.index}] is read from ${types.joinToString(" or ")}, which has no items"
            }
            current = node.childSchema(step)
        }
        return null
    }

    private data class Scope(
        val dataSchemas: Map<String, JsonObject?>?,
        val localNames: Set<String>,
        val params: Map<String, ParamDeclaration>?,
        val item: ItemContext?,
    )

    @JvmInline
    private value class ItemContext(val schema: JsonObject?)

    private class Problems {
        val errors = mutableListOf<CheckProblem>()
        val warnings = mutableListOf<CheckProblem>()

        fun addError(at: String, message: String) {
            errors += CheckProblem(at, message)
        }

        fun addWarning(at: String, message: String) {
            warnings += CheckProblem(at, message)
        }

        fun toResult(): CheckResult = CheckResult(errors.toList(), warnings.toList())
    }

    companion object {
        const val MAX_KEEP = 1_000
        const val MAX_TREE_DEPTH = 64
        const val MAX_DEFINITION_CHARS = 256 * 1024
        private val VIEW_ID_PATTERN = Regex("[A-Za-z0-9._-]+")
        private val COMPONENT_NAME_PATTERN = Regex("[A-Z][A-Za-z0-9]*")
        private val CONDITION_OPERATORS = setOf("not", "equals")
    }
}

/** A parameter of a JSON-defined component, as its `params` entry declares it. */
internal data class ParamDeclaration(val type: String, val required: Boolean, val description: String?) {
    companion object {
        val TYPES = listOf("string", "number", "boolean", "object", "array", "any", "action")

        fun parse(declaration: JsonObject?): ParamDeclaration = ParamDeclaration(
            type = (declaration?.get("type") as? JsonPrimitive)?.contentOrNull ?: "any",
            required = (declaration?.get("required") as? JsonPrimitive)?.booleanOrNull ?: false,
            description = (declaration?.get("description") as? JsonPrimitive)?.contentOrNull,
        )
    }
}

/** The props a JSON-defined component takes: one per parameter. */
internal fun jsonComponentSpec(component: JsonObject): ComponentSpec {
    val params = (component["params"] as? JsonObject).orEmpty()
    return ComponentSpec(
        name = (component["component"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        description = (component["description"] as? JsonPrimitive)?.contentOrNull ?: "A component defined in JSON.",
        props = params.map { (name, declaration) ->
            val parsed = ParamDeclaration.parse(declaration as? JsonObject)
            val type = when (parsed.type) {
                "string" -> PropType.Text
                "number" -> PropType.Number
                "boolean" -> PropType.Bool
                "action" -> PropType.Action
                else -> PropType.Value
            }
            PropSpec(name, type, required = parsed.required, description = parsed.description ?: "The ${parsed.type} parameter '$name'.", perItem = false)
        } + VISIBLE_PROP_SPEC,
        itemsPropName = null,
        fillsSpace = false,
    )
}

/** Every component node directly inside [node]'s props: children, panes, tab contents. */
internal fun childNodesOf(node: JsonObject, specOf: (String) -> ComponentSpec?): List<JsonObject> {
    val spec = (node["type"] as? JsonPrimitive)?.contentOrNull?.let(specOf) ?: return emptyList()
    return spec.props.flatMap { prop -> nodesOf(node[prop.name], prop.type) }
}

private fun nodesOf(value: JsonElement?, type: PropType): List<JsonObject> = when (type) {
    is PropType.Child -> listOfNotNull(value as? JsonObject)
    is PropType.Children -> (value as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
    is PropType.ObjectList -> (value as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty().flatMap { element -> type.fields.flatMap { nodesOf(element[it.name], it.type) } }
    is PropType.Object -> (value as? JsonObject)?.let { element -> type.fields.flatMap { nodesOf(element[it.name], it.type) } }.orEmpty()
    else -> emptyList()
}

/** The component types used anywhere in [root]. */
internal fun usedTypes(root: JsonElement, specOf: (String) -> ComponentSpec?): Set<String> {
    val types = mutableSetOf<String>()
    fun visit(node: JsonObject) {
        (node["type"] as? JsonPrimitive)?.contentOrNull?.let(types::add)
        childNodesOf(node, specOf).forEach(::visit)
    }
    (root as? JsonObject)?.let(::visit)
    return types
}

private fun JsonObject.schemaTypes(): List<String> = when (val type = this["type"]) {
    is JsonPrimitive -> listOfNotNull(type.contentOrNull)
    is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it != "null" }
    else -> emptyList()
}

private fun JsonObject.childSchema(step: PathStep): JsonObject? = when (step) {
    is PathStep.Field -> ((this["properties"] as? JsonObject)?.get(step.name) ?: this["additionalProperties"]) as? JsonObject
    is PathStep.Index -> this["items"] as? JsonObject
}

private fun JsonObject.itemsSchema(): JsonObject? = this["items"] as? JsonObject

/** Escapes a key for a JSON Pointer. */
internal fun pointerKey(key: String): String = key.replace("~", "~0").replace("/", "~1")

/** The candidate closest to [text] by edit distance, when it is close enough to be a likely typo. */
internal fun closestTo(text: String, candidates: Collection<String>): String? = candidates
    .map { it to editDistance(text.lowercase(), it.lowercase()) }
    .filter { (candidate, distance) -> distance <= maxOf(2, minOf(text.length, candidate.length) / 3) }
    .minByOrNull { it.second }
    ?.first

private fun editDistance(a: String, b: String): Int {
    var previous = IntArray(b.length + 1) { it }
    a.forEachIndexed { i, ca ->
        val current = IntArray(b.length + 1)
        current[0] = i + 1
        b.forEachIndexed { j, cb -> current[j + 1] = minOf(current[j] + 1, previous[j + 1] + 1, previous[j] + if (ca == cb) 0 else 1) }
        previous = current
    }
    return previous[b.length]
}
