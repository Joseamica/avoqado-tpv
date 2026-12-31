package com.jaac.avoqado_tpv.features.shift.presentation

import com.jaac.avoqado_tpv.core.util.CurrencyFormatter
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.entity.LocalShiftSessionEntity
import com.jaac.avoqado_tpv.features.shift.data.repository.APERTURA_SIN_PERMISO
import com.jaac.avoqado_tpv.features.shift.data.repository.TEXTO_CAJA_ESPERA_A_QUIEN_PUEDA
import com.jaac.avoqado_tpv.features.shift.domain.LocalShiftSummary
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import java.math.BigDecimal
import java.math.RoundingMode

/** ABIERTA = verde; CERRADA = gris (toca abrirla); ATENCION = naranja (algo espera: cierre por confirmar, revisión, otra caja). */
enum class TonoDeCaja { ABIERTA, CERRADA, ATENCION }

/** Cómo se llama el estado de una caja guardada en este aparato: lo mismo en el Inicio, en Caja y en el historial (hz:ce2d6088:D4). */
fun LocalShiftSessionEntity.tituloDeCaja(): String = when {
    // Alguien aceptó usar la caja a la que se ligó: ésta deja de operar, pero nadie la cerró.
    adoptionAcceptedAt != null && closeOperationId == null -> "Apertura vinculada a otra caja"
    closeOperationId == null && localStatus == "CLOSED" -> "Caja cerrada o cerrándose en otro aparato"
    closeStatus == "REVIEW" || openingStatus == "REVIEW" -> "Caja pendiente de revisión"
    closeStatus == "CONFIRMED" -> "Caja cerrada"
    closeOperationId != null -> "Cierre pendiente"
    openingDisposition == "ADOPTED" -> "Apertura vinculada a otra caja"
    else -> "Caja abierta"
}

