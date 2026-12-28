package com.avoqado.cobropropio.admision

import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.ResultadoKernel

internal data class Combinacion(val marca: Marca, val medio: Medio, val entrada: Entrada, val operacion: Operacion)

/**
 * La forma exacta en que llegó una lectura medida: las de [Perfiles.MEDIDOS] con $1 real, y las de [Perfiles.CHIP] en la PAX sin
 * dinero real. Una lectura entra si encaja en TODO:
 * - `tag9F34`: null = el 9F34 tiene que decir lo mismo que el lector: «sin CVM» (primer byte & 3F = 1F, último 00 o 02) o firma
 *   (1E); un conjunto = sólo esos;
 * - `exigeTags` / `prohibeTags`: tags que tienen que venir o no venir (así se separa la Amex del celular del plástico);
 * - `emisorExtranjero`: el 5F28 tiene que venir y no ser 0484 (la Visa extranjera que pide banco al cancelar);
 * - `nipFueraDeLinea`: sólo chip; en vez de `tag9F34`, el 9F34 tiene que decir NIP fuera de línea sin firma (método 01 o 04) y
 *   verificado (resultado 02). Un perfil de chip sin él es el de una tarjeta que no pide NIP (`TablaDeAdmision.cvmSinNip`).
 */
internal data class PerfilMedido(
    val combinacion: Combinacion,
    val resultadoKernel: Set<ResultadoKernel>,
    val codigoKernel: Set<Int>,
    val cvm: Set<Cvm>,
    val tag9F34: Set<String>?,
    val exigeTags: Set<String>,
    val prohibeTags: Set<String>,
    val emisorExtranjero: Boolean = false,
    val nipFueraDeLinea: Boolean = false,
)

internal object Perfiles {

    /** El módulo EMV de PAX rellena el 9F34 de Visa con este valor fijo (`ClssPayWaveProcess.getTlv`); no viene de la tarjeta. */
    private val RELLENO_VISA = setOf("1E0302")

    /** Mastercard en Apple Pay: «la terminal no hizo CVM, resultado exitoso». */
    private val MASTERCARD_CELULAR = setOf("3F0002")

    /** Mastercard arriba del límite en Apple Pay: «el celular comprobó a su dueño, resultado exitoso» (EMV Book C-2 7.5.3). */
    private val MASTERCARD_COMPROBADA = setOf("010002")

    /** Amex arriba del límite en Apple Pay: el lector dice «sin CVM»; el 9F34, que ya se comprobó (medido, 41; 01 es sin «seguir si falla»). */
    private val AMEX_COMPROBADA = setOf("410302", "010302")

    /** CLSS_DECLINE: la cancelación de una Visa dentro del celular (10-nov). El único código ≠ 0 que se manda. */
    private const val CLSS_DECLINE = -27

    private val PIDE_BANCO = setOf(ResultadoKernel.PIDE_BANCO)
    private val SIN_CVM = setOf(Cvm.SIN_CVM)
    private val DISPOSITIVO = setOf(Cvm.DISPOSITIVO)
    private val SIN_CVM_O_FIRMA = setOf(Cvm.SIN_CVM, Cvm.FIRMA)
    private val CERO = setOf(0)

    private fun perfil(
        marca: Marca, medio: Medio, operacion: Operacion,
        resultado: Set<ResultadoKernel> = PIDE_BANCO, codigo: Set<Int> = CERO, cvm: Set<Cvm> = SIN_CVM,
        tag9F34: Set<String>? = null, exige: Set<String> = emptySet(), prohibe: Set<String> = emptySet(),
        extranjero: Boolean = false, entrada: Entrada = Entrada.SIN_CONTACTO, nipFueraDeLinea: Boolean = false,
    ) = PerfilMedido(Combinacion(marca, medio, entrada, operacion), resultado, codigo, cvm, tag9F34, exige, prohibe, extranjero,
        nipFueraDeLinea)

    /**
     * Bloque 2: la venta por chip, dos perfiles iguales por marca: con NIP fuera de línea, y la tarjeta que no lo pide porque su banco la
     * deja pasar con firma o sin comprobación (hz:c833ea6b:D2; sale de la norma EMV, sin medir todavía una así por chip). Las marcas van
     * escritas una por una, nunca `Marca.entries`: una nueva no entra sola, sin medirla. NUNCA entra a [MEDIDOS]: mientras nadie la
     * agregue a la lista que recibe `TablaDeAdmision.evaluar`, toda lectura por chip es CHIP_TODAVIA_NO (lo vigila `ChipCerradoTest`).
     */
    val CHIP: List<PerfilMedido> = listOf(Marca.MASTERCARD, Marca.VISA, Marca.AMEX).flatMap {
        listOf(
            perfil(it, Medio.PLASTICO, Operacion.VENTA, cvm = setOf(Cvm.PIN), entrada = Entrada.CHIP, nipFueraDeLinea = true),
            perfil(it, Medio.PLASTICO, Operacion.VENTA, cvm = SIN_CVM_O_FIRMA, entrada = Entrada.CHIP),
        )
    }

