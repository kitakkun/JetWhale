---
name: app-qa-setup
description: Set up or retune app QA for a project — scan it and write .jetwhale/app-qa/ (config, project.md, optionally a CI workflow) without asking questions. Run it before app-qa, and again when the project changes.
---

# App QA setup

Fit app QA to this project from what it already says. Never ask; what cannot be determined goes in `project.md`'s Unknowns.

## Flow

1. **Scan.** Find a connected app's `sessionId` with `jetwhale.listSessions`, if there is one. Spawn `app-qa-scanner` with the project directory and that `sessionId`. Start its prompt with the contents of this file and of the app-qa skill's [config schema](../app-qa/schemas/config.schema.json). It writes `.jetwhale/app-qa/config.json` and `project.md`, checks what it defined against the running app, and returns what it found and changed.
2. **Validate.** `jetwhale.listScenarioVocabulary` with `project` reports the config's problems; send them back to the scanner until none remain.
3. **CI, when asked or when the project already has GitHub workflows:** without a `.github/workflows/app-qa.yml` yet, copy [templates/app-qa.yml](templates/app-qa.yml) there, fill the values marked FILL, list the host plugins the config's actors need, and use the emulator variant of the run step for an Android app. An existing one stays as it is; report what the template has that it lacks.
4. **Report** what was written or changed and why, what was checked against the app, the `hostChanges` the scanner reported, and the Unknowns.
