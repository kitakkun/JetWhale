---
name: app-qa
description: Verify a change in an app that integrates the JetWhale agent, from its diff or spec — write JSON scenarios, run them through the JetWhale host, and report a verdict the runner computes, with evidence. Not for host plugin UIs; use plugin-qa for those.
---

# App QA

Prove what a change does, and try to break it. You orchestrate; the runner decides.

## Rules

- **Pass or fail comes only from `expect`**, evaluated by the runner. Nobody judges a screenshot.
- **Never edit an item's `expect`, `until` values, actions, `source` or `given` to make it pass.** Dispute it instead.
- **Decide from the project's evidence** (spec, PR text, issues, diff, commits, tests); never wait for a person.
- **Ambiguity stops, it is never guessed.** The supervisor fixes a selector that matches several.

## Files

`.jetwhale/app-qa/` in the project: `config.json` ([schema](schemas/config.schema.json)), `project.md` (read it first), `scenarios/` (kept items), `work/` and `runs/` (gitignored). Scenarios follow [their schema](schemas/scenario.schema.json). Without that directory, run the `app-qa-setup` skill first.

## Flow

Check the host with `jetwhale.getStatus` and find the app's `sessionId` with `jetwhale.listSessions`. Start each agent's prompt with this file and the `jetwhale.listScenarioVocabulary` output (`project` set to the project directory), then only the schemas its role uses (writer: scenario and config; supervisor: scenario; evaluator: evaluation and disputes; judge: judgment), then the inputs its role file lists. Give an agent the model config `models` sets for its role, if any. A config section with `"enabled": false` skips its role (`supervisor`, `evaluator`, `judge`); for `scenarioPromotion` it skips keeping items in step 7, and for `probes` the writer's probe items.

1. **Write.** Spawn `app-qa-writer`. It returns scenario paths under `work/`, or, for a change with no UI item, the test citations and unit-test candidates to report instead.
2. **Validate.** `jetwhale.validateScenario` with `path` set to `work/`; send errors back to the writer until it is valid, and its warnings once.
3. **Run.** `jetwhale.runScenario` with `paths` set to `work/` and `scenarios/` (create it empty if missing), so regressions run too. Call `jetwhale.getScenarioRun` with `waitSeconds` until its phase is `evaluating` or `done`. The runner retries a failed item once; it is `flaky` if it then passes.
4. **Revisions.** Validate the writer's revisions with `revisionOf` set to the run; send errors back to the writer. Spawn `app-qa-supervisor` per stopped item with its stop and candidates, unless a revision of the writer's already fixes it; stopped items of one file go one after another, each starting from that file's latest revision. Try each revision with `jetwhale.runScenario`: the revised file from `work/revisions/` in `paths`, the item in `items`, the run directory as `revisionOf`. An item gets at most `supervisor.maxAttemptsPerItem` attempts (default 3), the last with `models.supervisorLastAttempt` (default `sonnet`). A `disputed` reply ends its attempts. If any item was revised, by the writer or the supervisor, run step 3 again with `revisionOf` set to the first run and `paths` set to `scenarios/`, `work/revisions/` and each `work/` file without a revision, and report that run. Record the disputes in the reported run's `disputes.json` ([schema](schemas/disputes.schema.json)).
5. **Evaluate.** Spawn `app-qa-evaluator` once, for the failed, flaky and disputed items and the `observations` `jetwhale.getScenarioRun` lists. It writes `evaluation.json`.
6. **Report.** Write `git diff <base>` to a file and call `jetwhale.renderScenarioReport` with it as `diff` and the base as `diffBase`. Spawn `app-qa-judge`; it writes `judgment.json`. Render again. Send the `errors` a render returns to the agent that wrote that file.
7. **Outputs.** Give the verdict, the report's paths, the `hostChanges` the agents reported, and the writer's `config.json` changes for a human to commit. Call `jetwhale.keepScenarioItems` with the judge's items (an empty list with the judge off) and `writeRevisions` set, which also applies the revisions in `work/revisions/`; then clear `work/`. With `artifact` in config `report.outputs`, publish the report with the Artifact tool; it is opt-in because it sends evidence out.
