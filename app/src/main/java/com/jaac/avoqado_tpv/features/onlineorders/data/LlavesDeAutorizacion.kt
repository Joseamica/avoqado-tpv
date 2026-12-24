package com.jaac.avoqado_tpv.features.onlineorders.data

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Las acciones de un folio de «Por pagar» que puede autorizar un gerente con su PIN. [YA_LLEGO] es la de uno ya pagado en línea
 * (hz:be9ff982:D1); la de un guardado es [LlavesDeAutorizacion.deYaLlego].
 */
enum class AccionDeFolio(val texto: String) {
    LISTO("listo"), ENTREGADO("entregado"), CANCELAR("cancelar"), PREPARAR("preparar"), YA_LLEGO("ya-llego")
}

/**
 * Permisos 4d-2 (hz:a3cf9914:D28): la llave que ata el PIN del gerente a ESE folio (o guardado) y ESA acción; la de «Ya llegó», además, al
 * total aceptado y a los beneficios que se quitan. 🔴 Mismo texto exacto que el SERVIDOR (`llavesDeAutorizacion.ts`): el PIN se pide
 * con esta llave y la ruta lo gasta con la suya.
 */
object LlavesDeAutorizacion {
    fun deFolio(accion: AccionDeFolio, orderId: String) = "pedido-en-linea:${accion.texto}:$orderId"

    fun deGuardado(guardadoId: String) = "pedido-guardado:cancelar:$guardadoId"

    /** `totalAceptado` y `quitar`: los MISMOS que van en el cuerpo de «Ya llegó» (sin ellos, `t-` y `q-`). */
    fun deYaLlego(guardadoId: String, totalAceptado: String?, quitar: List<String>?): String {
        val t = totalAceptado?.let { BigDecimal(it).movePointRight(2).setScale(0, RoundingMode.HALF_UP).toPlainString() } ?: "-"
        val q = quitar.orEmpty().distinct().sorted().joinToString("+").ifEmpty { "-" }
        return "pedido-guardado:ya-llego:$guardadoId:t$t:q$q"
    }
}
