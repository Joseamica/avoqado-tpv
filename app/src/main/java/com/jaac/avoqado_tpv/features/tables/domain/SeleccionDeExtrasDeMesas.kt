package com.jaac.avoqado_tpv.features.tables.domain

import com.jaac.avoqado_tpv.features.tables.data.PendingRoundCart
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifier
import com.jaac.avoqado_tpv.features.tables.domain.model.MenuModifierGroup
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetailModifier

/*
 * hz:5fad4f26:D12. Lo que el MESERO elige en la hoja de extras de Mesas: una lista con una entrada por VEZ que se elige, con la misma
 * regla que «Cobrar» (`features/checkout/domain/SeleccionDeExtras.kt`, D9) y que el POS de ANDROID. Va copiada aquí porque Mesas no
 * importa de `features/ordering` ni de `features/checkout` (regla dura del plan, la vigila `TableMenuFamiliasTest`).
 *
 * En un grupo con «repetir», «Verde ×2» son dos entradas con el mismo id. Así viaja en la ronda (`modifierIds` con el id repetido, en
 * línea y en la cola sin red) y el SERVIDOR la cobra a su precio cada vez (`addItemsToOrder`: un renglón por id). Cada vez cuenta para
 * el mínimo y el máximo del grupo, como Square: 2 de Verde + 1 de Roja = 3.
 */

/** Una vez elegida una opción en un grupo. */
data class ExtraElegido(val grupoId: String, val extra: MenuModifier)

/** ¿Este grupo enseña − n + en cada opción? Sólo si deja elegir varias y el negocio prendió «repetir», como en ANDROID. */
val MenuModifierGroup.dejaRepetir: Boolean get() = allowMultiple && allowRepeat

/**
 * Lo que hay que elegir para poder agregar el producto. Sólo un grupo obligatorio exige su mínimo, y siempre al menos 1 aunque tenga
 * guardado 0 (como `minimoExigido` del SERVIDOR); un grupo opcional nunca bloquea aunque traiga mínimo, como ANDROID y «Cobrar».
 */
fun minimoExigido(grupo: MenuModifierGroup): Int = if (grupo.required) maxOf(1, grupo.minSelections ?: 1) else 0

/** Cuántas veces se eligió algo en ESTE grupo (cuenta para su mínimo y su máximo). */
fun elegidasEnElGrupo(actuales: List<ExtraElegido>, grupo: MenuModifierGroup): Int = actuales.count { it.grupoId == grupo.id }

/** Cuántas veces está elegida esta opción en ESTE grupo. */
fun vecesElegida(actuales: List<ExtraElegido>, grupo: MenuModifierGroup, extra: MenuModifier): Int =
    actuales.count { it.grupoId == grupo.id && it.extra.id == extra.id }

/** ¿Cabe una vez más? Mandan el máximo del grupo y el de la opción (`maxQuantity`); en un grupo que no repite, cada opción va una vez. */
fun puedeSumar(actuales: List<ExtraElegido>, grupo: MenuModifierGroup, extra: MenuModifier): Boolean {
    val topeDelGrupo = grupo.maxSelections
    if (topeDelGrupo != null && elegidasEnElGrupo(actuales, grupo) >= topeDelGrupo) return false
    val veces = vecesElegida(actuales, grupo, extra)
    if (!grupo.dejaRepetir) return veces == 0
    val topeDeLaOpcion = extra.maxQuantity
    return topeDeLaOpcion == null || veces < topeDeLaOpcion
}

/** Una vez más de esta opción; si ya no cabe, la lista queda igual. */
fun sumarExtra(actuales: List<ExtraElegido>, grupo: MenuModifierGroup, extra: MenuModifier): List<ExtraElegido> =
    if (puedeSumar(actuales, grupo, extra)) actuales + ExtraElegido(grupo.id, extra) else actuales

/** Una vez menos: quita la ÚLTIMA vez que se eligió esta opción en este grupo. */
fun restarExtra(actuales: List<ExtraElegido>, grupo: MenuModifierGroup, extra: MenuModifier): List<ExtraElegido> {
    val i = actuales.indexOfLast { it.grupoId == grupo.id && it.extra.id == extra.id }
    return if (i < 0) actuales else actuales.toMutableList().also { it.removeAt(i) }
}

/**
 * Radio o casilla de un grupo que NO repite: en el radio, tocar otra opción la cambia y tocar la elegida la quita salvo que el grupo
 * la exija; en la casilla, tocar la elegida la quita y una nueva entra si cabe en el máximo del grupo.
 */
