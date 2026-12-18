package com.marios.swipephotocleaner.ui

/** Pure visit/access continuity checks, not Android permission or UI evidence. */
internal fun repairVisitFenceChecks(): Int {
    var cases = 0
    fun scenario(block: () -> Unit) {
        block()
        cases++
    }
    scenario {
        val fence = RepairVisitFence(true)
        val token = requireNotNull(fence.capture())
        repeat(5) { fence.observeReadAccess(true); check(fence.matches(token)) }
    }
    for (route in listOf("dateRepair", "sort", "compare")) {
        for (destination in listOf("home", "review", "settings")) scenario {
            val fence = RepairVisitFence(true)
            val token = requireNotNull(fence.capture())
            fence.onRouteChange(route, destination)
            fence.onRouteChange(destination, route)
            check(!fence.matches(token))
            check(fence.matches(fence.capture()))
        }
    }
    scenario {
        val fence = RepairVisitFence(true)
        val token = requireNotNull(fence.capture())
        fence.onRouteChange("dateRepair", "dateRepair")
        check(fence.matches(token))
    }
    scenario {
        val fence = RepairVisitFence(true)
        val token = requireNotNull(fence.capture())
        fence.onRouteChange("home", "settings")
        check(fence.matches(token))
    }
    scenario {
        val fence = RepairVisitFence(true)
        val token = requireNotNull(fence.capture())
        fence.observeReadAccess(false)
        check(!fence.matches(token) && fence.capture() == null)
        fence.observeReadAccess(true)
        check(!fence.matches(token) && fence.matches(fence.capture()))
    }
    scenario {
        val fence = RepairVisitFence(false)
        val token = fence.capture()
        check(token == null && !fence.matches(token))
        fence.observeReadAccess(true)
        check(!fence.matches(token))
    }
    scenario {
        val first = RepairVisitFence(true)
        val second = RepairVisitFence(true)
        check(!second.matches(first.capture()) && !first.matches(second.capture()))
    }
    scenario {
        val fence = RepairVisitFence(true)
        val original = requireNotNull(fence.capture())
        fence.observeReadAccess(false)
        fence.onRouteChange("sort", "home")
        fence.observeReadAccess(true)
        fence.onRouteChange("home", "sort")
        val fresh = requireNotNull(fence.capture())
        check(!fence.matches(original) && fence.matches(fresh))
        fence.observeReadAccess(false)
        fence.observeReadAccess(true)
        check(!fence.matches(fresh) && !fence.matches(original))
    }
    return cases
}
