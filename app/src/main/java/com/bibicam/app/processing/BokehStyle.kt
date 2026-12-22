package com.bibicam.app.processing

/**
 * Gaya bentuk bokeh optik untuk live preview OpenGL ES 3.0 dan hasil JPEG.
 * Semua efek dijalankan berbasis kernel optik real-time di GPU dan dicocokkan pada CPU saat simpan JPEG.
 */
enum class BokehStyle(
    val id: Int,
    val label: String,
    val shortLabel: String,
    val description: String
) {
    OFF(0, "Mati", "Off", "Tanpa efek bokeh"),
    CREAMY(1, "Creamy", "Creamy", "Blur lembut merata dengan transisi natural"),
    DREAMY(2, "Dreamy", "Dreamy", "Blur lembut dengan pendaran cahaya halus"),
    SWIRLY(3, "Swirly", "Swirly", "Putaran tangensial ala lensa Petzval/Helios"),
    BUBBLE(4, "Bubble", "Bubble", "Lingkaran highlight dengan cincin tepi tegas"),
    HEXAGON(5, "Hexagon", "Hex", "Bentuk aperture segi enam klasik"),
    ANAMORPHIC(6, "Anamorphic", "Anamo", "Elips horizontal ala lensa bioskop");

    val isActive: Boolean get() = this != OFF

    companion object {
        val SELECTABLE = listOf(CREAMY, DREAMY, SWIRLY, BUBBLE, HEXAGON, ANAMORPHIC)

        fun fromStored(name: String?): BokehStyle {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: OFF
        }
    }
}

data class BokehConfig(
    val style: BokehStyle = BokehStyle.OFF,
    val intensity: Float = 0.65f,      // 0..1 (kekuatan blur & aperture)
    val focusRadius: Float = 0.28f,    // 0.12..0.55 (ukuran area tajam di sekitar titik fokus)
    val focusX: Float = 0.5f,          // 0..1 koordinat layar
    val focusY: Float = 0.5f           // 0..1 koordinat layar
) {
    val isActive: Boolean get() = style.isActive && intensity > 0.01f
}
