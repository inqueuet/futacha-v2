package com.valoser.futacha

import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit 77: a retry while the first request still waits is not "already accepted"; after a failure it is new. */
class AppFunctionCommandIdsTest {
    @Test
    fun aPendingIdIsNotReportedAsAccepted() {
        val ids = AppFunctionCommandIds(maxAccepted = 2)
        assertEquals(AppFunctionCommandIdState.New, ids.begin("a"))
        assertEquals(AppFunctionCommandIdState.Pending, ids.begin("a"))
        ids.forget("a")
        assertEquals(AppFunctionCommandIdState.New, ids.begin("a"))
        ids.accept("a")
        assertEquals(AppFunctionCommandIdState.Accepted, ids.begin("a"))
    }

    @Test
    fun onlyTheNewestAcceptedIdsAreKept() {
        val ids = AppFunctionCommandIds(maxAccepted = 2)
        listOf("a", "b", "c").forEach { ids.begin(it); ids.accept(it) }
        assertEquals(AppFunctionCommandIdState.New, ids.begin("a"))
        assertEquals(AppFunctionCommandIdState.Accepted, ids.begin("c"))
    }

    // Audit 78: the same id from another client, or for another action, was answered "already accepted".
    @Test
    fun anIdIsPerCallerAndPerAction() {
        val ids = AppFunctionCommandIds(maxAccepted = 8)
        val first = appFunctionCommandIdKey("com.example.a", "openBoard", "1")
        ids.begin(first)
        ids.accept(first)
        assertEquals(AppFunctionCommandIdState.Accepted, ids.begin(appFunctionCommandIdKey("com.example.a", "openBoard", "1")))
        assertEquals(AppFunctionCommandIdState.New, ids.begin(appFunctionCommandIdKey("com.example.b", "openBoard", "1")))
        assertEquals(AppFunctionCommandIdState.New, ids.begin(appFunctionCommandIdKey("com.example.a", "search", "1")))
    }
}
