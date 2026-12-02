# JetWhale plugin for Claude Code

Skills for [JetWhale](https://github.com/kitakkun/JetWhale): verifying apps through it, and developing its host plugins.

| Skill | What it covers |
|---|---|
| `/jetwhale:app-qa-setup` | Fitting app QA to a project: a scan that writes `.jetwhale/app-qa/` (config, `project.md`, optionally a CI workflow) and retunes it on re-runs. Agent `app-qa-scanner` comes with it |
| `/jetwhale:app-qa` | Verifying a change in an app that integrates the JetWhale agent: scenarios written from the diff, run through the host, reported with a computed verdict and evidence. Agents `app-qa-writer`, `-supervisor`, `-evaluator` and `-judge` come with it |
| `/jetwhale:plugin-qa` | Driving a host plugin's real UI through the debug tool's MCP server — screenshots, gestures, persisted state, restart restore, and a headless debuggee to drive it against |
| `/jetwhale:migrate-to-jw` | Moving a plugin's UI from plain Material 3 onto `jetwhale-host-ui` (the `Jw*` components) — dependency, component mapping, color and spacing rules, tests, verification |

## Install

```
/plugin marketplace add kitakkun/JetWhale
/plugin install jetwhale@jetwhale
/reload-plugins
```

JetWhale is a large repository and the marketplace lives inside it, so adding it the plain way
clones the whole thing. To fetch only what the plugin needs, add it from the CLI with `--sparse`:

```bash
claude plugin marketplace add kitakkun/JetWhale --sparse .claude-plugin plugins
```

Either way, installing copies just this directory into `~/.claude/plugins/cache`.

## Why the skills live in the JetWhale repository

Skills like these are only useful while they are true, and what they describe — MCP tool names, the QA agent's
control API, which ports the launch tasks accept — moves with the code. Keeping them here means a
change to the host and the change to its documented workflow land in the same commit, reviewed
together. A separate repository would let the two drift, and a QA guide that quietly lies is worse
than none.

## Requirements

The skill assumes your plugin module applies the `com.kitakkun.jetwhale.host` Gradle plugin and sets
`jetwhalePlugin.hostVersion`; that is what provides the `runJetWhale` and `runJetWhaleQaAgent` tasks
it drives. See the [plugin development guide](https://github.com/kitakkun/JetWhale/tree/main/docs).