    /**
     * Las 13 filas medidas con $1 real, sin contacto, sin NIP y sin firma (9 y 10-nov, cruzadas en ELEMENT; DEC §4 y LAB §4 5 y 7).
     * Arriba del límite sin CVM está medida la LECTURA de cada una (25-dic, también con los parámetros de producción), no con dinero real:
     * - el plástico de Mastercard y Amex reporta firma, y se admite sólo al devolver (D14); el de Visa contesta como la del celular;
     * - el celular ya comprobó a su dueño: se cobra y se devuelve, con las 4 filas del final (D15).
     * Una lectura que no encaja en exactamente una no sale al banco.
     */
    val MEDIDOS: List<PerfilMedido> = listOf(
        // Visa plástico (9-nov): venta con ARQC; la mexicana cancela «aprobada sin banco» con AAC y la extranjera pide banco.
        perfil(Marca.VISA, Medio.PLASTICO, Operacion.VENTA, tag9F34 = RELLENO_VISA),
        perfil(Marca.VISA, Medio.PLASTICO, Operacion.CANCELACION, resultado = setOf(ResultadoKernel.APROBADA_SIN_BANCO),
            cvm = SIN_CVM_O_FIRMA, tag9F34 = RELLENO_VISA),
        perfil(Marca.VISA, Medio.PLASTICO, Operacion.CANCELACION, cvm = SIN_CVM_O_FIRMA, tag9F34 = RELLENO_VISA, extranjero = true),
        // Visa en Apple Pay (10-nov): el kernel avisa CVM_CONSUMER_DEVICE; al cancelar, -27 + «denegada» + AAC.
        perfil(Marca.VISA, Medio.CELULAR, Operacion.VENTA, cvm = setOf(Cvm.DISPOSITIVO), tag9F34 = RELLENO_VISA),
        perfil(Marca.VISA, Medio.CELULAR, Operacion.CANCELACION, resultado = setOf(ResultadoKernel.NEGADA_SIN_BANCO),
            codigo = setOf(CLSS_DECLINE), cvm = setOf(Cvm.SIN_CVM, Cvm.DISPOSITIVO), tag9F34 = RELLENO_VISA),
        // Mastercard (10-nov): cancela «denegada» con AAC y código 0; en el celular el 9F34 trae 3F0002.
        perfil(Marca.MASTERCARD, Medio.PLASTICO, Operacion.VENTA),
        perfil(Marca.MASTERCARD, Medio.PLASTICO, Operacion.CANCELACION, resultado = setOf(ResultadoKernel.NEGADA_SIN_BANCO),
            cvm = SIN_CVM_O_FIRMA),
        perfil(Marca.MASTERCARD, Medio.CELULAR, Operacion.VENTA, tag9F34 = MASTERCARD_CELULAR),
        perfil(Marca.MASTERCARD, Medio.CELULAR, Operacion.CANCELACION, resultado = setOf(ResultadoKernel.NEGADA_SIN_BANCO),
            tag9F34 = MASTERCARD_CELULAR),
        // Amex (10-nov): ARQC en venta y en cancelación; el plástico trae 9F67 y no 9F71, el celular al revés.
        perfil(Marca.AMEX, Medio.PLASTICO, Operacion.VENTA, exige = setOf("9F67"), prohibe = setOf("9F71")),
        perfil(Marca.AMEX, Medio.PLASTICO, Operacion.CANCELACION, cvm = SIN_CVM_O_FIRMA, exige = setOf("9F67"), prohibe = setOf("9F71")),
        perfil(Marca.AMEX, Medio.CELULAR, Operacion.VENTA, exige = setOf("9F71"), prohibe = setOf("9F67")),
        perfil(Marca.AMEX, Medio.CELULAR, Operacion.CANCELACION, exige = setOf("9F71"), prohibe = setOf("9F67")),
        // Arriba del límite sin CVM el celular dice que ya comprobó a su dueño (D15).
        perfil(Marca.MASTERCARD, Medio.CELULAR, Operacion.VENTA, cvm = DISPOSITIVO, tag9F34 = MASTERCARD_COMPROBADA),
        perfil(Marca.MASTERCARD, Medio.CELULAR, Operacion.CANCELACION, resultado = setOf(ResultadoKernel.NEGADA_SIN_BANCO), cvm = DISPOSITIVO,
            tag9F34 = MASTERCARD_COMPROBADA),
        perfil(Marca.AMEX, Medio.CELULAR, Operacion.VENTA, tag9F34 = AMEX_COMPROBADA, exige = setOf("9F71"), prohibe = setOf("9F67")),
        perfil(Marca.AMEX, Medio.CELULAR, Operacion.CANCELACION, tag9F34 = AMEX_COMPROBADA, exige = setOf("9F71"), prohibe = setOf("9F67")),
    )

    /** Sólo documentación: lo que todavía NO se admite y cómo entra (lectura que no sale → regla → revisión → $1 real). */
    val PENDIENTES: List<String> = listOf(
        "Google Pay: hoy entra como CELULAR si presenta el perfil de Apple Pay (el kernel no lo distingue); " +
            "se mide con \$1 real en la fase 4, antes de prender cualquier terminal",
        "Chip: sólo la venta de Mastercard, Visa y Amex con NIP fuera de línea, o que no pide NIP, tiene perfil (CHIP), y vive fuera de " +
            "MEDIDOS; NIP en línea, NIP más firma y cancelaciones por chip no se admiten. Sin medir: la que no pide NIP",
        "Carnet: falta saber qué kernel lo lee y medirlo con \$1 real",
        "Vales (Visa, Mastercard o Carnet de débito): \$1 real con un vale",
        "NIP sin contacto, banda, meses sin intereses (salvo por chip) y la venta con el plástico arriba del límite sin CVM",
    )
}