/** Sólo presenta hechos existentes. Nunca calcula ventas, esperado ni diferencia. */
data class CajaLocalPresentation(val session: LocalShiftSessionEntity, val summary: LocalShiftSummary) {
    val hasLocalClose get() = session.closeOperationId != null
    val canAdopt get() = session.openingDisposition == "ADOPTED" && session.adoptionAcceptedAt == null
    val title: String get() = session.tituloDeCaja()
    /** El color y el ícono del título (franja del inicio y pantalla Caja). Sigue las mismas ramas que [title]. */
    val tono: TonoDeCaja get() = when {
        !hasLocalClose && session.localStatus == "CLOSED" -> TonoDeCaja.ATENCION
        session.closeStatus == "REVIEW" || session.openingStatus == "REVIEW" -> TonoDeCaja.ATENCION
        session.closeStatus == "CONFIRMED" -> TonoDeCaja.CERRADA
        hasLocalClose || canAdopt -> TonoDeCaja.ATENCION
        else -> TonoDeCaja.ABIERTA
    }
    private val ignoredCount: Boolean get() = runCatching {
        val evidence = JsonParser.parseString(session.closeEvidenceJson).asJsonObject
        evidence.getAsJsonObject("operation")?.get("countApplied")?.takeUnless { it.isJsonNull }?.asBoolean == false ||
            evidence.getAsJsonObject("reconciliation")?.get("outcome")?.asString?.startsWith("IGNORED_") == true
    }.getOrDefault(false)
    /** Permisos 4d-3: el cierre se guardó con el PIN de un gerente (va dentro del cierre local). */
    private val cierreConPin: Boolean get() = runCatching {
        JsonParser.parseString(session.closeRequestJson).asJsonObject.has("autorizacionDelCierre")
    }.getOrDefault(false)
    /** Sólo el nombre que devolvió el SERVIDOR al confirmar; nunca uno local. */
    private val autorizo: String? get() = deLaOperacion("autorizadoPor")
    /** Codex código r1 #7: quién contó, también sólo del SERVIDOR. */
    private val conto: String? get() = deLaOperacion("contadoPor")
    private fun deLaOperacion(campo: String): String? = runCatching {
        JsonParser.parseString(session.closeEvidenceJson).asJsonObject.getAsJsonObject("operation")
            ?.get(campo)?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
    }.getOrNull()
    /**
     * hz:ce2d6088:D2 · El SERVIDOR rechazó la apertura o el cierre (HTTP 400, 404 o 422). El cierre nada lo vuelve a mandar; la apertura, sólo el
     * toque de una persona o abrir la caja siguiente (D3).
     * El motivo guardado («Apertura HTTP 404: …») no lo entiende la cajera: queda en el detalle, como código para soporte.
     */
    val aperturaRechazada get() = session.openingStatus == "REVIEW"
    private val cierreRechazado get() = session.closeStatus == "REVIEW" && session.lastError?.startsWith("Cierre HTTP") == true
    private fun conCodigo(texto: String) = listOfNotNull(texto,
        session.lastError?.let { Regex("^(Apertura|Cierre) HTTP \\d+").find(it) }?.let { "Código para soporte: ${it.value}." }).joinToString(" ")
    val notice: String? get() = when {
        !hasLocalClose && session.localStatus == "CLOSED" -> session.lastError ?: "Esta caja se cerró en otro aparato."
        aperturaRechazada -> TEXTO_APERTURA_RECHAZADA
        cierreRechazado -> TEXTO_CIERRE_RECHAZADO
        session.closeStatus == "REVIEW" -> session.lastError ?: "Hay cambios pendientes de revisar."
        session.closeStatus == "CONFIRMED" -> if (ignoredCount && session.cashReconciliationAction == "COUNTED")
            "El conteo no se aplicó al cierre." else null
        hasLocalClose -> "Pendiente de confirmar. Se enviará después de las ventas."
        canAdopt -> "Hay otra caja abierta. Revisa los dos fondos antes de usarla."
        session.openingStatus != "CONFIRMED" -> "Apertura guardada. Pendiente de confirmar."
        else -> null
    }
    val description: String get() = when {
        !hasLocalClose && session.localStatus == "CLOSED" -> session.lastError ?: "Se observó un cierre remoto. No se capturó un conteo en este aparato."
        session.closeStatus == "CONFIRMED" && ignoredCount -> "El cierre se confirmó; no se aplicó un conteo. Revisa el detalle del servidor."
        aperturaRechazada -> conCodigo("Lo cobrado en efectivo sigue guardado en esta terminal. Si la vuelve a rechazar, pide a un gerente que la revise.")
        cierreRechazado -> conCodigo("El cierre sigue guardado en esta terminal.")
        session.closeStatus == "REVIEW" -> session.lastError ?: "Se conserva la intención original; requiere revisión."
        hasLocalClose && session.closeStatus != "CONFIRMED" -> "Las ventas pendientes se enviarán antes del cierre. El cierre permanece guardado; todavía no es un corte definitivo."
        canAdopt -> "El servidor ya tenía otra caja. Los dos fondos se conservan separados. Adoptarla sólo cambia los gestos nuevos."
        session.openingStatus != "CONFIRMED" && session.lastError?.startsWith(APERTURA_SIN_PERMISO) == true -> TEXTO_CAJA_ESPERA_A_QUIEN_PUEDA
        session.openingStatus != "CONFIRMED" -> "Se enviará al recuperar la conexión. Otros aparatos todavía pueden mostrar otra caja."
        else -> "Los importes completos del corte se consultan en el servidor."
    }
    val knownLines: List<String> get() = buildList {
        val fundLabel = if (session.openingKind == "REMOTE") "Fondo de la caja" else "Fondo capturado"
        add(summary.startingCash?.let { "$fundLabel: ${money(it)}" } ?: "Fondo no disponible")
        if (session.openingDisposition == "ADOPTED") add(session.remoteStartingCash?.toBigDecimalOrNull()?.let {
            "Fondo de la caja vinculada: ${money(it)}"
        } ?: "Fondo de la caja vinculada no disponible")
        when (session.cashReconciliationAction) {
            "COUNTED" -> add(summary.countedCash?.let { "Conteo capturado: ${money(it)}" } ?: "Conteo no disponible")
            "SKIPPED" -> add("Cierre sin conteo")
        }
        if (hasLocalClose && cierreConPin) {
            conto?.let { add("Contó: $it") }
            add(when {
                autorizo != null -> "Autorizó: $autorizo"
                session.closeStatus == "REVIEW" -> "Autorización: el cierre quedó en revisión"
                else -> "Autorización por confirmar"
            })
        }
        add("Ventas, efectivo esperado y diferencia: no disponibles aquí")
    }
    fun paper(): String = buildString {
        append("RESUMEN DE CAJA\nPROVISIONAL\n\n")
        append(title).append("\n\n")
        knownLines.forEach { append(it).append("\n\n") }
        if (aperturaRechazada || cierreRechazado) append(notice).append("\n\n")
        append(description).append("\n\n")
        append("NO ES UN CORTE DEFINITIVO\n\n")
        append("Caja local:\n").append(session.localSessionId).append("\n\n")
        append("Apertura UTC:\n").append(session.originalOpenedAt).append("\n\n")
        session.closedAtLocal?.let { append("Captura cierre UTC:\n").append(it).append('\n') }
    }
    private fun money(value: BigDecimal) = CurrencyFormatter.format(value.setScale(2, RoundingMode.UNNECESSARY))
}

