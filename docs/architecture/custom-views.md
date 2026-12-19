# Custom Views — design

Status: **proposed**. Nothing here is implemented.

Every new thing a team wants to see in the host has meant a new plugin: a protocol module, an agent
module, a host module, a release. Most of these plugins are the same three parts in a new shape: the
app answers a question or reports a change, and the host shows the result in a table, a tree or a
form, with a few buttons that ask the app to do something. Custom Views is one plugin that
provides those three parts once. The app and the host exchange plain JSON messages. Screens are
JSON documents made of components, and an AI agent writes them over MCP. The host saves the
documents on its own, and they carry over to another computer as a JSON file.

## Goals

- **No new plugin for a new question.** Adding a view needs a message handler in the app, or none
  if the app already sends what the view needs, plus a JSON document. It does not need a host
  release or a plugin release.
- **An AI can build it alone.** It can list what the app answers and which components exist, write
  a view, find out exactly what is wrong with it, and look at the result. Each of these is an MCP
  tool.
- **Components are the unit of extension.** A view is made only of components, and new components
  can be added in three ways: built in, written in JSON, or contributed in Kotlin by another
  plugin.
- **Definitions are data.** A view never runs code in the host. Views can be saved, compared,
  exported and checked into the app's repository like any other JSON.

## Terms

- **Topic:** a name the app and the host agree on, such as `users/list`. Every message carries one.
- **View:** one screen definition: a tree of components plus the data it reads and the values
  it keeps. "View" here never means an Android `View`.
