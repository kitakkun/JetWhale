# App QA <Badge type="warning" text="experimental" />

App QA verifies a change in an app that integrates the JetWhale agent. Scenarios written as JSON
drive the app through its plugins. Each item passes or fails only on its `expect` conditions, and the
run's verdict is computed: `verified`, `failed` or `incomplete`. An AI agent writes and repairs
scenarios with the `app-qa` skill of the JetWhale Claude Code plugin; the host runs them.

For a host plugin's own UI, see [QA Agent](/guide/qa-agent) instead.

## Where things live

| Path in the project | What it holds |
|---|---|
| `.jetwhale/app-qa/config.json` | Machine settings and the project's vocabulary: actors, accounts, states, ops |
| `.jetwhale/app-qa/project.md` | What a person knows: servers, test accounts, how to reset data, where specs are |
| `.jetwhale/app-qa/scenarios/` | Scenarios kept as regression checks |
| `.jetwhale/app-qa/work/` | Scenarios being written for the change at hand (gitignored) |
| `.jetwhale/app-qa/runs/<run-id>/` | `run.json`, evidence, `report.md`, the HTML report under `report/`, and the agents' `evaluation.json`, `judgment.json` and `disputes.json` (gitignored) |

The `app-qa-setup` skill writes and retunes these from the project's own files.

Every file carries `$schema`, set to its schema's `$id`. The schemas ship with the skill under
`plugins/jetwhale/skills/app-qa/schemas/` and are published at their `$id`, so an editor completes
and checks keys with them.

## The format

**Our syntax is the keys; the project's names are values.** A project name appears as a key only
where it is defined (`actors` in a scenario; `accounts`, `states`, `ops` in the config). Everywhere
else it is the value of a reference field: `on`, `state`, `op`.

```json
{
  "$schema": "https://kitakkun.github.io/JetWhale/schemas/app-qa/scenario.schema.json",
  "formatVersion": 1,
  "id": "orders",
  "title": "Orders",
  "items": [{
    "id": "cancel-pending-order",
    "title": "Cancelling a pending order",
    "intent": "Cancelling an order shows Cancelled and sends POST /orders/{id}/cancel.",
    "source": [{ "diff": "app/src/OrderScreen.kt:40-58" }],
    "given": [{ "state": "loggedIn", "args": { "account": "alice" } }],
    "steps": [
      { "do": { "node": { "testTag": "cancel" }, "action": "Click" },
        "expect": [
          { "node": { "testTag": "status" }, "has": { "text": "Cancelled" } },
          { "request": { "method": "POST", "urlContains": "/cancel" }, "status": 200 }
        ] }
    ]
  }]
}
```

`loggedIn` and `alice` are examples of a project's own vocabulary, not built-ins. After an action
the runner waits for the UI to settle, then polls a step's `expect` until it holds or the step's
time runs out; `until` only waits for what the next step needs.

| Part | Choices |
|---|---|
| `do` | `node` + `action` (a Semantics node action), `tap`, `swipe`, `typeText`, `pressButton` (Mirror), `tool` (any plugin MCP tool), `op`, `http`; `repeat` runs it 2–20 times back to back |
| `until`, `expect` | `node` (with `has` or `absent`), `request`, `op`, `tool` or `evidence` with a JSON Pointer `path` and `equals`, `contains` or `exists`; in `expect`, `hold` keeps it holding that many ms |
| `source` | `diff` (`path:first-last` on the new side, or the old side for a file the change deletes), `code` (`path`, `path:line` or `path:first-last`), `spec` (`file#section`), `pr` (words from the PR or an issue) |
| References | `${env.NAME}`, `${vars.name}` (from `capture`), `${args.name}` (inside states and ops), `${accounts.name.field}` |
| Built-ins | states `jetwhale.launchApp`, `jetwhale.clearAppData` (Android, through adb) |

A selector has to match exactly one node. Several matches stop the item with every candidate
listed; `within` an ancestor, or an explicit `nth`, narrows it.

