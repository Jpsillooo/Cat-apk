package com.catapk.michi

/** Tipos de juguete disponibles para Michi. Solo puede haber uno activo a la vez. */
enum class ToyType(val labelRes: Int) {
    LASER(R.string.toy_laser),
    YARN(R.string.toy_yarn),
    FEATHER(R.string.toy_feather),
    BUTTERFLY(R.string.toy_butterfly),
}

/**
 * Estado observable del juguete activo en coordenadas de pantalla (píxeles),
 * que [CatController] consulta para perseguirlo, acecharlo y golpearlo.
 */
data class ToyTarget(
    val type: ToyType,
    /** Posición objetivo en píxeles de pantalla (p. ej. la pluma o el punto rojo). */
    val x: Float,
    val y: Float,
    /** Velocidad actual en píxeles/segundo. */
    val vx: Float,
    val vy: Float,
    /** Si el usuario lo está sujetando o arrastrando ahora mismo. */
    val isHeld: Boolean,
    /** Radio visual aproximado en píxeles. */
    val radius: Float,
)
