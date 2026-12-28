package com.avoqado.cobropropio.admision

import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.IMPORTE_MAXIMO_CENTAVOS
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.ResultadoKernel

internal sealed interface Admision {
    data class Admitida(val combinacion: Combinacion) : Admision
    data class NoAdmitida(val motivo: MotivoNoAdmitida) : Admision
}

/** Sólo el motivo: nunca un texto armado con tags. */
public enum class MotivoNoAdmitida {
    PERFIL_NO_MEDIDO,
    PERFIL_AMBIGUO,
    PIDE_NIP,
    LECTURA_INCOMPLETA,
    IMPORTE_NO_COINCIDE,
    MONEDA_O_PAIS,
    TIPO_DE_OPERACION,
    MARCA_Y_BIN_NO_COINCIDEN,
    CRIPTOGRAMA,
    CHIP_TODAVIA_NO,

    // Bloque 2 (chip con NIP).
    NIP_NO_TECLEADO,
    NIP_FALLIDO,
    NIP_NO_PERMITIDO,
}

/**
 * ¿Esta lectura puede ir al banco? Primero las reglas comunes (generalizan `lectorlab/PilotCardPolicy.kt` con el importe
 * real); luego tiene que encajar en exactamente UNA combinación medida (`Perfiles.MEDIDOS`, más `Perfiles.CHIP` si quien
 * llama abre el chip).
 */
internal object TablaDeAdmision {

    /** Largo en caracteres hex de cada tag obligatorio. */
    private val LARGOS = mapOf(0x9F27 to 2, 0x9F26 to 16, 0x9F36 to 4, 0x9F37 to 8, 0x9F02 to 12, 0x9F03 to 12,
        0x5F2A to 4, 0x9F1A to 4, 0x9C to 2, 0x82 to 4, 0x95 to 10, 0x9F34 to 6)

    /**
     * Los kernels de Visa y Amex sin contacto no devuelven el 9F03, y el de contacto (chip) con ninguna marca (medido): falta = cero.
     * El armado del mensaje lo manda en ceros.
     */
    private val SIN_9F03 = setOf(Marca.VISA, Marca.AMEX)

    /** Métodos del CVM (9F34) que el chip admite. */
    private val NIP_SIN_FIRMA = setOf(0x01, 0x04)

    private const val CERO_12 = "000000000000"
    private const val MEXICO = "0484"
    private val BANDA = Regex("[0-9]{13,19}D[0-9]{7,26}F?")
    private val PAIS_4 = Regex("[0-9]{4}")
    private val HEX_PAR = Regex("([0-9A-F]{2}){1,32}")

    fun evaluar(lectura: Lectura, operacion: Operacion, importeCentavos: Long): Admision =
        evaluar(lectura, operacion, importeCentavos, Perfiles.MEDIDOS)

    internal fun evaluar(lectura: Lectura, operacion: Operacion, importeCentavos: Long, perfiles: List<PerfilMedido>): Admision {
        reglaComun(lectura, operacion, importeCentavos, perfiles)?.let { return Admision.NoAdmitida(it) }
        val combinaciones = perfiles.filter { encaja(it, lectura, operacion) }.map { it.combinacion }.toSet()
        return when (combinaciones.size) {
            0 -> Admision.NoAdmitida(MotivoNoAdmitida.PERFIL_NO_MEDIDO)
            1 -> Admision.Admitida(combinaciones.single())
            else -> Admision.NoAdmitida(MotivoNoAdmitida.PERFIL_AMBIGUO)
        }
    }

