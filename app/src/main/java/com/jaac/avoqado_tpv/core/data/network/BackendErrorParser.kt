package com.jaac.avoqado_tpv.core.data.network

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * Devuelve el `code` del cuerpo de error del servidor, o null si no hay uno CONFIABLE.
 *
 * Null cuando el cuerpo está vacío, no es JSON, no es un objeto, o no trae `code`: quien
 * decide dinero con esto (el `PaymentSyncWorker`) tiene que poder distinguir «el servidor
 * dijo ORDER_NOT_FOUND» de «no sé por qué fue el 404». Nunca se adivina leyendo el mensaje.
 */
fun parseBackendErrorCode(rawBody: String?): String? {
    val trimmedBody = rawBody?.trim().orEmpty()
    if (trimmedBody.isBlank()) return null

    return runCatching {
        val json = JsonParser.parseString(trimmedBody)
        if (!json.isJsonObject) return@runCatching null
        json.asJsonObject.get("code")?.takeUnless { it.isJsonNull }?.asString
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/**
 * hz:44e1b3e6:D1: ¿el SERVIDOR contestó que Avoqado retiró esta terminal? Su 401 no trae `code`, así que se busca la frase completa:
 * «retired» a secas también sale en `LEGACY_TOKEN_RETIRED`, que es una sesión vieja y no una terminal retirada.
 */
fun avisaQueFueRetirada(cuerpo: String?): Boolean = cuerpo?.contains("Terminal has been retired and cannot be used") == true

fun parseBackendErrorMessage(rawBody: String?, fallback: String): String {
    val trimmedBody = rawBody?.trim().orEmpty()
    if (trimmedBody.isBlank()) {
        return fallback.ifBlank { "Sin detalle del servidor" }
    }

    val parsedMessage = runCatching {
        val json = JsonParser.parseString(trimmedBody)
        if (!json.isJsonObject) return@runCatching null

        val obj = json.asJsonObject
        // El 403 de permiso llega en inglés y con el nombre técnico: «Permission 'orders:merge' required» (hz:9a3fa1e1:D4).
        obj.get("required")?.takeIf { obj.get("error") == JsonPrimitive("Forbidden") }?.let { falta ->
            return@runCatching textoDePermiso(runCatching { falta.asString }.getOrNull(), SIN_ESTE_PERMISO)
        }
        obj.get("message")?.takeUnless { it.isJsonNull }?.asString
            ?: obj.get("error")?.takeUnless { it.isJsonNull }?.asString
            ?: obj.get("code")?.takeUnless { it.isJsonNull }?.asString
    }.getOrNull()

    return parsedMessage?.takeIf { it.isNotBlank() } ?: trimmedBody.take(300)
}
