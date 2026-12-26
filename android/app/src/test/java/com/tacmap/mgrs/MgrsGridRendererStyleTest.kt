package com.tacmap.mgrs

import mil.nga.mgrs.grid.GridType
import org.junit.Assert.assertEquals
import org.junit.Test

class MgrsGridRendererStyleTest {

    @Test
    fun lineWidthAddsExactlyOnePhysicalPixelAfterDensityScaling() {
        assertEquals(7f, MgrsGridRenderer.lineWidthPx(GridType.HUNDRED_KILOMETER, 2f), 0f)
        assertEquals(5.4f, MgrsGridRenderer.lineWidthPx(GridType.TEN_KILOMETER, 2f), 0.0001f)
        assertEquals(4f, MgrsGridRenderer.lineWidthPx(GridType.KILOMETER, 2f), 0.0001f)
    }
}
