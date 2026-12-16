package com.avoqado.motorlab

import com.avoqado.cobropropio.dominio.CampoDelBanco
import com.avoqado.cobropropio.dominio.EntregaAlChip
import com.avoqado.cobropropio.dominio.RegresoDelChip
import com.avoqado.cobropropio.dominio.RespuestaDelBanco
import com.avoqado.cobropropio.dominio.TipoDeCriptograma
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.OnlineResult
import com.pax.jemv.clcommon.RetCode
import com.paxsz.module.emv.process.contact.EmvProcess
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.enums.AidsEnum
import com.paxsz.module.emv.process.enums.CvmResultEnum
import com.paxsz.module.emv.process.enums.TransResultEnum
import java.lang.reflect.Method

// Bloque 2 (chip con NIP): lo del kernel de CONTACTO que comparten el lector del motor y la medición de chip del laboratorio. La
// carpeta también la compila :app, así que nada de aquí depende de `motorlab/src/main`.

/** Qué lector ganó el sondeo. */
internal enum class Gano { CHIP, ANTENA, VENCIO, PARADO, OTRO }

/**
 * Lo que pasó al cargar la respuesta del banco en el kernel: si la regla cargó el 91 (null = no había 91) y cada `EMVSetTLVData`
 * (8A, 89, 91) que regresó ≠ 0, como «8A (código N)». Nunca los valores.
 */
internal data class Cargas(val entrego91: Boolean?, val fallidas: List<String>)

/**
 * La segunda generación: lo que regresó, el retorno nativo de `EMVCompleteTrans`, el tipo de criptograma (TC/AAC; null si la
 * llamada falló: el `ACType` sería el inicial), si la regla cargó el 91 al kernel (null = no había 91) y cada `EMVSetTLVData`
 * (8A, 89, 91) que regresó ≠ 0, como «8A (código N)».
 */
internal class Completado(
    val kernel: Kernel,
    val ac: String?,
    val entrego91: Boolean?,
    val retNativo: Int,
    val cargasFallidas: List<String> = emptyList(),
) {
    /** Sólo TC o AAC cierran bien la segunda generación: un ARQC u otro nunca vale. */
    val criptograma: TipoDeCriptograma? = when (ac) {
        "TC" -> TipoDeCriptograma.TC
        "AAC" -> TipoDeCriptograma.AAC
        else -> null
    }
}

/** Como lo arma [PaxDeLaTerminal]: sin `EMV_OK` no hay criptograma que valga. */
internal fun completadoDe(ret: Int, ac: Int, entrego91: Boolean?, cargasFallidas: List<String> = emptyList()) =
    Completado(resultadoDeLaSegunda(ret, ac), if (ret == RetCode.EMV_OK) tipoDeAc(ac) else null, entrego91, ret, cargasFallidas)

/**
 * La regla con la que `EmvProcess.completeTransProcess` decide si le entrega el 91 a la tarjeta (por el AIP según la marca, o
 * porque el CDOL2 lo pide): sus métodos privados, por reflexión, para usar LA MISMA regla y poder decir si se entregó.
 * ponytail: si `:emv` les cambia el nombre, el paso sale «falló» y `MedicionDeChipTest` lo avisa antes.
 */
internal object ReglaDel91 {
    private fun privado(nombre: String, vararg tipos: Class<*>): Method =
        EmvProcess::class.java.getDeclaredMethod(nombre, *tipos).apply { isAccessible = true }

    private val tipoDeAid = privado("getAidType")
    private val porAip = privado("validateIsArpcSupportedByAIP", AidsEnum::class.java)
    private val porCdol2 = privado("isArpcSupportedByCDOL2")

    fun pide(emv: EmvProcess): Boolean = porAip.invoke(emv, tipoDeAid.invoke(emv)) == true || porCdol2.invoke(emv) == true
}

/** El resultado tal como lo arma `completeTransProcess`: ret ≠ 0 ⇒ rechazada con ese código; TC ⇒ aprobada; AAC ⇒ rechazada con 1. */
internal fun resultadoDeLaSegunda(ret: Int, ac: Int): Kernel {
    val aprobada = ret == RetCode.EMV_OK && ac == ACType.AC_TC
    val codigo = if (ret == RetCode.EMV_OK && ac == ACType.AC_AAC) 1 else ret
    val r = if (aprobada) TransResultEnum.RESULT_ONLINE_APPROVED else TransResultEnum.RESULT_ONLINE_CARD_DENIED
    return Kernel(null, codigo, r, CvmResultEnum.CVM_NO_CVM)
}

internal fun tipoDeAc(ac: Int): String = when (ac) {
    ACType.AC_TC -> "TC"
    ACType.AC_AAC -> "AAC"
    ACType.AC_ARQC -> "ARQC"
    else -> "otro ($ac)"
}

/**
 * La respuesta del banco como la pide el kernel. [entrega] es la forma que ya se juzgó de [r] (`r.entrega()`). Con un dato
 * inválido o sin respuesta va «el banco no contestó», sin campos: nunca se inventa ni se completa un dato. Sin script.
 */
internal fun issuerRspDe(r: RespuestaDelBanco, entrega: EntregaAlChip): IssuerRspData = IssuerRspData().apply {
    onlineResult = OnlineResult.ONLINE_FAILED.toByte()
    when {
        r is RespuestaDelBanco.Aprobada && (entrega == EntregaAlChip.COMPLETA || entrega == EntregaAlChip.SIN_ARPC) -> {
            onlineResult = OnlineResult.ONLINE_APPROVE.toByte()
            respCode = ascii(r.codigoEmv)
            authCode = ascii(r.autorizacion)
            if (entrega == EntregaAlChip.COMPLETA) authData = bytesDelHex(r.arpc) + respCode // 91 = ARPC + 8A, como el SDK
        }
        r is RespuestaDelBanco.Rechazada && entrega == EntregaAlChip.COMPLETA -> {
            onlineResult = OnlineResult.ONLINE_DENIAL.toByte()
            respCode = ascii(r.codigoEmv)
        }
    }
}

/** Lo que de verdad recibió la tarjeta. Sin [cargas] (la carga lanzó) no se sabe: queda la [forma] del sobre. */
internal fun entregaEfectiva(r: RespuestaDelBanco, forma: EntregaAlChip, cargas: Cargas?): EntregaAlChip = when {
    cargas == null -> forma
    cargas.fallidas.isNotEmpty() -> EntregaAlChip.CARGA_RECHAZADA
    r is RespuestaDelBanco.Aprobada && forma == EntregaAlChip.COMPLETA && cargas.entrego91 != true -> EntregaAlChip.SIN_ARPC
    else -> forma
}

/**
 * Bien sólo con `EMV_OK` y un TC o un AAC; si no, el código tal cual: nunca se deduce un AAC de un −11. La evidencia guarda a lo más 5
 * cifras: los códigos de PAX van de 0 a −200, y uno fuera de ahí queda en el tope en vez de perderla.
 */
internal fun regresoDe(c: Completado): RegresoDelChip =
    c.criptograma?.takeIf { c.retNativo == RetCode.EMV_OK }?.let(RegresoDelChip::Ok)
        ?: RegresoDelChip.Codigo(c.retNativo.coerceIn(-99_999, 99_999))

private fun valorDe(c: CampoDelBanco): String = (c as? CampoDelBanco.Presente)?.valor.orEmpty()

private fun ascii(c: CampoDelBanco): ByteArray = valorDe(c).toByteArray(Charsets.US_ASCII)

private fun bytesDelHex(c: CampoDelBanco): ByteArray = valorDe(c).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
