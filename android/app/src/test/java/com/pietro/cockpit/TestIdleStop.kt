package com.pietro.cockpit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TestIdleStop {
    private val minute = 60_000L
    private val idle = IdleStop()
    private fun at(minutes: Int, busy: Boolean = false, landed: Boolean = false, lat: Double? = 45.0, lon: Double? = 9.0, acc: Float? = 10f) =
        idle.check(minutes * minute, busy, landed, lat, lon, acc)

    @Test fun stopsAfterTwoHoursInOnePlace() {
        for (m in 0..119) assertNull("$m", at(m, lat = 45.0 + (m % 3) * 0.001)) // wanders by 220 m, as indoors
        assertEquals(120 * minute, at(120))
    }

    @Test fun afterLandingHalfAnHourIsEnough() {
        for (m in 0..50) assertNull(at(m, busy = true))
        for (m in 51..79) assertNull("$m", at(m, landed = true))
        assertEquals(30 * minute, at(80, landed = true))
    }

    @Test fun movingFlyingOrRecordingKeepsItOn() {
        for (m in 0..600) assertNull("moving $m", at(m, lat = 45.0 + m * 0.0005)) // 55 m a minute: a walk
        for (m in 601..1200) assertNull("busy $m", at(m, busy = true))
        for (m in 1201..1319) assertNull("$m", at(m))
        assertEquals(120 * minute, at(1320))
    }

    @Test fun withoutAPositionTheTimeGoesOn() {
        assertNull(at(0))
        for (m in 1..119) assertNull(at(m, lat = null, lon = null, acc = null))
        assertEquals(120 * minute, at(120, lat = null, lon = null, acc = null))
    }

    @Test fun aPoorPositionIsNoMovement() {
        for (m in 0..119) assertNull(at(m, lat = 45.0 + (m % 2) * 0.01, acc = 2_000f))
        assertEquals(120 * minute, at(120, acc = 2_000f))
    }

    @Test fun theTaxiToTheRunwayStartsAgain() {
        for (m in 0..110) assertNull(at(m))
        for (m in 111..230) assertNull("$m", at(m, lat = 45.01))
        assertEquals(120 * minute, at(231, lat = 45.01))
    }
}
