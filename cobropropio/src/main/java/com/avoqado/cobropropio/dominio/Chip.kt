package com.avoqado.cobropropio.dominio

/**
 * Bloque 2 (chip con NIP): un dato del sobre del banco tiene tres casos y no son lo mismo. `Falta` = no vino; `Invalido` = vino con
 * tipo o forma mala; `Presente` = vino (su forma la juzga [entrega]). El valor nunca sale en un `toString`.
 */
public sealed interface CampoDelBanco {
    public data object Falta : CampoDelBanco
    public data object Invalido : CampoDelBanco

    public data class Presente(val valor: String) : CampoDelBanco {
        override fun toString(): String = "Presente(<oculto>)"
    }
}

/** Lo que el motor le deja al lector para la segunda generación del chip. `toString`: sólo el caso de cada campo. */
public sealed interface RespuestaDelBanco {
    public class Aprobada(public val codigoEmv: CampoDelBanco, public val autorizacion: CampoDelBanco, public val arpc: CampoDelBanco) :
        RespuestaDelBanco {
        override fun toString(): String = "Aprobada(codigoEmv=$codigoEmv, autorizacion=$autorizacion, arpc=$arpc)"
    }

    public class Rechazada(public val codigoEmv: CampoDelBanco) : RespuestaDelBanco {
        override fun toString(): String = "Rechazada(codigoEmv=$codigoEmv)"
    }

    public data object SinRespuesta : RespuestaDelBanco
}

/** Lo que se le entregó a la tarjeta. `CARGA_RECHAZADA` lo decide el lector al cargar; nunca sale de [entrega]. */
public enum class EntregaAlChip { COMPLETA, SIN_ARPC, DATO_INVALIDO, CARGA_RECHAZADA, SIN_RESPUESTA }

private val CODIGO_EMV = Regex("^[0-9A-Z]{2}$")
private val AUTORIZACION = Regex("^[0-9A-Z]{1,6}$")
private val ARPC = Regex("^(?:[0-9A-F]{2}){4,16}$") // de 8 a 32 hexadecimales, de largo par

private fun CampoDelBanco.casa(forma: Regex): Boolean = this is CampoDelBanco.Presente && forma.matches(valor)

/** Sólo la FORMA de la respuesta: lo que se carga de verdad lo decide el lector. La autorización que falta se permite (el 89 no se carga). */
public fun RespuestaDelBanco.entrega(): EntregaAlChip = when (this) {
    RespuestaDelBanco.SinRespuesta -> EntregaAlChip.SIN_RESPUESTA
    is RespuestaDelBanco.Rechazada -> if (codigoEmv.casa(CODIGO_EMV)) EntregaAlChip.COMPLETA else EntregaAlChip.DATO_INVALIDO
    is RespuestaDelBanco.Aprobada -> when {
        !codigoEmv.casa(CODIGO_EMV) -> EntregaAlChip.DATO_INVALIDO
        autorizacion != CampoDelBanco.Falta && !autorizacion.casa(AUTORIZACION) -> EntregaAlChip.DATO_INVALIDO
        arpc == CampoDelBanco.Falta -> EntregaAlChip.SIN_ARPC
        !arpc.casa(ARPC) -> EntregaAlChip.DATO_INVALIDO
        else -> EntregaAlChip.COMPLETA
    }
}

public enum class TipoDeCriptograma { TC, AAC }

/** Cómo regresó la segunda generación del chip. */
public sealed interface RegresoDelChip {
    public data class Ok(val criptograma: TipoDeCriptograma) : RegresoDelChip
    public data class Codigo(val n: Int) : RegresoDelChip
    public data object Retirada : RegresoDelChip
    public data object SinAcreditar : RegresoDelChip
    public data object OmitidoPorPlazo : RegresoDelChip
    public data object NoSeLlamo : RegresoDelChip
}

/** La evidencia del chip de un folio. Se guarda como texto `<ENTREGA>|<REGRESO>` ([aTexto]); sin datos de la tarjeta ni del banco. */
public data class EvidenciaDelChip(val entrega: EntregaAlChip, val regreso: RegresoDelChip) {
    public fun aTexto(): String = "${entrega.name}|" + when (regreso) {
        is RegresoDelChip.Ok -> "OK:${regreso.criptograma.name}"
        is RegresoDelChip.Codigo -> "CODIGO:${regreso.n}"
        RegresoDelChip.Retirada -> "RETIRADA"
        RegresoDelChip.SinAcreditar -> "SIN_ACREDITAR"
        RegresoDelChip.OmitidoPorPlazo -> "OMITIDO_POR_PLAZO"
        RegresoDelChip.NoSeLlamo -> "NO_SE_LLAMO"
    }

    public companion object {
        public val FORMA: Regex = Regex(
            "^(COMPLETA|SIN_ARPC|DATO_INVALIDO|CARGA_RECHAZADA|SIN_RESPUESTA)\\|" +
                "(OK:(TC|AAC)|CODIGO:-?[0-9]{1,5}|RETIRADA|SIN_ACREDITAR|OMITIDO_POR_PLAZO|NO_SE_LLAMO)$",
        )

        /** `null` si el texto no tiene la [FORMA]. */
        public fun deTexto(texto: String): EvidenciaDelChip? {
            val m = FORMA.matchEntire(texto) ?: return null
            val regreso = m.groupValues[2]
            return EvidenciaDelChip(
                EntregaAlChip.valueOf(m.groupValues[1]),
                when {
                    regreso.startsWith("OK:") -> RegresoDelChip.Ok(TipoDeCriptograma.valueOf(m.groupValues[3]))
                    regreso.startsWith("CODIGO:") -> RegresoDelChip.Codigo(regreso.removePrefix("CODIGO:").toInt())
                    regreso == "RETIRADA" -> RegresoDelChip.Retirada
                    regreso == "SIN_ACREDITAR" -> RegresoDelChip.SinAcreditar
                    regreso == "OMITIDO_POR_PLAZO" -> RegresoDelChip.OmitidoPorPlazo
                    else -> RegresoDelChip.NoSeLlamo
                },
            )
        }
    }
}

/** `evidencia = null`: el chip terminó antes de `Leida`; sólo trae el cierre real de la ranura. */
public data class EvidenciaCapturada(val folio: AttemptId, val evidencia: EvidenciaDelChip?, val cierre: CierreDelLector)

/** Por qué se cortó una lectura por chip (viaja en `ResultadoDeLectura.Cortada`). */
public enum class CausaDelChip { NIP_NO_TECLEADO, NIP_INCORRECTO, TARJETA_RETIRADA }