internal const val TEXTO_APERTURA_RECHAZADA =
    "El servidor no aceptó la apertura de esta caja. Para volver a mandarla: Caja, «Revisar registros pendientes» y «Actualizar / enviar»."
/** Lo que dice «Cerrar caja» antes de confirmar, si esta caja no la aceptó el SERVIDOR. */
internal const val TEXTO_CERRAR_SIN_APERTURA =
    "El servidor no aceptó la apertura de esta caja. Si no queda ningún cobro por resolver, el cierre se guarda en este aparato y se enviará cuando el servidor acepte la caja."
private const val TEXTO_CIERRE_RECHAZADO =
    "El servidor no aceptó el cierre de esta caja, así que no se va a enviar solo. Pide a un gerente que lo revise."

/**
 * D97: el turno abierto llega del SERVIDOR sin `staff` (a propósito, para no cambiarle la respuesta a apps viejas).
 * Vacío o el «Unknown» de cachés viejas = no hay nombre que mostrar.
 */
fun Shift.nombreDeQuienAbrio(): String? = staffName.takeIf { it.isNotBlank() && it != "Unknown" }

/** Gson omite defaults Kotlin en cachés viejas: null conserva el contrato anterior. */
fun Shift.hasKnownFinancialTotals(): Boolean = financialTotalsKnown != false

/** Texto de las métricas del DTO acreditado; null nunca se transforma en cuatro ceros de cache. */
fun Shift.financialDisplayLines(): List<Pair<String, String>>? {
    if (!hasKnownFinancialTotals()) return null
    fun money(value: BigDecimal) = CurrencyFormatter.format(value)
    return listOf("Ventas" to money(totalSales), "Productos" to totalProductsSold.toString(),
        "Órdenes" to totalOrders.toString(), "Propinas" to money(totalTips))
}

data class LocalCajaReview(
    val sessionId: String,
    val page: com.jaac.avoqado_tpv.features.shift.domain.LocalShiftObligationPage? = null,
    val cashEligible: Set<Long> = emptySet(),
    /** hz:876d904b:D1 · Llave del reembolso → lo que lee la cajera cuando el SERVIDOR lo rechazó para siempre. */
    val refundRejections: Map<String, String> = emptyMap(),
    /** hz:876d904b:D2 · ¿Quien mira puede soltar del cierre un reembolso rechazado? (`tpv-shifts:close`, Codex r1 #5). */
    val puedeLiberarReembolsos: Boolean = false,
    val busy: Boolean = false,
    val error: String? = null,
)
