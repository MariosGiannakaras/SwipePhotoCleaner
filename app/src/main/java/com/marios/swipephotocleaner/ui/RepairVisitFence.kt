package com.marios.swipephotocleaner.ui

/** Activity-local, main-thread-only identity. Leaving a repair route
 * (including access-gate navigation) or observing a read-access transition
 * retires all earlier tokens. Ordinary resumes with unchanged access do not.
 * No token survives Activity recreation or an unavailable capture. */
internal class RepairVisitFence(initialReadAccess: Boolean) {
    private var readAccess = initialReadAccess
    private var visit = Any()

    fun observeReadAccess(available: Boolean) {
        if (readAccess != available) {
            readAccess = available
            visit = Any()
        }
    }

    fun onRouteChange(from: String, to: String) {
        if (from != to && (from == "dateRepair" || from == "sort" || from == "compare")) visit = Any()
    }

    fun capture(): Any? = visit.takeIf { readAccess }

    fun matches(token: Any?): Boolean = readAccess && token === visit
}