**Probes** are items that try to break the change rather than confirm it. Next to the items that
confirm it, the writer adds up to `probes.maxItems` (default 5) of them: repeated or rapid actions,
leaving mid-flow, empty or invalid input, a dependency failing or slow. Each carries a `hypothesis`,
one sentence of what might break. Where the spec says nothing, a probe expects only what must hold
anyway, each expectation with a `hold`: the UI still responds, nothing is lost or duplicated, a
failure is shown to the user. An app whose session ends during an item fails it with
`session-ended`, and its actor is bound again, through its `launch`, before its next item.
`"probes": {"enabled": false}` in the config turns them off.

## Outcomes and verdict

| Item outcome | Meaning |
|---|---|
| passed, failed | Its `expect` conditions held, or did not |
| flaky | Failed once, passed on the retry |
| stopped | A node to act on or wait for was missing or ambiguous, an action was refused, or an `until` timed out; the supervisor revises how the item gets there |
| blocked | The environment failed: a preflight check, a state, the guard, a budget |
| skipped | Known in advance not to be verifiable here, with a reason and what it `needs` |

The run is `failed` if any item failed. Otherwise it is `incomplete` if anything was blocked or
stopped, or a diff hunk is left uncovered. Otherwise it is `verified`. A hunk counts as covered only
by an item, new or kept, that cites it with a `diff` or overlapping `code` source and ran on a
platform its source set builds for. Hunks under the config's `coverage.exclude`
paths are listed apart, each with the rule that excluded it.

The report's findings are every failed or flaky item, and every item the evaluator categorized or
the supervisor disputed, whatever its outcome, and every observation the evaluator categorized. Its
observations list, once each with how often it happened, the steps whose action left the app's UI
unchanged for `steps.feedbackMillis` (500 ms by default), in passed items too.

## In the host

The App QA window lists the runs an agent starts, live and past, and fills in each one from
preflight to done: its findings, every item's steps with their evidence, and the coverage and
summary. It opens when a run starts, unless the config turns `progress` off, and exports a run as an HTML folder or zip, Markdown or
`run.json`. **Settings › AI Agents › Activity › Show App QA in the sidebar** adds or removes its
sidebar button; with the button gone, a run no longer opens the window.

## Running

From an agent, through the host's MCP server:

| Tool | What it does |
|---|---|
| `jetwhale.listScenarioVocabulary` | The states, ops, accounts, built-ins and node actions a scenario may use |
| `jetwhale.runScenarioStep` | Runs one step, or reaches one state, on an app outside any run: to explore, navigate or set it up. A `tool` step calls any plugin tool of that app |
| `jetwhale.validateScenario` | Checks a scenario file or directory (`path`), or one given inline (`scenario` with `project`) |
| `jetwhale.runScenario` | Runs scenario files or directories (`paths`) as one run |
| `jetwhale.getScenarioRun`, `jetwhale.cancelScenarioRun` | Follows or stops a run |
| `jetwhale.renderScenarioReport` | Writes `report.md`, and the HTML report when the config's `report.outputs` include `html` or `zip`; returns the problems in the agents' files |
| `jetwhale.keepScenarioItems` | Keeps passed items of a run in `scenarios/` as regression checks, and with `writeRevisions` writes revisions of kept items there |

These tools are in the **App QA** permission group, on by default. A config's commands run only
with **Run project commands**, which is off by default.

In CI, headless:

```bash
jetwhale --app-qa-run .jetwhale/app-qa/scenarios --app-qa-diff change.diff --app-qa-diff-base origin/main \
  --mcp-allow-all-permissions
```

`--app-qa-run` takes a scenario file or directory and can be repeated; every path joins one run. It
runs the config's `setup`, waits for the app of every actor without a `launch` (an actor's own
`launch` runs once one of its items is to run), runs, writes the report and exits `0` verified, `1`
failed, `2` incomplete, `3` when the scenarios do not validate.
`--app-qa-report <run directory>` writes a finished run's report again, for example after agents
added their files.

## Evidence from plugins

A host plugin can hand a run what it saw by implementing `JetWhaleEvidenceProvider` from
`jetwhale-host-sdk`. Semantics provides the UI tree, Network the requests in a step, and Mirror a
screenshot of each device. A provider's JSON can be the subject of an `expect`.
