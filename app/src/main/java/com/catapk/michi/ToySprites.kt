package com.catapk.michi

import android.graphics.Bitmap

/**
 * Genera los gráficos en pixel art (paleta cálida con contorno marrón oscuro,
 * a juego con el estilo de Michi) para los corazones y los juguetes.
 */
object ToySprites {

    val heart: Bitmap by lazy {
        rasterize(
            rows = arrayOf(
                ".oo...oo.",
                "oHPo.oPPo",
                "oHPPoPPPo",
                "oPPPPPPSo",
                ".oPPPPSo.",
                "..oPPSo..",
                "...oSo...",
                "....o....",
            ),
            palette = mapOf(
                'o' to 0xFF6E242E.toInt(),
                'P' to 0xFFE85A6B.toInt(),
                'H' to 0xFFFFB3BC.toInt(),
                'S' to 0xFFC83A4E.toInt(),
            ),
        )
    }

    val laserFrames: Array<Bitmap> by lazy {
        val pal = mapOf(
            'g' to 0x44FF3B30.toInt(),
            'm' to 0x99FF3B30.toInt(),
            'r' to 0xFFFF2D20.toInt(),
            'b' to 0xFFFF7A66.toInt(),
            'w' to 0xFFFFF3EC.toInt(),
        )
        arrayOf(
            rasterize(
                arrayOf(
                    "......gggg......",
                    "....ggmmmmgg....",
                    "...gmmrrrrrmg...",
                    "..gmrrrrrrrrgm..",
                    "..gmrrbbbbrrgm..",
                    ".gmrrbbwwbbrrgm.",
                    ".gmrrbbwwbbrrgm.",
                    ".gmrrrbbbbrrrgm.",
                    ".gmrrrrrrrrrrgm.",
                    "..gmrrrrrrrrgm..",
                    "..gmmrrrrrrmmg..",
                    "...ggmmmmmmgg...",
                    ".....gggggg.....",
                ),
                pal,
            ),
            rasterize(
                arrayOf(
                    ".....gggggg.....",
                    "...ggmmmmmmgg...",
                    "..gmmrrrrrrmmg..",
                    ".gmrrrrrrrrrrgm.",
                    ".gmrrbbbbbbbrgm.",
                    "gmrrbwwwwwwbrrgm",
                    "gmrrbwwwwwwbrrgm",
                    ".gmrrbbbbbbbrgm.",
                    ".gmrrrrrrrrrrgm.",
                    "..gmrrrrrrrrgm..",
                    "..gmmrrrrrrmmg..",
                    "...ggmmmmmmgg...",
                    ".....gggggg.....",
                ),
                pal,
            ),
        )
    }

    val yarnBall: Bitmap by lazy {
        rasterize(
            rows = arrayOf(
                ".....oooooo.....",
                "...ooHHBBBBoo...",
                "..oHHBBSSBBBBoo.",
                ".oHBBSSBBHHBBBBo",
                ".oBSSBBHHBBBBSSo",
                "oSSBBHHBBBBSSBBoo",
                "oBBHHBBBBSSBBHHBo",
                "oHHBBBBSSBBHHBBSo",
                "oBBBBSSBBHHBBSSBo",
                "oBBSSBBHHBBSSBBBo",
                "oSSBBHHBBSSBBBBSo",
                ".oBHHBBSSBBBBSSo",
                ".oHBBSSBBBBSSBBoo",
                "..oSSBBBBSSBBoo.",
                "...ooBBSSBBoo...",
                ".....oooooo.....",
            ),
            palette = mapOf(
                'o' to 0xFF3B2A1A.toInt(),
                'B' to 0xFFD96846.toInt(),
                'H' to 0xFFF3A784.toInt(),
                'S' to 0xFFA23E24.toInt(),
            ),
        )
    }

    val feather: Bitmap by lazy {
        rasterize(
            rows = arrayOf(
                ".......oo.......",
                "......oQQo......",
                "......oQQo......",
                ".....ooQQoo.....",
                "....oCCQQCCo....",
                "...oCCCQQCCCo...",
                "..oCCAAQQAACCo..",
                "..oAAAQQQAAAo...",
                ".oAAOQQQQQOAAo..",
                ".oAOQQQQQQQOAo..",
                "..oOOQOOOQOOo...",
                ".oOOOTOOOOTOOo..",
                "..oOOTTOOTTOo...",
                "...oTTTOOTTo....",
                "....oTTTTTo.....",
                ".....oTTTo......",
                "......oTo.......",
                ".......o........",
            ),
            palette = mapOf(
                'o' to 0xFF3B2A1A.toInt(),
                'Q' to 0xFFF6E7CE.toInt(),
                'C' to 0xFFFFE09E.toInt(),
                'A' to 0xFFF0A642.toInt(),
                'O' to 0xFFDF6C36.toInt(),
                'T' to 0xFFB84326.toInt(),
            ),
        )
    }

