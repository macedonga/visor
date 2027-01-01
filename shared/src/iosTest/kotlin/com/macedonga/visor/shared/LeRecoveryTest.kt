package com.macedonga.visor.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LeRecoveryTest {
    @Test fun leaveTheFirstConnectAloneThenSpaceOutScans() {
        val recovery = LeRecovery()
        assertFalse(recovery.refresh())
        val scans = (1..25).filter {
            recovery.missed()
            recovery.refresh()
        }
        assertEquals(listOf(2, 6, 14, 22), scans)
        recovery.connected()
        assertFalse(recovery.refresh())
        recovery.missed()
        assertFalse(recovery.refresh())
        recovery.missed()
        assertTrue(recovery.refresh())
    }

    @Test fun wakeOnTheSamePeripheralIsANewLink() {
        val held = LeLink<Any>()
        val glasses = Any()
        assertTrue(held.linked(glasses))
        val first = held.up.value
        assertFalse(held.linked(glasses))
        assertSame(first, held.up.value)
        held.sleeping = true
        assertTrue(held.renew(glasses))
        assertNull(held.up.value)
        assertFalse(held.sleeping)
        assertFalse(held.linked(glasses))
        assertSame(glasses, held.ended())
        assertTrue(held.linked(glasses))
        assertFalse(first === held.up.value)
    }

    @Test fun replaceAStaleRequestOnlyOnce() {
        val held = LeLink<Any>()
        val fresh = Any()
        assertTrue(held.renew(fresh))
        assertFalse(held.renew(Any()))
        assertFalse(held.linked(Any()))
        assertSame(fresh, held.ended())
        assertTrue(held.linked(fresh))
        assertSame(fresh, held.up.value?.target)
    }

    @Test fun radioResetClearsPendingRenewalAndOrdinaryDropNeedsNoReplacement() {
        val held = LeLink<Any>()
        held.linked(Any())
        held.renew(Any())
        held.ended()
        assertNull(held.replacement)
        assertTrue(held.linked(Any()))
        assertNull(held.ended())
        assertNull(held.up.value)
        assertTrue(held.linked(Any()))
    }
}
