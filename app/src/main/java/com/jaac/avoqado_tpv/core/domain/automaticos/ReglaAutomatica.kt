package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import timber.log.Timber

/**
 * Un descuento que el dueño marcó «se pone solo en la caja» (hz:2eb4740a:D13): en % ([value]) o en pesos por pieza ([montoCents], D14),
 * uno solo de los dos. Con [customerGroupId] es sólo para los clientes de ese grupo, y su % viene en [porcentaje]: así las terminales que no
 * saben de grupos la saltan. Baja con el catálogo. La [firma] la pone el SERVIDOR y regresa tal cual en la venta; [daysOfWeek] empieza
 * en 0 = domingo y las horas son «HH:mm» del negocio.
 */
data class ReglaAutomatica(
    val id: String,
    val name: String,
    val value: Double?,
    val montoCents: Int? = null,
    val priority: Int = 0,
    val scope: String,
    val productIds: List<String> = emptyList(),
    val categoryIds: List<String> = emptyList(),
    val validFrom: String? = null,
    val validUntil: String? = null,
    val daysOfWeek: List<Int> = emptyList(),
    val timeFrom: String? = null,
    val timeUntil: String? = null,
    val firma: String,
    val customerGroupId: String? = null,
    val porcentaje: Double? = null,
) {
    /** Su %, sea general o de un grupo. */
    val porCiento: Double? get() = value ?: porcentaje
}

/**
 * Lo que bajó en UNA respuesta del catálogo: las reglas y la hora del SERVIDOR ([catalogAt]), en pareja con los dos relojes del aparato
 * cuando SALIÓ la petición: el monótono ([arranque] + [transcurridoAlBajar]) y el de pared ([relojDelAparatoAlBajar]). Sólo valen en
 * [venueId]: quien las usa compara con su sucursal, porque la firma de otro negocio no sale de esta caja.
 */
data class AutomaticosGuardados(
    val venueId: String,
    val reglas: List<ReglaAutomatica>,
    val catalogAt: String,
    val arranque: String,
    val transcurridoAlBajar: Long,
    val relojDelAparatoAlBajar: Long,
)

/** Cada regla se lee por separado: una ilegible se salta y no tumba el catálogo. Lo que no es una lista cuenta como que no vino. */
fun leerReglas(json: JsonElement?): List<ReglaAutomatica>? {
    if (json == null || !json.isJsonArray) return null
    return json.asJsonArray.mapNotNull { regla ->
        runCatching { regla.asJsonObject.aRegla() }
            .onFailure { Timber.w("Descuento automático %s ilegible, se salta: %s", (regla as? JsonObject)?.get("id"), it.message) }
            .getOrNull()
    }
}

/**
 * A mano y no por reflexión: Gson ignora los valores de fábrica de Kotlin y deja `null` donde el tipo no lo admite. Lo obligatorio que
 * falta truena aquí; un `null` explícito en una lista también, porque una lista vacía significa «todos». `requiere` trae lo que la caja
 * tiene que saber revisar antes de ponerla: esta versión sólo sabe de «GRUPO» (hz:2eb4740a:D14), así que con otra cosa ahí también truena.
 */
private fun JsonObject.aRegla(): ReglaAutomatica {
    val value = opcional("value")?.asDouble
    val montoCents = opcional("montoCents")?.asBigDecimal?.intValueExact() // `asInt` volvería 10.5 en 10
    val porcentaje = opcional("porcentaje")?.asDouble
    val grupo = opcional("customerGroupId")?.asString
    val requiere = opcional("requiere")?.asJsonArray?.map { it.asString }.orEmpty()
    require(listOfNotNull(value, porcentaje, montoCents).size == 1) { "lleva % o monto, uno solo" }
    require(montoCents == null || montoCents > 0) { "monto de $montoCents centavos" }
    require(requiere == if (grupo == null) emptyList() else listOf("GRUPO")) { "con grupo $grupo requiere $requiere" }
    require((if (grupo == null) porcentaje else value) == null) { "el % viene en el campo que no es" }
    return ReglaAutomatica(
        id = get("id").asString,
        name = get("name").asString,
        value = value,
        montoCents = montoCents,
        priority = get("priority")?.asInt ?: 0,
        scope = get("scope").asString,
        productIds = get("productIds")?.asJsonArray?.map { it.asString }.orEmpty(),
        categoryIds = get("categoryIds")?.asJsonArray?.map { it.asString }.orEmpty(),
        validFrom = opcional("validFrom")?.asString,
        validUntil = opcional("validUntil")?.asString,
        daysOfWeek = get("daysOfWeek")?.asJsonArray?.map { it.asInt }.orEmpty(),
        timeFrom = opcional("timeFrom")?.asString,
        timeUntil = opcional("timeUntil")?.asString,
        firma = get("firma").asString,
        customerGroupId = grupo,
        porcentaje = porcentaje,
    )
}

private fun JsonObject.opcional(nombre: String): JsonElement? = get(nombre)?.takeUnless { it.isJsonNull }
