package com.kitakkun.jetwhale.host.data.appqa

import com.kitakkun.jetwhale.host.model.AppQaPreferencesRepository
import com.kitakkun.jetwhale.host.model.AppQaShownInSidebarMutationKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import soil.query.MutationId
import soil.query.MutationKey
import soil.query.buildMutationKey

@ContributesBinding(AppScope::class, binding<AppQaShownInSidebarMutationKey>())
@Inject
class DefaultAppQaShownInSidebarMutationKey(
    private val appQaPreferencesRepository: AppQaPreferencesRepository,
) : AppQaShownInSidebarMutationKey,
    MutationKey<Unit, Boolean> by buildMutationKey(
        id = MutationId("appQaShownInSidebar"),
        mutate = { shown: Boolean -> appQaPreferencesRepository.updateShownInSidebar(shown) },
    )
