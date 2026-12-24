package com.jaac.avoqado_tpv.features.tables.domain

import com.jaac.avoqado_tpv.features.tables.domain.model.DiningTable
import kotlin.math.abs

/** Dónde va la ficha de una mesa en el plano, en dp: su esquina de arriba a la izquierda y su tamaño. */
internal data class LugarDeMesa(val x: Float, val y: Float, val ancho: Float, val alto: Float)

/** [alto]: lo visible o, si las mesas no caben, más (el plano se desliza). */
internal data class Acomodo(val lugares: Map<String, LugarDeMesa>, val alto: Float)

/** Lo que queda entre dos fichas. Con 4 dp caben cinco mesas seguidas en los 344 dp de la terminal, sin moverse de su lugar. */
private const val AIRE = 4f

/** Un pelo de tolerancia: dos fichas que apenas se tocan por el redondeo no chocan. */
private const val PELO = 0.01f

/** Cuántos cuadros mide un área en el editor del DASHBOARD (`gridOf`): columnas y renglones. */
internal fun cuadricula(forma: String?): Pair<Int, Int> = when (forma) {
    "SQUARE" -> 40 to 40
    "TALL" -> 25 to 40
    else -> 40 to 25
}

/**
 * hz:9a3fa1e1:D4: dónde se dibuja cada mesa de un área. El DUEÑO las acomoda en una pantalla grande y aquí la ficha no se puede encoger
 * (dejaría de leerse): cada una va en su lugar, y la que quedaría encima de otra se corre al hueco más cercano. Nunca se enciman ni se
 * salen de lo ancho; si no caben en lo visible, siguen hacia abajo.
 */
internal fun acomodarMesas(mesas: List<DiningTable>, ancho: Float, alto: Float): Acomodo {
    val lugares = mutableMapOf<String, LugarDeMesa>()
    val encimadas = mutableListOf<Pair<String, LugarDeMesa>>()
    mesas.filter { it.hasPosition }
        .sortedWith(compareBy<DiningTable>({ it.positionY }, { it.positionX }, { it.id }))
        .forEach { mesa ->
            val suyo = mesa.lugarPropio(ancho, alto)
            if (lugares.values.none { it.chocaCon(suyo) }) lugares[mesa.id] = suyo else encimadas += mesa.id to suyo
        }
    encimadas.forEach { (id, suyo) -> lugares[id] = huecoMasCercano(suyo, lugares.values, ancho, alto) }
    return Acomodo(lugares, maxOf(alto, lugares.values.maxOfOrNull { it.y + it.alto } ?: 0f))
}

/** Un solo tamaño en todas las terminales, por forma. La redonda mide más: adentro de un círculo cabe menos letra. */
private fun DiningTable.medidas(): Pair<Float, Float> {
    if (shape == "ROUND") return 72f to 72f
    if (shape != "RECTANGLE") return 64f to 64f
    // Parada o acostada: como la estiró el DUEÑO y, si además la giró 90°, al revés.
    val (columnas, renglones) = cuadricula(areaFloorShape)
    val estiradaHaciaAbajo = (height ?: 0f) * renglones > (width ?: 0f) * columnas
    return if (estiradaHaciaAbajo != (rotation.mod(180) == 90)) 64f to 96f else 96f to 64f
}

/** Donde la puso el DUEÑO, sin salirse de lo visible. */
private fun DiningTable.lugarPropio(ancho: Float, alto: Float): LugarDeMesa {
    val (w, h) = medidas()
    return LugarDeMesa(
        x = ((positionX ?: 0f) * ancho - w / 2).coerceIn(0f, (ancho - w).coerceAtLeast(0f)),
        y = ((positionY ?: 0f) * alto - h / 2).coerceIn(0f, (alto - h).coerceAtLeast(0f)),
        ancho = w,
        alto = h,
    )
}

private fun LugarDeMesa.chocaCon(otro: LugarDeMesa): Boolean =
    x < otro.x + otro.ancho + AIRE - PELO && otro.x < x + ancho + AIRE - PELO &&
        y < otro.y + otro.alto + AIRE - PELO && otro.y < y + alto + AIRE - PELO

/** El hueco libre más cercano a [suyo]: primero en lo visible y, sólo si ahí ya no cabe, más abajo. Siempre hay uno. */
private fun huecoMasCercano(suyo: LugarDeMesa, puestas: Collection<LugarDeMesa>, ancho: Float, alto: Float): LugarDeMesa {
    // El hueco más cercano siempre pega con la orilla de otra mesa o sigue derecho desde su lugar: no hay que probar otros.
    val xs = (listOf(suyo.x) + puestas.flatMap { listOf(it.x + it.ancho + AIRE, it.x - AIRE - suyo.ancho) })
        .filter { it == suyo.x || (it >= 0f && it + suyo.ancho <= ancho + PELO) }.distinct().sortedBy { abs(it - suyo.x) }
    val ys = (listOf(suyo.y) + puestas.flatMap { listOf(it.y + it.alto + AIRE, it.y - AIRE - suyo.alto) })
        .filter { it >= 0f }.distinct().sortedBy { abs(it - suyo.y) }

    // De lo más cercano a lo más lejano: en cuanto uno queda más lejos que el mejor, los que siguen también.
    fun masCercano(alturas: List<Float>): LugarDeMesa? {
        var mejor: LugarDeMesa? = null
        var distancia = Float.MAX_VALUE
        for (x in xs) {
            val deLado = (x - suyo.x) * (x - suyo.x)
            if (deLado >= distancia) break
            for (y in alturas) {
                val d = deLado + (y - suyo.y) * (y - suyo.y)
                if (d >= distancia) break
                val lugar = suyo.copy(x = x, y = y)
                if (puestas.none { it.chocaCon(lugar) }) {
                    mejor = lugar
                    distancia = d
                    break
                }
            }
        }
        return mejor
    }
    return masCercano(ys.filter { it + suyo.alto <= alto + PELO }) ?: masCercano(ys) ?: suyo
}
