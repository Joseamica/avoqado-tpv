package com.jaac.avoqado_tpv.features.checkout.domain

import com.jaac.avoqado_tpv.features.checkout.domain.model.SelectedModifier
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierGroup
import com.jaac.avoqado_tpv.features.ordering.domain.ModifierType
import com.jaac.avoqado_tpv.features.ordering.domain.Product
import com.jaac.avoqado_tpv.features.ordering.domain.ProductModifier
import java.math.BigDecimal
import java.time.Instant

/*
 * hz:5fad4f26:D9. Lo que se elige en la hoja de extras de «Cobrar» (`ProductDetailSheet`): una lista con un [SelectedModifier] por
 * vez que se elige, igual que el POS de ANDROID y WINDOWS (`SeleccionDeExtras.kt` de avoqado-android, encargo a508f4).
 *
 * En un grupo con «repetir» la misma opción se elige varias veces («Verde ×2» = dos entradas con el mismo id). Así viaja al SERVIDOR
 * (`modifierIds` con el id repetido, en línea y sin red), que la cobra a su precio cada vez y guarda un renglón por vez; nada nuevo
 * en el contrato. Cada vez cuenta para el mínimo y el máximo del grupo, como Square: 2 de Verde + 1 de Roja = 3.
 */

/** ¿Este grupo enseña − n + en cada opción? Sólo si deja elegir varias y el negocio prendió «repetir», como en ANDROID. */
val ModifierGroup.dejaRepetir: Boolean get() = allowMultiple && allowRepeat

/** Cuántas veces se eligió algo en ESTE grupo (cuenta para su mínimo y su máximo). */
fun elegidasEnElGrupo(actuales: List<SelectedModifier>, grupo: ModifierGroup): Int = actuales.count { it.groupId == grupo.id }

/** Cuántas veces está elegida esta opción en ESTE grupo. */
fun vecesElegida(actuales: List<SelectedModifier>, grupo: ModifierGroup, extra: ProductModifier): Int =
    actuales.count { it.groupId == grupo.id && it.modifierId == extra.id }

/**
 * ¿Cabe una vez más? El máximo del grupo (si tiene) y el de la opción (`maxQuantity`, si tiene) mandan los dos. En un grupo que no
 * repite, cada opción va una sola vez.
 */
fun puedeSumar(actuales: List<SelectedModifier>, grupo: ModifierGroup, extra: ProductModifier): Boolean {
    val topeDelGrupo = grupo.effectiveMaxSelections
    if (topeDelGrupo != null && elegidasEnElGrupo(actuales, grupo) >= topeDelGrupo) return false
    val veces = vecesElegida(actuales, grupo, extra)
    if (!grupo.dejaRepetir) return veces == 0
    val topeDeLaOpcion = extra.maxQuantity
    return topeDeLaOpcion == null || veces < topeDeLaOpcion
}

/** Una vez más de esta opción, al final de la lista; si ya no cabe, la lista queda igual. */
fun sumarExtra(actuales: List<SelectedModifier>, grupo: ModifierGroup, extra: ProductModifier): List<SelectedModifier> =
    if (puedeSumar(actuales, grupo, extra)) actuales + extra.elegidoEn(grupo) else actuales

/** Una vez menos: quita la ÚLTIMA vez que se eligió esta opción en este grupo. */
fun restarExtra(actuales: List<SelectedModifier>, grupo: ModifierGroup, extra: ProductModifier): List<SelectedModifier> {
    val i = actuales.indexOfLast { it.groupId == grupo.id && it.modifierId == extra.id }
    return if (i < 0) actuales else actuales.toMutableList().also { it.removeAt(i) }
}

/**
 * Casilla o radio de un grupo que NO repite (la regla de siempre de la hoja): en el radio, tocar otra opción la cambia y tocar la
 * elegida la quita salvo que el grupo la exija; en la casilla, tocar la elegida la quita y una nueva entra si cabe en el máximo.
 */
fun alternarExtra(actuales: List<SelectedModifier>, grupo: ModifierGroup, extra: ProductModifier): List<SelectedModifier> {
    val elegida = vecesElegida(actuales, grupo, extra) > 0
    val sinEsta = actuales.filterNot { it.groupId == grupo.id && it.modifierId == extra.id }
    return when (grupo.type) {
        ModifierType.SINGLE_CHOICE -> when {
            !elegida -> actuales.filterNot { it.groupId == grupo.id } + extra.elegidoEn(grupo)
            grupo.effectiveMinSelections > 0 -> actuales
            else -> sinEsta
        }
        ModifierType.MULTIPLE_CHOICE -> when {
            elegida -> sinEsta
            else -> {
                val tope = grupo.effectiveMaxSelections
                if (tope != null && elegidasEnElGrupo(actuales, grupo) >= tope) actuales else actuales + extra.elegidoEn(grupo)
            }
        }
    }
}

/** ¿A este grupo le falta elegir para poder agregar el producto? */
fun faltaElegir(grupo: ModifierGroup, actuales: List<SelectedModifier>): Boolean =
    elegidasEnElGrupo(actuales, grupo) < grupo.effectiveMinSelections

