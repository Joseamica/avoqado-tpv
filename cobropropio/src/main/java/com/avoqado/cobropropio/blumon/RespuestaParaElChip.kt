package com.avoqado.cobropropio.blumon

import com.avoqado.cobropropio.dominio.CampoDelBanco
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.red.Apariciones
import com.avoqado.cobropropio.red.Escalar
import com.avoqado.cobropropio.red.Respuesta

/**
 * Bloque 2: lo que la segunda generación del chip necesita del sobre de Blumon. Lee la MISMA respuesta que ya juzgó el `Clasificador`
 * y nunca cambia su desenlace; lo que falta o viene mal sólo cambia lo que se le entrega a la tarjeta. Nunca lanza ni registra valores.
 */
internal object RespuestaParaElChip {

    // 🔎 POR CONFIRMAR EN LA PAX (T18) y se ajusta en T19: las llaves del sobre de Blumon con el código EMV y el ARPC, y su
    // codificación. Único lugar donde viven.
    val RUTA_CODIGO_EMV: Array<String> = arrayOf("dataResponse", "emvResponseCode")
    val RUTA_ARPC: Array<String> = arrayOf("dataResponse", "arpc")

    /** [autorizacion] es la que ya sacó el `Clasificador`; `null` = no vino. */
    fun aprobada(respuesta: Respuesta, autorizacion: String?): RespuestaDelBanco.Aprobada {
        val sobre = apariciones(respuesta)
        return RespuestaDelBanco.Aprobada(
            codigoEmv = campo(sobre, RUTA_CODIGO_EMV),
            autorizacion = autorizacion?.let(CampoDelBanco::Presente) ?: CampoDelBanco.Falta,
            arpc = campo(sobre, RUTA_ARPC),
        )
    }

    fun rechazada(respuesta: Respuesta): RespuestaDelBanco.Rechazada =
        RespuestaDelBanco.Rechazada(campo(apariciones(respuesta), RUTA_CODIGO_EMV))

    /** La forma del sobre para el laboratorio: rutas, tipos y largos, nunca un valor. `null` = no trae un cuerpo que se pueda leer. */
    fun forma(respuesta: Respuesta): String? = apariciones(respuesta)?.forma()

    private fun apariciones(respuesta: Respuesta): Apariciones? = (respuesta as? Respuesta.Http)?.apariciones()

    /** Un sobre ambiguo (claves repetidas) no dice nada: `Falta`. Lo que está con otro tipo, también `null`, es `Invalido`. */
    private fun campo(sobre: Apariciones?, ruta: Array<String>): CampoDelBanco = when (val v = sobre?.takeIf { !it.ambigua }?.en(*ruta)) {
        null -> CampoDelBanco.Falta
        is Escalar.Texto -> CampoDelBanco.Presente(v.v)
        else -> CampoDelBanco.Invalido
    }
}