    val wandTip: Bitmap by lazy {
        rasterize(
            rows = arrayOf(
                "..oooooooo..",
                ".oHHWWWWWSo.",
                "oHWWWWWWWWSo",
                "oWWWWWWWWSSo",
                ".oSSSSSSSo..",
                "..ooRRRRoo..",
                "....oRRo....",
                ".....oo.....",
            ),
            palette = mapOf(
                'o' to 0xFF3B2A1A.toInt(),
                'W' to 0xFF9A6433.toInt(),
                'H' to 0xFFD29B63.toInt(),
                'S' to 0xFF6B421D.toInt(),
                'R' to 0xFFE85A6B.toInt(),
            ),
        )
    }

    val butterflyFrames: Array<Bitmap> by lazy {
        val pal = mapOf(
            'o' to 0xFF3B2A1A.toInt(),
            'O' to 0xFFF0942C.toInt(),
            'G' to 0xFFFFCB58.toInt(),
            'C' to 0xFFFFF4D6.toInt(),
        )
        arrayOf(
            // Alas abiertas arriba
            rasterize(
                arrayOf(
                    "..ooo........ooo..",
                    ".oOCCo..o.o.oCCOo.",
                    "oOOOGOo..o..oGOOOo",
                    "oOOGGGOo.o.oOGGGOo",
                    "oOOGGGGOoooOGGGGOo",
                    ".oOOOOOOGoGOOOOOo.",
                    "..ooOOOOoooOOOOoo.",
                    "..oOGGOo.o.oOGGOo.",
                    "..oOGCOo.o.oOCGOo.",
                    "...oOOo..o..oOOo..",
                    "....oo...o...oo...",
                ),
                pal,
            ),
            // Alas a media altura
            rasterize(
                arrayOf(
                    "........o.o.......",
                    "....ooo..o..ooo...",
                    "..ooOGOo.o.oOGOoo.",
                    ".oOOCGGOoooOGGCOOo",
                    ".oOOGGGGOoOGGGGOOo",
                    "..ooOOOOoooOOOOoo.",
                    "...oOGGOoooOGGOo..",
                    "...oOCOo.o.oOCOo..",
                    "....ooo..o..ooo...",
                    ".........o........",
                    ".................. ",
                ),
                pal,
            ),
            // Alas plegadas
            rasterize(
                arrayOf(
                    "........o.o.......",
                    "......oo.o.oo.....",
                    ".....oOOoooOOo....",
                    "....oOCGOoOGCOo...",
                    "....oOGGOoOGGOo...",
                    ".....oOOoooOOo....",
                    ".....oGGOoOGGo....",
                    "......oo.o.oo.....",
                    ".........o........",
                    ".........o........",
                    ".................. ",
                ),
                pal,
            ),
        )
    }

    val closeBadge: Bitmap by lazy {
        rasterize(
            rows = arrayOf(
                "....ooooooo....",
                "..ooCCCCCCCoo..",
                ".oCCBBBBBBBCCo.",
                ".oCBBBBBBBBBCo.",
                "oCBBCCBBBCCBBCo",
                "oCBBBCCBCCBBBCo",
                "oCBBBBCCCBBBBCo",
                "oCBBBBCCCBBBBCo",
                "oCBBBCCBCCBBBCo",
                "oCBBCCBBBCCBBCo",
                ".oCBBBBBBBBBCo.",
                ".oCCBBBBBBBCCo.",
                "..ooCCCCCCCoo..",
                "....ooooooo....",
            ),
            palette = mapOf(
                'o' to 0xFF3B2A1A.toInt(),
                'C' to 0xFFFFF5E8.toInt(),
                'B' to 0xFF9A402A.toInt(),
            ),
        )
    }

    private fun rasterize(rows: Array<String>, palette: Map<Char, Int>): Bitmap {
        val h = rows.size
        val w = rows.maxOf { it.trimEnd().length }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        for (y in 0 until h) {
            val line = rows[y]
            for (x in 0 until minOf(w, line.length)) {
                val color = palette[line[x]] ?: 0
                if (color != 0) bmp.setPixel(x, y, color)
            }
        }
        bmp.prepareToDraw()
        return bmp
    }
}