- **Component:** one node type in that tree, such as `Table` or `Button`.
- **Namespace:** the app's own name for its definitions, declared by the app (see
  [Persistence](#persistence-and-carrying-over)).

## Shape

```
app ── onRequest("users/list") { … } ──▶ agent ── TopicCatalog / TopicsChanged ──▶ host
    ◀── TopicRequest(topic, payload) ── reply ──────────────────────────────────▶ view data
    ── usersChanged.send(…) ──▶ TopicEvent ────────────────────────────────────▶ latest value per topic
host ── view JSON (components + bindings) ◀── MCP putView / putComponent ── AI agent
```

## Messages

A message is a topic plus a JSON payload. There are two kinds, and both build on the plugin
messaging JetWhale already has, so correlation, timeouts and connection loss behave as they do for
every other plugin:

| Kind | Direction | JetWhale message | Use |
|---|---|---|---|
| Request | host → app | `TopicRequest(topic, payload, confirmedDestructive) : JetWhaleRequest<TopicReply>` | A question, or a command whose outcome matters. The reply carries a payload or an error. |
| Event | both ways | `TopicEvent(topic, payload) : JetWhaleEvent` | The app reports a change, or the host tells the app something and needs no answer. |

The existing request/reply layer already correlates requests and replies, so the topic protocol has
no ids of its own. A request to a topic the app has no handler for gets an error reply, never a
timeout.

**Only a request can be destructive.** A destructive command has to be able to refuse a send that
was not confirmed, and only a request has a reply to carry that refusal in. An event handler
therefore has no destructive flag. A command that changes something the user may regret is a
request topic.

**Topic catalog.** When it connects, the host asks for `ListTopics` and gets a `TopicCatalog`:
the namespace, the bundle the app sends on connect (if any), and every topic in three lists:

- **requests** the app answers, each with whether it is destructive;
- **events the app receives** (host → app);
- **events the app sends** (app → host).

Each topic has a description, plus payload and reply schemas when it is declared with types. The
app declares the events it sends up front (`declareEvent`, below), so they are in the catalog
before the first one is sent, and a view can read them on a fresh connect. The agent pushes
`TopicsChanged` whenever topics come or go, as Debug Actions does for its actions. The catalog is
what lets an AI write a view without reading the app's code.

An event sent on a topic the app never declared still reaches the host and is kept. The host adds it
to its copy of the catalog as *undeclared*, with no description or schema. A view that reads it
gets a warning when it is saved, not an error.

**What the host keeps.** For every event topic the app sends, the host keeps the **latest**
payload, so a view opened later still shows the last known value and `readState` can return it. It
keeps a **history** only for a topic that a view's data source asks for (`"keep": 200`), and only up
to that many entries. Everything kept belongs to the app's session and goes away with it.

Memory is bounded at two levels:

- **Each payload.** A payload over a size cap is dropped.
- **The session.** It has a total budget across latest values, histories and undeclared catalog
  entries. The starting figures are 1,000 topics and 32 MB.

When a new payload would go over the budget:

- the host first evicts the latest values of topics no open view reads, the least recently updated
  first;
- then it trims the histories that data sources asked for, oldest entries first;
- an undeclared topic that would go over the topic count is not added at all.

Every drop and eviction is counted, and the count is reported wherever the topic is read. An app
that sends `item/<id>` with a new id each time therefore costs a bounded amount, not a growing one.

**Topic names** use `/` between parts (`users/list`, `log/added`), like the serial names the other
plugins' messages use. A topic name never appears inside a binding path (see below), so it can
hold any character but whitespace.

### App-side library

The agent artifact is a plain JetWhale agent plugin. The names below show the shape, not the
final API.

```kotlin
val customViews = JetWhaleCustomViewsAgentPlugin(namespace = "com.example.shop")

// Untyped: the payload and the reply are JsonElement.
customViews.onRequest(topic = "users/list", description = "Every user, newest first") { _ ->
    buildJsonObject { putJsonArray("items") { users.all().forEach { add(it.toJson()) } } }
}

// Typed: the payload schema in the catalog comes from the serializer, and the payload is decoded with it.
customViews.onRequest<ResetPassword, ResetResult>(topic = "user/resetPassword", destructive = true) { request ->
    ResetResult(sent = auth.resetPassword(request.userId))
}

// An event the host sends; no reply, so it cannot be destructive.
customViews.onEvent(topic = "log/setLevel") { payload -> logger.level = payload.jsonPrimitive.content }

// An event the app sends, declared so it is in the catalog from the start.
val usersChanged = customViews.declareEvent<UsersChanged>(topic = "users/changed", description = "A user was added, changed or removed")
usersChanged.send(UsersChanged(userId = user.id)) // The host keeps the latest value.

// Definitions the app carries, sent to the host on every connect.
customViews.sendDefinitionsOnConnect(bundleJson)

startJetWhale { plugins { register(customViews) } }
```

`onRequest` and `onEvent` return a registration that can be removed, and the sender
`declareEvent` returns can be closed, so a screen can offer topics only while it is shown.

## View JSON

A view is a component tree, the data it reads, and the values it keeps.

```json
{
  "id": "users",
  "title": "Users",
  "data": {
    "users": { "request": "users/list", "refreshOn": ["users/changed"] }
  },
  "local": { "selected": null, "query": "" },
  "root": {
    "type": "SplitPane",
    "first": {
      "type": "Column",
      "children": [
        { "type": "TextField", "label": "Filter", "value": "$local.query" },
        {
          "type": "Table",
          "rows": "$data.users.items",
          "filter": { "text": "$local.query", "columns": ["name"] },
          "columns": [
            { "title": "Name", "value": "$.name" },
            { "title": "Plan", "value": "$.plan" },
            { "title": "Joined", "value": "$.joinedAt", "format": "datetime" }
          ],
          "onSelect": { "set": "selected", "value": "$." }
        }
      ]
    },
    "second": {
      "type": "Column",
      "visible": "$local.selected",
      "children": [
        { "type": "KeyValueList", "entries": "$local.selected" },
        {
          "type": "Button",
          "label": "Reset password",
          "onClick": { "send": "user/resetPassword", "payload": { "userId": "$local.selected.id" } }
        }
      ]
    }
  }
}
```

### Data

`data` names what the view reads. A data source has one of these shapes:

- `{ "request": "<topic>", "payload": { … } }`: sent when the view opens and again for each topic
  in `refreshOn`. The latest reply is the value.
- `{ "event": "<topic>" }`: the latest payload the host holds for an event topic the app sends.
- `{ "event": "<topic>", "keep": 200 }`: the last 200 payloads, oldest first.

A view names its data rather than binding to topics directly. Topic names can contain `.` and
`/`, and a path should never have to tell where a topic name ends. A view also often needs the same
topic twice with different payloads.

### Bindings are paths

A prop's value is either a literal or a **path**: one string that starts with `$`.

| Root | Points at |
|---|---|
| `$data.<name>…` | the current value of a data source |
| `$local.<name>…` | a value the view keeps (declared in `local`, persisted) |
| `$.…` | the current item inside a component that repeats: a table row, a list or tree item |
| `$params.<name>…` | a parameter, inside a JSON-defined component |

Paths select with `.field` and `[index]`. Nothing else is allowed: no function calls, no string
templates. A literal string that starts with `$` is written `$$…`.

`visible` and `enabled` take a **condition**, and no other prop does:

- `true` or `false`;
- a path, read by **truthiness**: it is false when its value is `null`, `false`, `0`, `""`, `[]`
  or `{}`, or when it resolves to nothing, and true otherwise;
- `{ "not": <condition> }`, true when the condition is false;
- `{ "equals": [<a>, <b>] }`, true when `a` and `b`, each a path or a literal, resolve to equal
  JSON.

Conditions nest: `{ "not": { "equals": ["$local.selected.status", "PLACED"] } }`. There are no
other operators and no arithmetic.

A condition is false, even under `not`, while a path in it reads `$data` that is still loading or
failed to load, or while a side of its `equals` resolves to nothing. The nested example above is
therefore false while nothing is selected, so a control it enables stays disabled until the view
knows what that control would act on.

Why only paths:

- An expression language is a second programming language. It would need a specification, a
  validator, error messages and a stability promise. Its edge cases would be learned by every AI
  that writes views.
- Paths can be checked when a view is saved. A root that is not declared, a `$.` outside a
  repeating component, or a field the payload schema does not have are all caught then.
- Logic has better homes. The app computes what it sends, a component prop covers formatting
  (`"format": "datetime"`) and filtering (`Table.filter`), and anything more is a component.

The two conditions are the exception, because the app cannot compute them: whether a hint shows
or a command applies often depends on what the user selected in the view, which the app never
sees. `not` and `equals`, only where a view decides what to show or allow, cover "nothing is
selected" and "the selected order is still placed" without opening the door to an expression
language.

### Actions

Props that start with `on` take an action, or a list of actions run in order.

- `{ "send": "<topic>", "payload": { … } }`: sends a request, or an event if the catalog says the
  topic is one. Paths inside `payload` are resolved when the action runs. With
  `"replyInto": "<local>"`, the reply is stored in a local value.
- `{ "set": "<local>", "value": <literal or path> }`: sets a local value.

Inside a JSON-defined component, an action prop can also be a `$params` path, which fires the
action the component's user passed in.

Two actions, on purpose. A view that needs more, such as a confirmation flow or a sequence that
depends on a reply, is the sign that the logic belongs in the app's handler.

### Loading

When a view opens, it sends the `request` data sources and reads the held values of the `event`
data sources. While a request is in flight, the components bound to it show a loading state; a
failed request shows its error in place.

A view lives in the app's session, like any plugin screen. When the app disconnects, the host ends
the session and disposes the plugin instance with its open view and the values it held. A reconnect
is a new session, and opening the view there loads it afresh. What survives is what is saved: the
definitions and the view's `$local` values (see [Persistence](#persistence-and-carrying-over)).
Keeping a view up across a disconnect would need an instance outside the app's session, which is
the host-session work listed under [Later](#later).

## Components

### Built-in components

Built-ins wrap the `jetwhale-host-ui` components, so a view looks like the rest of the host and
gets its accessibility semantics for free. The first set:

| Group | Components (wrapping) |
|---|---|
| Layout | `Column`, `Row`, `SplitPane` (`JwSplitPane`), `Tabs` (`JwTabRow`), `Panel` (`JwPanel`), `Toolbar` (`JwToolbar`), `Divider` |
| Display | `Text`, `SectionHeader`, `KeyValueList` (`JwKeyValueRow`), `Table` (`JwTable`), `Tree` (`JwTreeRow`), `List` (`JwListItem`), `CodeBlock` (`JwCodeBlock`, JSON pretty-printed), `Tag`, `StatusDot`, `CountBadge`, `Banner`, `EmptyState`, `ProgressIndicator` |
| Input | `Button`, `IconButton`, `TextField`, `Checkbox`, `Switch`, `Dropdown`, `SegmentedButtons` |

Every component takes `visible`, and every input `enabled`, each a condition. An input's `value`
is a `$local` path, written back as the user types or picks. Icons are named from the host's icon
set.

### JSON-defined components

A component can be written in JSON, from other components, with parameters:

```json
{
  "component": "UserCard",
  "params": {
    "user": { "type": "object" },
    "onReset": { "type": "action" }
  },
  "local": { "expanded": false },
  "root": {
    "type": "Panel",
    "children": [
      { "type": "Text", "text": "$params.user.name", "style": "title" },
      { "type": "Button", "label": "Reset password", "onClick": "$params.onReset" }
    ]
  }
}
```

A JSON-defined component sees only its `$params` and its own `$local`, which is kept per instance.
It cannot reach the view's `$data` or `$local`. That keeps it reusable across views and lets it be
checked on its own. These components are saved, exported and carried over exactly like views. An
AI can add one whenever it finds itself repeating a subtree. A component may use other components,
but a cycle is rejected when it is saved.

### Components contributed in Kotlin

Some things cannot be written from these parts: a chart, a hex viewer, a timeline. Another host
plugin can contribute a component written in Compose: a type name namespaced by its plugin id
(`com.example.charts/LineChart`), a JSON Schema for its props, the action props it fires, and a
composable that renders it from its props. The contract lives in `jetwhale-host-sdk`.

Such a component exists only where its plugin is installed and enabled. A view that uses one still
opens elsewhere. The component's place shows a placeholder that names the missing type and the
plugin that provides it, and the rest of the view works. Saving such a view is allowed, with a
warning, because the view may have been written on a machine where the plugin is installed.

This tier depends on #446 (host services). Custom Views and the contributing plugin are separate
plugins, so they can find each other only through something the host owns. In #446's terms, the
registry of contributed components would be a host service. Until that exists, the first version
ships the other two tiers.

## Checking a definition

`putView` and `putComponent` check the whole definition before saving it, and save nothing if a
check fails:

- every `type` is known, every required prop is present, and every prop has the right JSON type;
- every path's root is declared, and `$.` is used only inside a repeating component;
- every topic is in the app's catalog, in the right list, when an app is connected. A `request` data
  source names a request, an `event` data source names an event the app sends, and a `send` names a
  request or an event the app receives. When no app is connected, an unknown topic is a warning
  rather than an error, and so is an *undeclared* event topic;
- when a topic's schema is known, every path into a reply or an event payload names a field that
  exists, and every `send` payload matches it;
- JSON-defined components have no cycles, and the tree is not deeper than a fixed limit.

The answer lists every problem, not only the first. Each one is located by a JSON Pointer into the
submitted document, and says what was expected and what was found:

```json
{
  "saved": false,
  "errors": [
    { "at": "/root/first/children/1/rows", "message": "'$data.user' is not declared; declared data: users" },
    { "at": "/root/second/children/1/onClick/send", "message": "unknown topic 'user/reset'; did you mean 'user/resetPassword'?" }
  ],
  "warnings": []
}
```

**At render time,** a payload can still differ from what was checked, because the app changed or a
topic has no schema. A path that resolves to nothing, or to the wrong type, renders that component
in an inline error state that shows the path and what was found. Its neighbors render normally. The
view keeps a list of these runtime problems, which `getView` returns, so an AI sees them without a
screenshot.

## MCP tools

The tools are prefixed with the plugin id. They are fixed for the life of a connection, so views
and topics are their arguments, never tools of their own.

| Tool | Does |
|---|---|
| `listTopics` | The connected app's catalog: topics, kinds, descriptions, payload schemas, destructive flags. |
| `listComponents` | Every component available here (built-in, JSON-defined, contributed) with its props as JSON Schema; binding, condition and action props are marked. |
| `putView` | Checks and saves a view (create or replace by `id`) and shows it. Answers as in [Checking a definition](#checking-a-definition). |
| `getView` | A view's definition, its origin (written here, sent by the app, imported), and its runtime problems. |
| `listViews` | Every view of the namespace: id, title, origin, last change. |
| `deleteView` | Removes a view. |
| `putComponent` / `deleteComponent` | The same, for JSON-defined components. |
| `sendMessage` | Sends a request or an event to the app and returns the reply. A destructive topic needs `confirmDestructive: true`. |
| `readState` | A view's data and local values as the host holds them, or a topic's latest value and kept history. |
| `exportBundle` / `importBundle` | The namespace's definitions as one JSON document, and back. |

The rendered view is the plugin's ordinary Compose UI, so the existing screenshot, click, type,
scroll and accessibility-tree tools work on it unchanged. An AI writes a view with `putView`, looks
at it with a screenshot, and drives it with clicks, exactly as it would any plugin.

#375 (results as JSON, images or flagged failures) would let these tools return their answers as
structured JSON with an output schema, and report check failures as flagged errors. Until then they
answer in text, as the other plugins' tools do.

## Persistence and carrying over

**Scope: per app namespace.** Definitions belong to the namespace the app declares when it creates
the agent plugin. A view is written in an app's topics, so `users/list` in one app has nothing to
do with `users/list` in another. Sharing definitions between apps would only produce views full of
unknown topics. The app declares the namespace because the host has nothing else stable to use:
`JetWhaleAppMetadata` carries a display name, not an id. The debug and staging builds of one app
share definitions by declaring the same namespace.

**Auto-saved.** Every successful `putView`/`putComponent` is saved in the plugin's storage at once.
There is no save step.

**Local values persist.** A view's `$local` values are saved per namespace and view, debounced as
`rememberPersistent` is. They are this machine's working state, so bundles leave them out.

**Bundles carry definitions.** An export is one JSON document:
`{ "format": 1, "namespace": "…", "views": [ … ], "components": [ … ] }`. An import replaces
definitions with the same id, and its answer lists what it replaced. The host UI has export and
import buttons; MCP has `exportBundle`/`importBundle`.

**The app can carry its own definitions.** A bundle passed to `sendDefinitionsOnConnect` reaches
the host on every connect. Checked into the app's repository, it gives every teammate the same
views on any computer with no setup. Definitions from the app are shown as such:

- Changing one saves a local copy that takes precedence. It is marked
  "changed here" and can be reverted to the app's version.
- A later app version that changes the definition does not overwrite the local copy, but marks it
  "app has a newer version".

The app's repository stays the shared source of truth, while a local experiment survives the next
connect.

**Message history is opt-in.** Only a data source with `keep` holds history. In the first version
it is held in memory for the session. Saving it across host restarts is left for later; see
[Open questions](#open-questions).

## Safety

- **MCP permissions:** the tools fall under the existing per-plugin MCP permission. `sendMessage`
  reaches app code, as Debug Actions' `runAction` does, and is gated the same way.
- **Only what the app offers:** a view or an AI can send only topics the app registered. Any other
  topic gets an error reply. There is no generic "call this function" topic.
- **Destructive topics:** a request handler can be marked destructive; an event handler cannot, as
  [Messages](#messages) explains. A `Button` that sends one asks the
  user to confirm, and a view cannot turn that off. Over MCP, `sendMessage` needs
  `confirmDestructive: true`. The agent checks against its own registration, not the host's copy of
  the catalog, as `RunAction` does, so a stale catalog cannot pass a destructive topic as a
  harmless one.
- **Views are data:** a view never runs code in the host. Definitions have a size limit, trees a
  depth limit, and components no cycles. A table renders lazily, so a large reply cannot stall the
  host.
- **Imported and app-sent definitions** are data too. Their buttons go through the same
  destructive-topic confirmation as any other view.

## What stays a dedicated plugin

Custom Views is for the many small views that are "ask the app, show the answer, offer a few
commands". It does not replace:

- **Network Inspector:** hundreds of events a second, a timeline, body viewers per content type,
  and mock rules that act inside the app's HTTP stack.
- **Device Mirror:** video, input gestures and device tools that work outside the app, through adb,
  simulators and the emulator.
- **Compose Semantics:** a node tree read from the UI runtime, and overlays drawn over the app's
  screen.

A rough test: if a view needs logic beyond paths and the `visible`/`enabled` conditions, custom drawing, more than a few
dozen messages a second, or anything outside the app's process, it wants a dedicated plugin, or a
contributed component once that tier exists.

## Debug Actions

Out of scope. Whether Debug Actions changes because of this plugin is decided later.

## First version

- The messages: `TopicRequest`/`TopicReply`, `TopicEvent`, `ListTopics`/`TopicCatalog` (with
  the app's bundle), and `TopicsChanged`.
- The agent library: untyped and typed handlers, `declareEvent` and its sender, removable
  registrations, `sendDefinitionsOnConnect`.
- The host:
  - the built-in components and JSON-defined components;
  - `$data`/`$local`/`$.`/`$params` paths, and the `send`/`set` actions;
  - checking at save time, and inline errors at render time;
  - per-namespace storage, bundles, and precedence between the app's definitions and local copies.
- All the MCP tools above.
- A plugin screen with:
  - the views list, with each view's origin;
  - the selected view;
  - its problems;
  - its JSON (read-only);
  - export and import.

## Later

- **Components contributed in Kotlin**, after #446.
- **Managing definitions with no app connected.** Today an instance needs an app session. With #457
  (`runsInHostSession`), one instance would stay up in the host session to list, export, import and
  edit definitions. The same instance is where a view could outlive a disconnect, showing its last
  values until the app is back.
- **Structured MCP answers**, with #375.
- **Requests from the app to the host,** such as asking the user to pick something. No use for
  them is known yet.
- **Formatting beyond the `format` prop,** if a real view needs it. String templates would be the
  first candidate, still without operators.
- **Message history saved across restarts.**
- **Hand-editing a view's JSON** in the host.

## Open questions

1. **The name.** "Custom Views" is a working name.
2. **The namespace.** It is declared by the app, which is one more thing to set up. The alternative
   is to add a stable app id (application id / bundle id) to the session handshake and use that.
3. **App definitions and local copies.** Is "the local copy takes precedence and can be reverted"
   the right precedence, or should the app's version always win on connect?
4. **Local values and bundles.** Should `$local` values ever travel in a bundle, for example as
   opt-in defaults?
5. **Saved history.** Is history saved across host restarts wanted, and with what retention?
6. **Contributed components and actions.** Should a contributed component also be able to send
   topics directly, or only fire the actions its view passes in?
