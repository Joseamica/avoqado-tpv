package com.avoqado.motorlab

import com.pax.dal.entity.EReaderType
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData

/**
 * El [ChipDePrueba] de verdad (medición de chip, 26-nov): le pide el contacto y la antena a [PaxDeLaTerminal], la misma PAX del
 * lector del motor, así que mide lo que el motor va a correr. Vive aparte porque :app compila `src/lector` y no conoce la medición.
 * Corre en el hilo de la medición, salvo [cancelarNip] y [pararSondeo]; el folio de [LectorPax] impide que la medición y el lector
 * usen la PAX a la vez.
 *
 * Privacidad: la de [PaxDeLaTerminal]. El registro del aparato nunca se descarga y se borra (`logcat -c`) antes y después de cada
 * sesión.
 */
internal class ChipDeLaTerminal(private val pax: PaxDeLaTerminal) : ChipDePrueba {

    override fun tarjetaPuesta(): Boolean = pax.ranuraOcupada()

    override fun prepararContacto(importeCentavos: Long): Int = pax.prepararContacto(importeCentavos)

    override fun prepararAntena(importeCentavos: Long): Int = pax.preparar(importeCentavos)

    override fun sondearChip(conAntena: Boolean, esperaMs: Long): Gano =
        if (conAntena) pax.sondearAmbos(esperaMs) else pax.sondearCon(EReaderType.ICC, esperaMs)

    override fun leerChip(oyente: IEmvTransProcessListener): Kernel = pax.leerChip(oyente)

    override fun tagDelChip(tag: Int): ByteArray? = pax.tagDelChip(tag)

    /** Las cargas y la segunda generación, con una marca justo antes y otra justo después, para medir sólo la llamada nativa. */
    override fun completar(respuesta: IssuerRspData, alEntrar: () -> Unit, alSalir: () -> Unit): Completado {
        val cargas = pax.cargarRespuesta(respuesta)
        val c = try {
            pax.segundaGeneracion(respuesta) { alEntrar(); true }!! // null sólo si la marca dijera que no
        } finally {
            alSalir()
        }
        return Completado(c.kernel, c.ac, cargas.entrego91, c.retNativo, cargas.fallidas)
    }

    override fun pararSondeo() = pax.pararSondeo()

    override fun cerrarIcc() = pax.cerrarIcc()

    override fun cerrarPicc() = pax.cerrarPicc()

    override fun cancelarNip() = pax.cancelarNip()
}