fun alternarExtra(actuales: List<ExtraElegido>, grupo: MenuModifierGroup, extra: MenuModifier): List<ExtraElegido> {
    val elegida = vecesElegida(actuales, grupo, extra) > 0
    val sinEsta = actuales.filterNot { it.grupoId == grupo.id && it.extra.id == extra.id }
    return if (grupo.isSingleChoice) {
        when {
            !elegida -> actuales.filterNot { it.grupoId == grupo.id } + ExtraElegido(grupo.id, extra)
            minimoExigido(grupo) > 0 -> actuales
            else -> sinEsta
        }
    } else {
        when {
            elegida -> sinEsta
            else -> {
                val tope = grupo.maxSelections
                if (tope != null && elegidasEnElGrupo(actuales, grupo) >= tope) actuales else actuales + ExtraElegido(grupo.id, extra)
            }
        }
    }
}

/** ¿A este grupo le falta elegir para poder agregar el producto? */
fun faltaElegir(grupo: MenuModifierGroup, actuales: List<ExtraElegido>): Boolean = elegidasEnElGrupo(actuales, grupo) < minimoExigido(grupo)

/**
 * ¿Pide más veces de las que esta hoja deja elegir? Radio = 1, casillas = una vez cada opción, repetir = hasta el `maxQuantity` de cada
 * una (sin tope si alguna no lo tiene); el máximo del grupo manda sobre todo. Pasa con un menú guardado en la terminal por una versión
 * anterior, que no trae «repetir»: la hoja lo dice en vez de dejar al MESERO en «Selecciona …» sin salida.
 */
fun minimoInalcanzable(grupo: MenuModifierGroup): Boolean {
    val posibles = when {
        grupo.modifiers.isEmpty() -> 0
        grupo.isSingleChoice -> 1
        !grupo.dejaRepetir -> grupo.modifiers.size
        grupo.modifiers.any { it.maxQuantity == null } -> Int.MAX_VALUE
        else -> grupo.modifiers.sumOf { it.maxQuantity ?: 0 }
    }
    val tope = grupo.maxSelections?.let { minOf(it, posibles) } ?: posibles
    return minimoExigido(grupo) > tope
}

/** hz:9a3fa1e1:D4: lo elegido con el menú de ahora, que puede llegar con la hoja abierta: la opción que ya no está no cuenta. */
fun conElMenuDeAhora(grupos: List<MenuModifierGroup>, elegidos: List<ExtraElegido>): List<ExtraElegido> = elegidos.mapNotNull { elegido ->
    val opciones = grupos.firstOrNull { it.id == elegido.grupoId }?.modifiers.orEmpty()
    opciones.firstOrNull { it.id == elegido.extra.id }?.let { elegido.copy(extra = it) }
}

/** El texto del botón de la hoja: «Agregar», o qué grupo falta (el primero, en el orden en que se ven). */
fun textoDelBoton(grupos: List<MenuModifierGroup>, actuales: List<ExtraElegido>): String {
    val pendiente = grupos.firstOrNull { faltaElegir(it, actuales) } ?: return "Agregar"
    return if (minimoInalcanzable(pendiente)) "Falta actualizar el menú" else "Selecciona ${pendiente.name}"
}

/**
 * Lo elegido, como lo guarda el carrito de la ronda: en el orden de los grupos de la hoja y, dentro de cada grupo, en el orden en que
 * se eligió; una entrada por vez (el id repetido es lo que el SERVIDOR cobra cada vez).
 */
fun alCarrito(grupos: List<MenuModifierGroup>, actuales: List<ExtraElegido>): List<PendingRoundCart.Modifier> =
    grupos.flatMap { grupo -> actuales.filter { it.grupoId == grupo.id } }
        .map { PendingRoundCart.Modifier(id = it.extra.id, name = it.extra.name, price = it.extra.price) }

/**
 * Cómo se leen los extras de un renglón de la cuenta: la misma opción una vez con su número delante («2x Verde»), en el orden en que
 * apareció por primera vez, igual que «Cobrar» y ANDROID. Se junta por id (un id es de un solo grupo). Con «x» y no «×»: las impresoras
 * en PC850/PC437 no tienen «×». Sin repetidos sale igual que antes («Queso, Tocino»); sin extras, `null`.
 */
fun etiquetaDeExtras(extras: List<Pair<String, String>>): String? {
    if (extras.isEmpty()) return null
    val cuantos = LinkedHashMap<String, Pair<String, Int>>()
    extras.forEach { (id, nombre) -> cuantos[id] = nombre to ((cuantos[id]?.second ?: 0) + 1) }
    return cuantos.values.joinToString { (nombre, n) -> if (n > 1) "${n}x $nombre" else nombre }
}

/**
 * Los extras de un renglón YA enviado, como los contesta el SERVIDOR (Codex r1 #2): se juntan por la opción del menú (`modifierId` sin
 * aplanar, o `id` aplanado), nunca por nombre: un «Verde» de Salsas y otro de Guarniciones son dos opciones y salen «Verde, Verde».
 * `null` también si la respuesta no los trae: Gson deja la lista en `null` aunque el modelo diga que no.
 */
fun etiquetaDeExtrasEnviados(extras: List<OrderDetailModifier>?): String? =
    etiquetaDeExtras(extras.orEmpty().map { (it.modifierId ?: it.id.ifBlank { it.name }) to it.name })