    private fun reglaComun(
        lectura: Lectura, operacion: Operacion, importeCentavos: Long, perfiles: List<PerfilMedido>,
    ): MotivoNoAdmitida? {
        val tags = lectura.tags
        if (lectura.entrada == Entrada.CHIP) reglaDelChip(lectura, operacion, perfiles)?.let { return it }

        val faltaCero = (lectura.entrada == Entrada.CHIP || lectura.kernel in SIN_9F03) && 0x9F03 !in tags
        val bienFormados = LARGOS.all { (tag, largo) ->
            (tag == 0x9F03 && faltaCero) || tags[tag]?.matches(Regex("[0-9A-F]{$largo}")) == true
        }
        if (!bienFormados || tags[0x9F10]?.matches(HEX_PAR) != true) return MotivoNoAdmitida.LECTURA_INCOMPLETA
        val banda = tags[0x57]
        if (banda == null || banda.length > 48 || banda.length % 2 != 0 || !BANDA.matches(banda))
            return MotivoNoAdmitida.LECTURA_INCOMPLETA

        if (importeCentavos !in 1..IMPORTE_MAXIMO_CENTAVOS || tags[0x9F02] != importeCentavos.toString().padStart(12, '0') ||
            (tags[0x9F03] ?: CERO_12) != CERO_12) return MotivoNoAdmitida.IMPORTE_NO_COINCIDE
        if (tags[0x5F2A] != MEXICO || tags[0x9F1A] != MEXICO) return MotivoNoAdmitida.MONEDA_O_PAIS
        if (tags[0x9C] != if (operacion == Operacion.VENTA) "00" else "20") return MotivoNoAdmitida.TIPO_DE_OPERACION

        // pedir banco ⇒ ARQC; resolver sin banco (sólo en la cancelación medida) ⇒ AAC. «Aprobada sin banco» jamás cobra.
        val clase = tags.getValue(0x9F27).toInt(16) and 0xC0
        val coherente = when (lectura.resultado) {
            ResultadoKernel.PIDE_BANCO -> clase == 0x80
            ResultadoKernel.APROBADA_SIN_BANCO, ResultadoKernel.NEGADA_SIN_BANCO -> clase == 0x00
            ResultadoKernel.OTRO -> false
        }
        if (!coherente || tags[0x9F26] == "0".repeat(16) || tags[0x9F37] == "0".repeat(8)) return MotivoNoAdmitida.CRIPTOGRAMA
        if (operacion == Operacion.VENTA && lectura.resultado != ResultadoKernel.PIDE_BANCO) return MotivoNoAdmitida.PERFIL_NO_MEDIDO

        val pan = lectura.pan() ?: return MotivoNoAdmitida.LECTURA_INCOMPLETA
        val coincide = when (lectura.kernel) {
            Marca.VISA -> pan.startsWith('4')
            Marca.AMEX -> pan.length == 15 && pan.take(2) in setOf("34", "37")
            Marca.MASTERCARD -> pan.take(2).toInt() in 51..55 || pan.take(4).toInt() in 2221..2720
            null -> true // sin marca no hay perfil: lo dice PERFIL_NO_MEDIDO
        }
        if (!coincide) return MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN

        if (lectura.entrada == Entrada.SIN_CONTACTO && lectura.cvm == Cvm.PIN) return MotivoNoAdmitida.PIDE_NIP
        return null
    }

    /**
     * Bloque 2: sólo la venta de una marca con perfil por chip en [perfiles] (la marca, por el 84), y sólo con el NIP verificado
     * fuera de línea o con una tarjeta que no lo pide ([cvmSinNip]). Va antes que los largos: un 9F34 o un 95 que falta también es
     * NIP_NO_PERMITIDO.
     */
    private fun reglaDelChip(lectura: Lectura, operacion: Operacion, perfiles: List<PerfilMedido>): MotivoNoAdmitida? {
        val marca = lectura.marcaPorAid()
        val conPerfil = perfiles.any { it.combinacion.entrada == Entrada.CHIP && it.combinacion.marca == marca }
        if (operacion != Operacion.VENTA || !conPerfil) return MotivoNoAdmitida.CHIP_TODAVIA_NO
        return when (lectura.nipDelChip()) {
            VeredictoDelNip.NO_TECLEADO -> MotivoNoAdmitida.NIP_NO_TECLEADO
            VeredictoDelNip.FALLIDO -> MotivoNoAdmitida.NIP_FALLIDO
            VeredictoDelNip.VERIFICADO -> if (nipSinFirma(lectura)) null else MotivoNoAdmitida.NIP_NO_PERMITIDO
            VeredictoDelNip.SIN_NIP -> if (cvmSinNip(lectura) != null) null else MotivoNoAdmitida.NIP_NO_PERMITIDO
            VeredictoDelNip.EN_LINEA, VeredictoDelNip.DESCONOCIDO -> MotivoNoAdmitida.NIP_NO_PERMITIDO
        }
    }

