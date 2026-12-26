package com.tacmap.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinateDisplayTypeTest {
    @Test fun absentOrUnknownPreferenceDefaultsToMgrs() {
        assertEquals(CoordinateDisplayType.MGRS, CoordinateDisplayType.fromPersisted(null))
        assertEquals(CoordinateDisplayType.MGRS, CoordinateDisplayType.fromPersisted(""))
        assertEquals(CoordinateDisplayType.MGRS, CoordinateDisplayType.fromPersisted("unknown"))
    }

    @Test fun persistedEnumNamesRoundTrip() {
        CoordinateDisplayType.entries.forEach { type ->
            assertEquals(type, CoordinateDisplayType.fromPersisted(type.name))
        }
    }

    @Test fun nextCyclesThroughAllThreeAndBackToMgrs() {
        assertEquals(CoordinateDisplayType.WGS84, CoordinateDisplayType.MGRS.next)
        assertEquals(CoordinateDisplayType.UTM, CoordinateDisplayType.WGS84.next)
        assertEquals(CoordinateDisplayType.MGRS, CoordinateDisplayType.UTM.next)
        // three taps from anywhere lands you back where you started
        CoordinateDisplayType.entries.forEach { type ->
            assertEquals(type, type.next.next.next)
        }
        assertEquals(CoordinateDisplayType.entries.toSet(), CoordinateDisplayType.entries.map { it.next }.toSet())
    }

    @Test fun bearingUnitDefaultsToMilsAndRoundTrips() {
        assertEquals(BearingUnit.MILS, BearingUnit.fromPersisted(null))
        assertEquals(BearingUnit.MILS, BearingUnit.fromPersisted("unknown"))
        BearingUnit.entries.forEach { unit ->
            assertEquals(unit, BearingUnit.fromPersisted(unit.name))
            assertEquals(unit, unit.toggled.toggled)
        }
        assertEquals(BearingUnit.DEGREES, BearingUnit.MILS.toggled)
    }

    @Test fun bearingUnitCarriesOverOldGridMagneticDegreesChoice() {
        assertEquals(BearingUnit.DEGREES, BearingUnit.fromPersisted(null, legacyGridMagneticMils = false))
        assertEquals(BearingUnit.MILS, BearingUnit.fromPersisted(null, legacyGridMagneticMils = true))
        // a saved setting beats the old G-M flag
        assertEquals(BearingUnit.MILS, BearingUnit.fromPersisted("MILS", legacyGridMagneticMils = false))
    }

    @Test fun mapOrientationDefaultsNorthUpAndRoundTrips() {
        assertEquals(MapOrientationMode.NORTH_UP, MapOrientationMode.fromPersisted(null))
        assertEquals(MapOrientationMode.NORTH_UP, MapOrientationMode.fromPersisted("unknown"))
        MapOrientationMode.entries.forEach { mode ->
            assertEquals(mode, MapOrientationMode.fromPersisted(mode.name))
        }
    }

    @Test
    fun elevationUnitDefaultsToMetresAndRoundTrips() {
        assertEquals(ElevationUnit.METRES, ElevationUnit.fromPersisted(null))
        assertEquals(ElevationUnit.METRES, ElevationUnit.fromPersisted("unknown"))
        ElevationUnit.entries.forEach { unit ->
            assertEquals(unit, ElevationUnit.fromPersisted(unit.name))
            assertEquals(unit, unit.toggled.toggled)
        }
        assertEquals(ElevationUnit.FEET, ElevationUnit.METRES.toggled)
    }

    @Test
    fun elevationUnitLabels() {
        assertEquals("160 m", ElevationUnit.METRES.label(160.0))
        assertEquals("525 ft", ElevationUnit.FEET.label(160.0))
        assertEquals("0 ft", ElevationUnit.FEET.label(0.0))
        assertEquals("-100 ft", ElevationUnit.FEET.label(-30.48))
    }
}
