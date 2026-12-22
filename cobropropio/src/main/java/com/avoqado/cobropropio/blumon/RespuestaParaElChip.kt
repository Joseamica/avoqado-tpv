package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.dominio.CampoDelBanco
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.entrega
import com.avoqado.cobropropio.red.Apariciones
import com.avoqado.cobropropio.red.Escalar
import com.avoqado.cobropropio.red.Respuesta

/**
 * Bloque 2: lo que la segunda generación del chip necesita de lo que contestó Blumon. Se usa DESPUÉS del `Clasificador` y nunca cambia
 * su desenlace; lo que falta o viene mal sólo cambia lo que se le entrega a la tarjeta. Nunca lanza ni registra valores.
 */
internal object RespuestaParaElChip {

    // Vistas en sobres reales de chip (`docs/AUDIT_AMEX_CHIP_FAILURE_SECOND_GENERATE.md`). En la PAX: `arpc` confirmada; `emvResponseCode`
    // no vino (en un aprobado vale `00`). Único lugar donde viven.
    val RUTA_CODIGO_EMV: Array<String> = arrayOf("dataResponse", "emvResponseCode")
    val RUTA_ARPC: Array<String> = arrayOf("dataResponse", "arpc")

    private const val APROBADO = "00"

    /** Los dos caracteres ASCII en hexadecimal, `00` como `3030`: visto en un sobre de producción. */
    private const val APROBADO_EN_HEX = "3030"

    /** La negativa genérica: lo que se le dice a la tarjeta si el rechazo no trae un código de dos caracteres (`TX_…`). */
    private const val NEGATIVA_GENERICA = "05"

    /**
     * Sólo para una respuesta que el `Clasificador` ya dio por aprobada; [autorizacion] es la que él sacó (`null` = no vino). Un sobre
     * ambiguo (claves repetidas) o sin cuerpo no llega aquí aprobado; si llegara, código y ARPC son `Falta`: no se inventa nada.
     */
    fun aprobada(respuesta: Respuesta, autorizacion: String?): RespuestaDelBanco.Aprobada {
        val sobre = apariciones(respuesta)?.takeIf { !it.ambigua }
        return RespuestaDelBanco.Aprobada(
            codigoEmv = sobre?.let(::codigoDelAprobado) ?: CampoDelBanco.Falta,
            autorizacion = autorizacion?.let(CampoDelBanco::Presente) ?: CampoDelBanco.Falta,
            arpc = sobre?.let(::arpc) ?: CampoDelBanco.Falta,
        )
    }

    /** [codigo] es el de `DesenlaceDeVenta.Rechazada`: un rechazo definitivo no trae `dataResponse`. Siempre da `COMPLETA`, y nunca `00`. */
    fun rechazada(codigo: String): RespuestaDelBanco.Rechazada =
        RespuestaDelBanco.Rechazada(CampoDelBanco.Presente(codigo)).takeIf { codigo != APROBADO && it.entrega() == EntregaAlChip.COMPLETA }
            ?: RespuestaDelBanco.Rechazada(CampoDelBanco.Presente(NEGATIVA_GENERICA))

    /**
     * La forma del sobre para el laboratorio: rutas, tipos y largos. Los valores no salen, y una clave que podría ser un dato (no parece un
     * nombre, o trae 6 dígitos u 8 caracteres hexadecimales seguidos) sale como `clave(<largo>)`. `null` = no trae un cuerpo que se pueda leer.
     * Lo que sí pasa: rachas más cortas dentro de una clave con forma de nombre (`tagA1B2C3D` sale tal cual).
     */
    fun forma(respuesta: Respuesta): String? = apariciones(respuesta)?.forma()

    private fun apariciones(respuesta: Respuesta): Apariciones? = (respuesta as? Respuesta.Http)?.apariciones()

    /**
     * N31: el sandbox lo manda `null` o no lo manda; el `Clasificador` ya acreditó el aprobado, así que es `00` (como hace hoy la app).
     * Presente y distinto de `00` contradice al aprobado: `Invalido`.
     */
    private fun codigoDelAprobado(sobre: Apariciones): CampoDelBanco {
        val v = sobre.en(*RUTA_CODIGO_EMV)
        val es00 = v == null || v == Escalar.Nulo || (v is Escalar.Texto && (v.v == APROBADO || v.v == APROBADO_EN_HEX))
        return if (es00) CampoDelBanco.Presente(APROBADO) else CampoDelBanco.Invalido
    }

    /** `null` de JSON es que no vino, igual que en el `Clasificador`; otro tipo que no es texto es `Invalido`. */
    private fun arpc(sobre: Apariciones): CampoDelBanco = when (val v = sobre.en(*RUTA_ARPC)) {
        null, Escalar.Nulo -> CampoDelBanco.Falta
        is Escalar.Texto -> CampoDelBanco.Presente(v.v)
        else -> CampoDelBanco.Invalido
    }
}
