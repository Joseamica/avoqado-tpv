package com.avoqado.cobropropio.libreta

/** Lo que la cajera lee de un folio. Los textos reales viven en la app (`TextosDelMotor`); aquí sólo el valor. */
public enum class TextoDeLaCajera { LEYENDO, AUTORIZANDO, COBRADO, RECHAZADO, NO_SE_COBRO, NO_SE_PUDO_TERMINAR }

/** El texto, si ofrece cobrar en efectivo y si ofrece intentar con otra tarjeta. */
public data class LoQueVe(val texto: TextoDeLaCajera, val efectivo: Boolean, val otraTarjeta: Boolean)

/**
 * Tabla §3: de la fila del folio a lo que ve la cajera. `trabajoVivo` = hay un motor trabajando este folio ahora.
 * La evidencia APROBADO del SERVIDOR manda (C2); «No se cobró» sólo con el reverso ya salido.
 */
public fun textoDeLaCajera(f: IntentoEntity, trabajoVivo: Boolean): LoQueVe {
    if (f.servidorEvidencia == EvidenciaDelServidor.APROBADO) return LoQueVe(TextoDeLaCajera.COBRADO, false, !trabajoVivo)
    return when (f.estado) {
        EstadoDelIntento.APROBADO -> LoQueVe(TextoDeLaCajera.COBRADO, false, true)
        EstadoDelIntento.RECHAZADO -> LoQueVe(TextoDeLaCajera.RECHAZADO, true, true)
        EstadoDelIntento.NO_SALIO, EstadoDelIntento.NO_SE_COBRO -> LoQueVe(TextoDeLaCajera.NO_SE_COBRO, true, true)
        EstadoDelIntento.NO_SE ->
            if (f.reversoSalio) LoQueVe(TextoDeLaCajera.NO_SE_COBRO, true, true)
            else LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, false, true)
        EstadoDelIntento.ANOTADO ->
            if (trabajoVivo) LoQueVe(TextoDeLaCajera.LEYENDO, false, false)
            else LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, false, true)
        EstadoDelIntento.ENVIADO -> when {
            !trabajoVivo -> LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, false, true)
            f.reversoSalio -> LoQueVe(TextoDeLaCajera.NO_SE_COBRO, true, false)
            else -> LoQueVe(TextoDeLaCajera.AUTORIZANDO, false, false)
        }
        // ponytail: CANCELADA no está en la tabla §3 (es una cancelación, sin dinero abierto); se lee como «no se pudo terminar».
        EstadoDelIntento.CANCELADA -> LoQueVe(TextoDeLaCajera.NO_SE_PUDO_TERMINAR, false, true)
    }
}

/** ¿Este folio obliga a esperar antes del cierre de caja? */
public fun obligaAlCierre(f: IntentoEntity): Boolean {
    if (f.servidorEvidencia == EvidenciaDelServidor.APROBADO) return f.registro != EstadoDelRegistro.REGISTRADO
    return when (f.estado) {
        EstadoDelIntento.APROBADO -> f.registro == EstadoDelRegistro.PENDIENTE
        EstadoDelIntento.ANOTADO -> true
        EstadoDelIntento.ENVIADO -> !f.reversoSalio
        else -> false
    }
}