/**
 * ¿Pide elegir más veces de las que esta hoja deja? Cuenta como la hoja (y como `seleccionesPosibles` del SERVIDOR): radio = 1,
 * casillas = una vez cada opción, repetir = hasta el `maxQuantity` de cada una (sin tope si alguna no lo tiene); el máximo del grupo
 * manda sobre todo. Pasa con un catálogo guardado por una versión anterior, que no trae «repetir» (Codex r1 #5): la hoja lo dice en
 * vez de dejar a la cajera en «Selecciona …» sin salida.
 */
fun minimoInalcanzable(grupo: ModifierGroup): Boolean {
    val posibles = when {
        grupo.modifiers.isEmpty() -> 0
        grupo.type == ModifierType.SINGLE_CHOICE -> 1
        !grupo.dejaRepetir -> grupo.modifiers.size
        grupo.modifiers.any { it.maxQuantity == null } -> Int.MAX_VALUE
        else -> grupo.modifiers.sumOf { it.maxQuantity ?: 0 }
    }
    val tope = grupo.effectiveMaxSelections?.let { minOf(it, posibles) } ?: posibles
    return grupo.effectiveMinSelections > tope
}

/**
 * ¿Hay que cerrar la hoja abierta? Sólo si el catálogo pintado cambió ESTE producto desde que se abrió (Codex r2 #1 y #2) y quedó
 * distinto del que se abrió: otros grupos, otro precio, agotado o ya no está. La hoja nunca cambia de producto sola: el abierto
 * puede ser más nuevo que el catálogo pintado (escaneado con internet), y cambiarlo vendería la copia vieja o borraría lo elegido.
 * La hora del catálogo (`catalogAt`) no cuenta: cambia en cada refresco aunque el producto sea el mismo.
 */
fun productoCambio(abierto: Product, catalogoAlAbrir: List<Product>, catalogoAhora: List<Product>): Boolean {
    val antes = catalogoAlAbrir.firstOrNull { it.id == abierto.id }?.firma()
    val ahora = catalogoAhora.firstOrNull { it.id == abierto.id }?.firma()
    return ahora != antes && ahora != abierto.firma()
}

private fun Product.firma() = Triple(price.stripTrailingZeros(), modifierGroups, available)

/**
 * ¿La hoja ya no puede vender lo que tiene? Se revisa al abrir, cada vez que cambia el catálogo y al tocar «Agregar al carrito».
 * Dos casos: el de [productoCambio] (el catálogo cambió ESTE producto con la hoja abierta) y el de Codex r3 #1: la hoja se abrió con
 * una copia más VIEJA que la del catálogo (un resultado de búsqueda tocado justo cuando llegó el catálogo nuevo) y son distintas.
 * «Más vieja» se mide con `catalogAt`, la hora del SERVIDOR: un producto escaneado más nuevo que el catálogo pintado no se toca. Sin
 * hora en el catálogo no se sabe cuál es más nueva y la hoja se queda.
 */
fun hojaVencida(abierto: Product, catalogoAlAbrir: List<Product>, catalogoAhora: List<Product>): Boolean {
    if (productoCambio(abierto, catalogoAlAbrir, catalogoAhora)) return true
    val copia = catalogoAhora.firstOrNull { it.id == abierto.id } ?: return false
    if (copia.firma() == abierto.firma()) return false
    val horaDeLaCopia = instante(copia.catalogAt) ?: return false
    val horaDeLaHoja = instante(abierto.catalogAt) ?: return true
    return horaDeLaCopia.isAfter(horaDeLaHoja)
}

private fun instante(iso: String?): Instant? = iso?.let { runCatching { Instant.parse(it) }.getOrNull() }

/** El botón de la hoja mientras falta elegir: si el grupo no se puede completar, baja a las instrucciones (no actualiza nada). */
fun textoDelBotonPendiente(grupo: ModifierGroup): String =
    if (minimoInalcanzable(grupo)) "Ver cómo actualizar" else "Selecciona ${grupo.name}"

/**
 * Cómo se lee en el carrito: la misma opción del mismo grupo una vez con su número delante («2x Verde»), en el orden en que apareció
 * por primera vez, igual que ANDROID. Se junta por grupo + opción, no por nombre: «Verde» de dos grupos son dos elecciones (Codex r1
 * #6). Con «x» y no «×»: las impresoras en PC850/PC437 no tienen «×». Sin repetidos, la lista sale igual.
 */
fun juntarExtrasRepetidos(extras: List<SelectedModifier>): List<String> {
    val cuantos = LinkedHashMap<Pair<String, String>, Pair<String, Int>>()
    extras.forEach { e ->
        val llave = e.groupId to e.modifierId
        cuantos[llave] = e.modifierName to ((cuantos[llave]?.second ?: 0) + 1)
    }
    return cuantos.values.map { (nombre, n) -> if (n > 1) "${n}x $nombre" else nombre }
}

private fun ProductModifier.elegidoEn(grupo: ModifierGroup) = SelectedModifier(
    groupId = grupo.id,
    groupName = grupo.name,
    modifierId = id,
    modifierName = name,
    priceInCents = priceAdjustment.multiply(BigDecimal(100)).toInt(),
)
