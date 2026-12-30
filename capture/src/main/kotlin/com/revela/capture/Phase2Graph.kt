package com.revela.capture

import com.revela.core.model.EventLog

/**
 * Phase-2 collector dependencies. Provided by the Application via
 * [Phase2GraphOwner] and reached from the notification service and the
 * location/calendar workers through applicationContext.
 */
class Phase2Graph(
    val eventLog: EventLog,
    val contactResolver: ContactResolver,
    val notificationDebouncer: NotificationDebouncer = NotificationDebouncer(),
    val locationCollector: LocationCollector,
    val calendarCollector: CalendarCollector,
    val stepsCollector: StepsCollector,
    val siteTracker: SiteTracker,
    /** False while the owner has paused observation. */
    val isEnabled: () -> Boolean = { true },
    /** [SiteService] was switched on, or off by Android, the maker of the phone or the owner. */
    val onSiteService: (running: Boolean) -> Unit = {},
)

interface Phase2GraphOwner {
    val phase2Graph: Phase2Graph
}