    /** El 9F34 dice NIP fuera de línea sin firma (01 en claro, 04 cifrado; 03 y 05 piden además la firma) y verificado (02). */
    private fun nipSinFirma(lectura: Lectura) = lectura.metodoDelNip() in NIP_SIN_FIRMA && lectura.resultadoDelNip() == 0x02

    /**
     * Con qué dejó pasar el chip a una tarjeta que no pide NIP (hz:c833ea6b:D2), o null si su 9F34 no lo dice: firma (1E, resultado 00),
     * «sin CVM» cumplido (1F, 02) o «no se hizo» (3F0000) si su 82 dice que no comprueba a nadie (EMV Libro 3, §10.5).
     */
    private fun cvmSinNip(lectura: Lectura): Cvm? {
        val resultado = lectura.resultadoDelNip()
        return when {
            lectura.metodoDelNip() == 0x1E && resultado == 0x00 -> Cvm.FIRMA
            lectura.metodoDelNip() == 0x1F && resultado == 0x02 -> Cvm.SIN_CVM
            lectura.tags[0x9F34] == "3F0000" && lectura.comprueba() == false -> Cvm.SIN_CVM
            else -> null
        }
    }

    private fun encaja(perfil: PerfilMedido, lectura: Lectura, operacion: Operacion): Boolean {
        val c = perfil.combinacion
        val tags = lectura.tags
        val tag9F34 = tags.getValue(0x9F34)
        val presentes = { nombres: Set<String> -> nombres.map { it.toInt(16) } }
        // exactamente 4 dígitos: un «484» recortado (como Blumon recorta 5F2A/9F1A) nunca cuenta como extranjero
        val pais = lectura.tags[0x5F28]?.takeIf { PAIS_4.matches(it) }
        return c.marca == lectura.kernel && c.entrada == lectura.entrada && c.operacion == operacion &&
            // `reglaDelChip` sólo pide que ALGUNA marca abierta tenga ese 84; aquí, que sea la de este perfil
            (c.entrada != Entrada.CHIP || c.marca == lectura.marcaPorAid()) &&
            lectura.resultado in perfil.resultadoKernel && lectura.codigoKernel in perfil.codigoKernel &&
            lectura.cvm in perfil.cvm &&
            when {
                perfil.nipFueraDeLinea -> nipSinFirma(lectura)
                c.entrada == Entrada.CHIP -> lectura.cvm == cvmSinNip(lectura)
                else -> perfil.tag9F34?.contains(tag9F34) ?: if (lectura.cvm == Cvm.FIRMA) firma(tag9F34) else sinCvm(tag9F34)
            } &&
            presentes(perfil.exigeTags).all { it in tags } && presentes(perfil.prohibeTags).none { it in tags } &&
            (!perfil.emisorExtranjero || (pais != null && pais != MEXICO))
    }

    /** 9F34 de firma: método 1E (sin importar los bits de control). */
    private fun firma(tag9F34: String) = tag9F34.take(2).toInt(16) and 0x3F == 0x1E

    /** 9F34 de «sin CVM»: método 1F (sin importar los bits de control) y resultado 00 o 02. */
    private fun sinCvm(tag9F34: String) = tag9F34.take(2).toInt(16) and 0x3F == 0x1F && tag9F34.takeLast(2) in setOf("00", "02")
}
