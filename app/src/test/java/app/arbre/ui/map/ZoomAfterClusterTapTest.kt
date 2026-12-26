package app.arbre.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomAfterClusterTapTest {

    @Test
    fun avance_de_deux_niveaux() {
        assertEquals(13.5, zoomAfterClusterTap(11.5, 22.0), 1e-9)
    }

    @Test
    fun ne_depasse_pas_le_zoom_max() {
        assertEquals(22.0, zoomAfterClusterTap(21.0, 22.0), 1e-9)
        assertEquals(22.0, zoomAfterClusterTap(22.0, 22.0), 1e-9)
    }
}
