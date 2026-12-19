package com.kitakkun.jetwhale.host.cli

import kotlin.test.Test
import kotlin.test.assertEquals

class CommandLineArgumentsParserTest {
    @Test
    fun `--app-qa-run repeats into one run of every path, keeping the options given before it`() {
        val options = CommandLineArgumentsParser().parse(arrayOf("--app-qa-items", "a,b", "--app-qa-run", "work", "--app-qa-run", "scenarios"))

        assertEquals(AppQaRunOptions(scenarioPaths = listOf("work", "scenarios"), itemIds = listOf("a", "b"), capabilities = emptyList()), options.appQaRunOptions)
    }
}
