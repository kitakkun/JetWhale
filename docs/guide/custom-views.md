# Custom Views <Badge type="warning" text="experimental" />

Custom Views shows views of an app that an AI agent writes in JSON, so a new question about the app
does not need a new plugin. The app answers requests and sends events on named topics, each payload
plain JSON. A view is a JSON document made of components (tables, trees, forms, buttons) bound to
those topics, and an agent writes it over MCP, checks it, and looks at the result. The host saves
every view on its own, and a bundle of them carries over to another computer or into the app's
repository.

**Works with:** Android, iOS, macOS, desktop (JVM) and the web.

![Custom Views: the app's views and components on the left, each with where it came from, and the selected Orders view on the right, the app's orders in a table with one selected, its details and a Cancel order button](../images/custom-views/views-light.webp){.light-only width=688}
![Custom Views: the app's views and components on the left, each with where it came from, and the selected Orders view on the right, the app's orders in a table with one selected, its details and a Cancel order button](../images/custom-views/views-dark.webp){.dark-only width=688}

## Setup

### Install the host plugin

Install **Custom Views** from **Settings → Plugins → Add Plugins → Official Plugins**. To install it
by Maven coordinates or from a file, see [Host Settings → Plugins](/guide/host-settings#plugins).

### Add the agent to your app

```kotlin
dependencies {
    implementation("com.kitakkun.jetwhale:jetwhale-agent-runtime:<version>")
    implementation("com.kitakkun.jetwhale:jetwhale-custom-views-agent:<version>")
}
```

The agent API is marked `@ExperimentalJetWhaleApi` and may change between releases; opt in with
`@OptIn(ExperimentalJetWhaleApi::class)` where you use it.

```kotlin
val customViews = JetWhaleCustomViewsAgentPlugin(namespace = "com.example.shop")

customViews.onRequest<Unit, UserList>(topic = "users/list", description = "Every user, newest first") {
    UserList(items = users.all())
}

startJetWhale { plugins { register(customViews) } }
```

The **namespace** is the app's own name for the views the host saves for it. Builds of one app that
should share views, such as debug and staging, declare the same one.

### Offering topics

A topic is a name such as `users/list`. Its payloads are JSON: declared with a `@Serializable` type,
the host also learns their JSON Schema, which lets it check the paths a view reads; declared without
one, the handler receives and returns a `JsonElement`.

```kotlin
// A request: the host sends a payload, the app replies.
customViews.onRequest<ResetPassword, ResetResult>(topic = "user/resetPassword", destructive = true) { request ->
    ResetResult(sent = auth.resetPassword(request.userId))
}

// An event the host sends: no reply.
customViews.onEvent<String>(topic = "log/setLevel") { level -> logger.level = level }

// An event the app sends: the host keeps its latest payload, and history when a view asks for it.
val usersChanged = customViews.declareEvent<UsersChanged>(topic = "users/changed")
usersChanged.send(UsersChanged(userId = user.id))
```

| Setting | What it does |
|---|---|
| `description` | Shown to agents in the topic list |
| `destructive = true` | A request only: the host asks before sending it, and an agent must pass `confirmDestructive: true` |

Every registration can be removed (`unregister()`, or `close()` on an event sender), so a screen can
offer topics only while it is shown. When a topic is registered twice, the later registration
handles it until it is removed. Events sent while the host is away are held and sent on reconnect.

### Carrying views in the app

A bundle exported from the host can travel with the app, so every teammate gets the same views with
no setup:

```kotlin
customViews.sendDefinitionsOnConnect(bundleJson) // for example, read from a resource
```

The host saves the app's definitions on every connect. A view changed in the host is kept as a local
copy that takes precedence, marked **changed here**, and can be reverted to the app's version; when
the app later ships a different version, the local copy is marked **the app has a newer version**.

## Writing views

Views are written by an AI agent through the [MCP server](/guide/mcp-server). A short request is
enough — "show the app's users in a table, with a button that resets the selected user's
password" — and the agent works through the tools below: it lists the topics and the components,
writes the view with `putView`, fixes what the check reports, and looks at the result with a
screenshot.

A view names the data it reads, the values it keeps, and its component tree:

```json
{
  "id": "users",
  "title": "Users",
  "data": { "users": { "request": "users/list", "refreshOn": ["users/changed"] } },
  "local": { "selected": null, "query": "" },
  "root": {
    "type": "Column",
    "children": [
      { "type": "TextField", "placeholder": "Filter", "value": "$local.query" },
      {
        "type": "Table",
        "rows": "$data.users.items",
        "filter": { "text": "$local.query", "columns": ["name"] },
        "columns": [{ "title": "Name", "value": "$.name" }],
        "onSelect": { "set": "selected", "value": "$." }
      },
      {
        "type": "Button",
        "label": "Reset password",
        "visible": "$local.selected",
        "onClick": { "send": "user/resetPassword", "payload": { "userId": "$local.selected.id" } }
      }
    ]
  }
}
```

- **Data** is a request sent when the view opens (again for each `refreshOn` event, and when a
  `$local` value in its payload changes), or the latest payload of an event the app sends, or its
  last `keep` payloads.
- **Paths** start with `$data`, `$local`, `$params` (inside a component) or `$.` (the current row or
  item), and select with `.field` and `[index]`. There are no expressions: the app computes what it
  sends, and props such as `format` and `filter` cover the rest.
- **Conditions** decide `visible` and `enabled`, and nothing else. A path counts as false when it is
  `null`, `false`, `0`, empty or missing. `{"not": …}` turns a condition around, and
  `{"equals": [a, b]}` compares two paths or literals, so
  `"enabled": {"equals": ["$local.selected.status", "PLACED"]}` offers a command only for a placed
  order. The two nest, and there are no other operators.
- **Actions** send a request or an event, or set a local value. `$local` values are saved, so a
  filter or a selection survives a restart.
- **Components** are the built-ins, which use the host's own controls, and components written in
  JSON from them, with parameters, when a view repeats a subtree.

## Using it

- **Views and components** — the list shows each one's origin: written here, imported, sent by the
  app, or changed here. A count marks definitions the app's current topics no longer fit.
- **View** — the selected view, live, with the app's data. **Refresh** sends its requests again.
- **Problems** — what a check against the app's current topics finds, each at its place in the JSON,
  and what went wrong while showing it, such as a path that resolves to nothing.
- **JSON** — the definition, read-only.
- **Export** and **Import** — the app's views and components as one JSON file.

A view lives in the app's session: when the app disconnects, the view closes with it, and opening
it again after a reconnect loads it afresh.

## MCP tools

With the [MCP server](/guide/mcp-server) running, an AI agent writes and reads views through these
tools. Each takes the `sessionId` of the app's session.

| Tool | What it does |
|------|--------------|
| `com.kitakkun.jetwhale.customviews.listTopics` | The requests the app answers and the events it receives and sends, with descriptions and payload schemas |
| `com.kitakkun.jetwhale.customviews.listComponents` | Every component with its props as JSON Schema, and the rules for paths, conditions and actions |
| `com.kitakkun.jetwhale.customviews.putView` | Checks a view and saves and shows it, or lists every problem with its JSON Pointer and saves nothing |
| `com.kitakkun.jetwhale.customviews.getView` | A view's definition, origin, check problems and the problems found while showing it |
| `com.kitakkun.jetwhale.customviews.listViews` | Every saved view with its origin and error count |
| `com.kitakkun.jetwhale.customviews.deleteView` | Deletes a view and its saved local values |
| `com.kitakkun.jetwhale.customviews.putComponent`, `deleteComponent` | The same for components written in JSON |
| `com.kitakkun.jetwhale.customviews.sendMessage` | Sends a request or an event to the app and returns the reply |
| `com.kitakkun.jetwhale.customviews.readState` | A view's data and local values, or an event topic's latest payload and history |
| `com.kitakkun.jetwhale.customviews.exportBundle`, `importBundle` | The app's definitions as one bundle, and back |

A view is the plugin's own UI, so the host's screenshot, click, type and accessibility-tree tools
work on it as they do on any plugin.

## Limits

- **Not for every plugin.** A view that needs logic beyond paths and conditions, custom drawing, more than a few
  dozen messages a second, or anything outside the app's process, wants a dedicated plugin, as the
  Network Inspector, the Device Mirror and the Compose Semantics Inspector are.
- **Kept payloads are bounded.** The host keeps up to 1,000 topics and 32 MB per session, and a
  payload over 1 MB is dropped. When the budget is full, the latest values of topics no open view
  reads go first, then the oldest history; every drop is counted where the topic is read.
- **Definitions are managed while the app is connected.** With no app connected there is no instance
  of the plugin to list, export or import them.
- **Components contributed by other plugins** in Kotlin are not available yet; a view that names one
  shows a placeholder in its place.
