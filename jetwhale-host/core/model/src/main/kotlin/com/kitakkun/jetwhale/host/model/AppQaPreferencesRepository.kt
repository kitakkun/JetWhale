package com.kitakkun.jetwhale.host.model

import kotlinx.coroutines.flow.StateFlow

/** What the host remembers for its App QA screen. */
interface AppQaPreferencesRepository {
    /** Whether the sidebar offers the App QA screen; on until the user turns it off. */
    val shownInSidebarFlow: StateFlow<Boolean>

    /**
     * The `.jetwhale/app-qa/runs` directories whose runs the screen lists, so past runs stay listed
     * after a restart.
     */
    val runsDirectoriesFlow: StateFlow<Set<String>>

    suspend fun updateShownInSidebar(shown: Boolean)

    suspend fun addRunsDirectory(runsDirectory: String)
}
