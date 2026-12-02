package com.kitakkun.jetwhale.host.data.appqa

import com.kitakkun.jetwhale.host.model.AppQaPreferencesRepository
import com.kitakkun.jetwhale.host.model.AppQaShownInSidebarSubscriptionKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import soil.query.SubscriptionId
import soil.query.buildSubscriptionKey

@Inject
@ContributesBinding(AppScope::class)
class DefaultAppQaShownInSidebarSubscriptionKey(
    private val appQaPreferencesRepository: AppQaPreferencesRepository,
) : AppQaShownInSidebarSubscriptionKey by buildSubscriptionKey(
    id = SubscriptionId("app_qa_shown_in_sidebar"),
    subscribe = { appQaPreferencesRepository.shownInSidebarFlow },
)
