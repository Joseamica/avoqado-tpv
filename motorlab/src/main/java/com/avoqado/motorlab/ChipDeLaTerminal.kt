package com.avoqado.motorlab

import com.blumonpay.pax.shared_tools.manager.CountryConstants
import com.blumonpay.pax.utils.AppManager
import com.blumonpay.pax.utils.device_neptune.DeviceImplNeptune
import com.pax.dal.entity.EPedType
import com.pax.dal.entity.EReaderType
import com.pax.dal.entity.PollingResult
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.RetCode
import com.pax.jemv.device.DeviceManager
import com.pax.jemv.emv.api.EMVApi
import com.paxsz.module.emv.param.EmvProcessParam
import com.paxsz.module.emv.process.contact.EmvProcess
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.pax.jemv.clcommon.ByteArray as PaxBytes

/**
 * El [ChipDePrueba] de verdad (medición de chip, 26-nov): el kernel de CONTACTO con la lista de AID de contacto, la secuencia de
 * `chip()` del laboratorio que leyó una Amex por chip en esta PAX el 6-nov (`a002b089`). Vive aparte de [PaxDeLaTerminal]
 * porque ésa también la compila :app (`src/lector`), que no conoce la medición: de ella toma el `AppManager.init`, la venta y la
 * antena. Corre en el hilo de la medición, salvo [cancelarNip] y [pararSondeo]; el folio de [LectorPax] impide que la medición y
 * el lector usen la PAX a la vez.
 *
 * Privacidad: las bibliotecas de PAX traen su registro Java apagado (`LogUtils.IS_DEBUG = false`, lo vigila `PrivacidadTest`); lo
 * que escribe lo nativo no se ha medido: el registro del aparato nunca se descarga y se borra (`logcat -c`) antes y después de cada sesión.
 */
internal class ChipDeLaTerminal(private val pax: PaxDeLaTerminal) : ChipDePrueba {

    override fun tarjetaPuesta(): Boolean {
        pax.iniciar()
        return AppManager.dal.icc.detect(RANURA)
    }

    /** Si `getEmvAidList` no estuviera en el AAR, esto no compila: ALTO (no se abre el AAR ni se arma la lista a mano). */
    override fun prepararContacto(importeCentavos: Long): Int {
        pax.iniciar()
        val p = AppManager.emvParams
        val config = p.getConfigParam(CountryConstants.MEX)
        return EmvProcess.getInstance().preTransProcess(
            EmvProcessParam.Builder(pax.venta(importeCentavos, config), config, p.getCapkParams())
                .setEmvAidList(p.getEmvAidList(CountryConstants.MEX))
                .create(),
        )
    }

    override fun prepararAntena(importeCentavos: Long): Int = pax.preparar(importeCentavos)

    override fun sondearChip(conAntena: Boolean, esperaMs: Long): Gano {
        val r = AppManager.dal.cardReaderHelper.polling(
            if (conAntena) EReaderType.ICC_PICC else EReaderType.ICC,
            esperaMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        )
        return when (r.operationType) {
            PollingResult.EOperationType.OK -> when (r.readerType) {
                EReaderType.ICC -> Gano.CHIP
                EReaderType.PICC -> Gano.ANTENA
                else -> Gano.OTRO
            }
            PollingResult.EOperationType.TIMEOUT -> Gano.VENCIO
            PollingResult.EOperationType.CANCEL -> Gano.PARADO
            else -> Gano.OTRO
        }
    }

    override fun leerChip(oyente: IEmvTransProcessListener): Kernel {
        DeviceManager.getInstance().setIDevice(DeviceImplNeptune.getInstance())
        val emv = EmvProcess.getInstance()
        emv.registerEmvProcessListener(oyente)
        val r = emv.startTransProcess(false)
        return Kernel(null, r.resultCode, r.transResult, r.cvmResult)
    }

    override fun tagDelChip(tag: Int): ByteArray? {
        val b = PaxBytes()
        return if (EmvProcess.getInstance().getTlv(tag, b) == RetCode.EMV_OK && b.length > 0) b.data.copyOf(b.length) else null
    }

    /**
     * La secuencia de `EmvProcess.completeTransProcess` (8A, 89, el 91 con SU regla y `EMVCompleteTrans`), con una marca justo
     * antes y justo después de la llamada nativa, para medir sólo ésa. Sin sus líneas de log ni `EMVGetScriptResult` (sólo
     * alimentaba un log). El resultado se arma igual que el SDK ([resultadoDeLaSegunda]); el retorno de cada `EMVSetTLVData` se
     * guarda (el SDK lo tira) y el AC sólo vale con `EMV_OK` ([completadoDe]).
     */
    override fun completar(respuesta: IssuerRspData, alEntrar: () -> Unit, alSalir: () -> Unit): Completado {
        val fallidas = mutableListOf<String>()
        fun anota(tag: String, r: Int) {
            if (r != RetCode.EMV_OK) fallidas += "$tag (código $r)"
        }
        if (respuesta.respCode.isNotEmpty()) anota("8A", EMVApi.EMVSetTLVData(0x8A.toShort(), respuesta.respCode, respuesta.respCode.size))
        if (respuesta.authCode.isNotEmpty()) anota("89", EMVApi.EMVSetTLVData(0x89.toShort(), respuesta.authCode, respuesta.authCode.size))
        val entrega91 = if (respuesta.authData.isEmpty()) null else ReglaDel91.pide(EmvProcess.getInstance())
        if (entrega91 == true) anota("91", EMVApi.EMVSetTLVData(0x91.toShort(), respuesta.authData, respuesta.authData.size))
        val ac = ACType()
        alEntrar()
        val ret = try {
            EMVApi.EMVCompleteTrans(respuesta.onlineResult.toInt(), respuesta.script, respuesta.script.size, ac)
        } finally {
            alSalir()
        }
        return completadoDe(ret, ac.type, entrega91, fallidas)
    }

    override fun pararSondeo() = pax.pararSondeo()

    override fun cerrarIcc() = AppManager.dal.icc.close(RANURA)

    override fun cerrarPicc() = pax.cerrarPicc()

    override fun cancelarNip() = AppManager.dal.getPed(EPedType.INTERNAL).cancelInput()

    private companion object {
        const val RANURA: Byte = 0 // la ranura del chip del usuario
    }
}
