package com.kitakkun.jetwhale.host.cli

import com.kitakkun.jetwhale.host.model.McpPermissionOverride
import com.kitakkun.jetwhale.host.model.ServerPortOverrides

/**
 * @property logLevel Null when `--log-level` was not passed, which leaves whatever `logback.xml`
 * configures in place. Applying a default here would quietly reduce what the host logs — and so
 * what the log viewer can show — for every launch that never asked for it.
 * @property headless Runs the servers with no window, for CI and agent-driven QA. See
 * [com.kitakkun.jetwhale.host.headless.HeadlessHostRunner].
 * @property appQaRunOptions Runs app QA scenarios headless, writes their report and exits by the verdict.
 * @property appQaReportDirectory Writes the report of a finished run directory and exits, without
 *   starting any server.
 * @property appQaPlanScenarioPath Prints the plan of a scenario file or directory and exits, without starting
 *   any server.
 */
data class JetWhaleCliOptions(
    val pluginDirs: List<String>,
    val logLevel: JetWhaleLogLevel?,
    val serverPortOverrides: ServerPortOverrides,
    val mcpPermissionOverride: McpPermissionOverride,
    val headless: Boolean,
    val appQaRunOptions: AppQaRunOptions?,
    val appQaReportDirectory: String?,
    val appQaPlanScenarioPath: String?,
    val appQaDiff: AppQaDiff?,
)

/**
 * `--app-qa-run <scenario file or directory>`, repeatable, and the options that go with it.
 *
 * @property itemIds `--app-qa-items a,b`: only these items.
 * @property capabilities `--app-qa-capability platform:android`, repeatable.
 */
data class AppQaRunOptions(val scenarioPaths: List<String>, val itemIds: List<String>?, val capabilities: List<String>)

/** `--app-qa-diff <file>` and `--app-qa-diff-base <ref>`: the change coverage is computed against. */
data class AppQaDiff(val diffFile: String, val diffBase: String?)

enum class JetWhaleLogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

class CommandLineArgumentsParser {
    fun parse(args: Array<String>): JetWhaleCliOptions {
        var options = JetWhaleCliOptions(
            pluginDirs = emptyList(),
            logLevel = null,
            serverPortOverrides = ServerPortOverrides(serverPort = null, wssPort = null, mcpServerPort = null),
            mcpPermissionOverride = McpPermissionOverride.None,
            headless = false,
            appQaRunOptions = null,
            appQaReportDirectory = null,
            appQaPlanScenarioPath = null,
            appQaDiff = null,
        )

        val iterator = args.iterator()

        while (iterator.hasNext()) {
            when (val argument = iterator.next()) {
                "--plugin-dir" -> {
                    if (iterator.hasNext()) {
                        options = options.copy(pluginDirs = options.pluginDirs + iterator.next())
                    } else {
                        error("Expected a directory path after --plugin-dir")
                    }
                }

                "--log-level" -> {
                    if (iterator.hasNext()) {
                        val logLevel = when (iterator.next()) {
                            "DEBUG" -> JetWhaleLogLevel.DEBUG
                            "INFO" -> JetWhaleLogLevel.INFO
                            "WARN" -> JetWhaleLogLevel.WARN
                            "ERROR" -> JetWhaleLogLevel.ERROR
                            else -> error("Unknown log level specified after --log-level")
                        }
                        options = options.copy(logLevel = logLevel)
                    } else {
                        error("Expected a log level after --log-level")
                    }
                }

                "--server-port" -> options = options.copy(
                    serverPortOverrides = options.serverPortOverrides.copy(serverPort = iterator.nextPort(argument)),
                )

                "--wss-port" -> options = options.copy(
                    serverPortOverrides = options.serverPortOverrides.copy(wssPort = iterator.nextPort(argument)),
                )

                "--mcp-server-port" -> options = options.copy(
                    serverPortOverrides = options.serverPortOverrides.copy(mcpServerPort = iterator.nextPort(argument)),
                )

                "--mcp-allow-all-permissions" -> options = options.copy(mcpPermissionOverride = McpPermissionOverride(allowAll = true))

                "--headless" -> options = options.copy(headless = true)

                else -> options = parseAppQaOption(argument, iterator, options) ?: options
            }
        }

        return options
    }

    /** Reads one of the `--app-qa-*` options; null when [argument] is not one of them. */
    private fun parseAppQaOption(argument: String, iterator: Iterator<String>, options: JetWhaleCliOptions): JetWhaleCliOptions? = when (argument) {
        "--app-qa-run" -> options.copy(
            headless = true,
            appQaRunOptions = options.appQaRunOptionsOrEmpty().let { it.copy(scenarioPaths = it.scenarioPaths + iterator.nextValue(argument)) },
        )

        "--app-qa-items" -> options.copy(appQaRunOptions = options.appQaRunOptionsOrEmpty().copy(itemIds = iterator.nextValue(argument).split(',').map(String::trim)))

        "--app-qa-capability" -> options.copy(appQaRunOptions = options.appQaRunOptionsOrEmpty().let { it.copy(capabilities = it.capabilities + iterator.nextValue(argument)) })

        "--app-qa-diff" -> options.copy(appQaDiff = AppQaDiff(diffFile = iterator.nextValue(argument), diffBase = options.appQaDiff?.diffBase))

        "--app-qa-diff-base" -> options.copy(appQaDiff = options.appQaDiff?.copy(diffBase = iterator.nextValue(argument)) ?: error("--app-qa-diff-base needs --app-qa-diff before it"))

        "--app-qa-report" -> options.copy(appQaReportDirectory = iterator.nextValue(argument))

        "--app-qa-plan" -> options.copy(appQaPlanScenarioPath = iterator.nextValue(argument))

        else -> null
    }

    private fun JetWhaleCliOptions.appQaRunOptionsOrEmpty(): AppQaRunOptions = appQaRunOptions ?: AppQaRunOptions(scenarioPaths = emptyList(), itemIds = null, capabilities = emptyList())

    private fun Iterator<String>.nextValue(option: String): String {
        if (!hasNext()) error("Expected a value after $option")
        return next()
    }

    private fun Iterator<String>.nextPort(option: String): Int {
        if (!hasNext()) error("Expected a port number after $option")
        val rawPort = next()
        val port = rawPort.toIntOrNull()
        check(port != null && port in 1..65535) { "Expected a port number in 1..65535 after $option, but was: $rawPort" }
        return port
    }
}
