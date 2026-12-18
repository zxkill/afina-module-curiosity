package dev.afina.modules.length_units

import org.junit.Assert.*
import org.junit.Test

class LengthUnitsTest {
    private fun conv(v: String, f: String, t: String): Double = LengthUnits.convert(v, f, t).getOrThrow()

    @Test fun metersToCentimeters() { assertEquals(250.0, conv("2.5", "m", "cm"), 0.0) }
    @Test fun kilometersToMeters() { assertEquals(1500.0, conv("1.5", "km", "m"), 0.0) }
    @Test fun inchesToMillimeters() { assertEquals(25.4, conv("1", "in", "mm"), 0.0) }
    @Test fun millimetersToInches() { assertEquals(1.0, conv("25.4", "mm", "in"), 0.0) }
    @Test fun zeroValue() { assertEquals(0.0, conv("0", "km", "in"), 0.0) }
    @Test fun negativeValue() { assertEquals(-3.0, conv("-300", "cm", "m"), 0.0) }
    @Test fun roundingSixDigits() { assertEquals(0.333333, conv("1", "m", "km") * 333.333, 0.000001) }
    @Test fun roundingThird() { assertEquals(0.333333, conv("1", "mm", "m") * 333.333, 0.000001) }
    @Test fun roundingExact() { assertEquals(0.000001, conv("0.001", "mm", "m"), 0.0) }
    @Test fun unknownFromUnit() { assertEquals("invalid_unit", LengthUnits.convert("1", "ft", "m").exceptionOrNull()?.message) }
    @Test fun unknownToUnit() { assertEquals("invalid_unit", LengthUnits.convert("1", "m", "yd").exceptionOrNull()?.message) }
    @Test fun nonNumericValue() { assertEquals("invalid_value", LengthUnits.convert("abc", "m", "cm").exceptionOrNull()?.message) }
    @Test fun nonFiniteValue() { assertEquals("invalid_value", LengthUnits.convert("Infinity", "m", "cm").exceptionOrNull()?.message) }
    @Test fun blankValue() { assertEquals("invalid_value", LengthUnits.convert(" ", "m", "cm").exceptionOrNull()?.message) }
    @Test fun accessUserRequired() { assertEquals("user_required", LengthUnits.accessReason(null, false)) }
    @Test fun accessLocalOnly() { assertEquals("local_only", LengthUnits.accessReason("u1", true)) }
    @Test fun accessAllowed() { assertNull(LengthUnits.accessReason("u1", false)) }
}