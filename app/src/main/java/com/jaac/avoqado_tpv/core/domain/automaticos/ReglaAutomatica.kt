package com.jaac.avoqado_tpv.core.domain.automaticos

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import timber.log.Timber

/**
 * Un descuento en % que el dueño marcó «se pone solo en la caja» (hz:2eb4740a:D13). Baja con el catálogo. La [firma] la pone el SERVIDOR
 * y regresa tal cual en la venta; [daysOfWeek] empieza en 0 = domingo y las horas son «HH:mm» del negocio.
 */
data class ReglaAutomatica(
    val id: String,
    val name: String,
    val value: Double,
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
)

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
            .onFailure { Timber.w("Descuento automático ilegible, se salta: %s", it.message) }
            .getOrNull()
    }
}

/**
 * A mano y no por reflexión: Gson ignora los valores de fábrica de Kotlin y deja `null` donde el tipo no lo admite. Lo obligatorio que
 * falta truena aquí; un `null` explícito en una lista también, porque una lista vacía significa «todos».
 */
private fun JsonObject.aRegla() = ReglaAutomatica(
    id = get("id").asString,
    name = get("name").asString,
    value = get("value").asDouble,
    priority = get("priority")?.asInt ?: 0,
    scope = get("scope").asString,
    productIds = get("productIds")?.asJsonArray?.map { it.asString }.orEmpty(),
    categoryIds = get("categoryIds")?.asJsonArray?.map { it.asString }.orEmpty(),
    validFrom = textoOpcional("validFrom"),
    validUntil = textoOpcional("validUntil"),
    daysOfWeek = get("daysOfWeek")?.asJsonArray?.map { it.asInt }.orEmpty(),
    timeFrom = textoOpcional("timeFrom"),
    timeUntil = textoOpcional("timeUntil"),
    firma = get("firma").asString,
)

private fun JsonObject.textoOpcional(nombre: String): String? = get(nombre)?.takeUnless { it.isJsonNull }?.asString
