package com.axelsarassamit.gx12

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.OffsetDateTime

class RideGpxParsingTest {
    @Test fun parsesNumericTimezoneOffsetsToTheCorrectInstant() {
        val value = "2026-12-13T08:15:30+07:00"
        assertEquals(OffsetDateTime.parse(value).toInstant().toEpochMilli(), RideGpx.parseTimestamp(value))
    }

    @Test fun rejectsMissingCoordinatesAsArgumentErrors() {
        try {
            RideGpx.parseCoordinate(null, "latitude")
            throw AssertionError("missing latitude accepted")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun malformedTimestampsRemainAbsent() {
        assertNull(RideGpx.parseTimestamp("not-a-time"))
    }
}
