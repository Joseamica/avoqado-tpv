package com.avoqado.motorlab

import android.content.Context
import com.avoqado.cobropropio.dominio.Operacion
import com.blumonpay.pax.shared_tools.manager.CountryConstants
import com.blumonpay.pax.utils.AppManager
import com.blumonpay.pax.utils.device_neptune.DeviceImplNeptune
import com.pax.dal.entity.EPedType
import com.pax.dal.entity.EPiccType
import com.pax.dal.entity.EReaderType
import com.pax.dal.entity.PollingResult
import com.pax.jemv.clcommon.ACType
import com.pax.jemv.clcommon.RetCode
import com.pax.jemv.device.DeviceManager
import com.pax.jemv.emv.api.EMVApi
import com.pax.jemv.emv.api.EMVCallback
import com.paxsz.module.emv.param.EmvProcessParam
import com.paxsz.module.emv.param.EmvTransParam
import com.paxsz.module.emv.process.contact.EmvProcess
import com.paxsz.module.emv.process.contact.IEmvTransProcessListener
import com.paxsz.module.emv.process.contactless.ClssProcess
import com.paxsz.module.emv.process.contactless.IContactlessCallback
import com.paxsz.module.emv.process.entity.IssuerRspData
import com.paxsz.module.emv.process.entity.OnlineResultWrapper
import com.paxsz.module.emv.xmlparam.entity.common.Config
import com.paxsz.module.emv.xmlparam.entity.contact.EmvAid
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import com.pax.jemv.clcommon.ByteArray as PaxBytes

/**
 * La PAX de verdad (bloque 4-L · L-c): la secuencia que ya leyó una tarjeta en esta PAX el 6-nov (el laboratorio viejo,
 * `46a3ba37`), con el importe REAL. El contacto (chip con NIP, bloque 2) es la secuencia con la que ese laboratorio leyó una
 * tarjeta por chip (`a002b089`), con la lista de AID de contacto. Corre en el hilo de [LectorPax], salvo [pararSondeo] y
 * [cancelarNip]. Los parámetros EMV salen de los assets del AAR de Blumon que trae ESTE APK (el de su sabor;
 * `EmvParamsManager`), nunca de la app de la terminal. No escribe nada.
 *
 * La medición de chip de la app de laboratorio (26-nov) vive aparte, en `motorlab/src/main` (esta carpeta también la compila
 * :app, que no la conoce), y usa el contacto y la antena de esta clase.
 *
 * Privacidad: las bibliotecas de PAX traen su registro Java apagado (`LogUtils.IS_DEBUG = false`, lo vigila `PrivacidadTest`), pero
 * lo que escriben lo nativo y el AAR de Blumon no se ha medido: el registro del aparato nunca se descarga y se borra antes y
 * después de cada sesión.
 */
internal class PaxDeLaTerminal(private val contexto: Context) : Pax {

    @Volatile private var iniciada = false

    /** `AppManager.init` (las librerías de PAX, el DAL y los parámetros EMV), una vez: la piden el lector y la medición de chip. */
    @Synchronized override fun iniciar() {
        if (!iniciada) {
            AppManager.init(contexto)
            iniciada = true
        }
    }

    override fun preparar(importeCentavos: Long, operacion: Operacion): Int {
        iniciar()
        val p = AppManager.emvParams
        val config = p.getConfigParam(CountryConstants.MEX)
        return ClssProcess.getInstance().preTransProcess(
            EmvProcessParam.Builder(transaccion(importeCentavos, config, operacion), config, p.getCapkParams())
                .setPayPassParam(p.getPayPassParam(CountryConstants.MEX))
                .setPayWaveParam(p.getPayWaveParam(CountryConstants.MEX))
                .setExpressPayParam(p.getExpressPayParam(CountryConstants.MEX))
                .create(),
        )
    }

    /** El `EmvTransParam` con el importe REAL, igual para la antena y para el contacto; el tipo es lo único que cambia al devolver. */
    private fun transaccion(importeCentavos: Long, config: Config, operacion: Operacion): EmvTransParam {
        val ahora = ZonedDateTime.now(MEXICO)
        return EmvTransParam().apply {
            transType = if (operacion == Operacion.CANCELACION) 0x20 else 0x00 // el 9C que pide `TablaDeAdmision`
            amount = importeCentavos.toString() // centavos: el kernel lo pone en el 9F02
            amountOther = "0"
            terminalID = "00000001"
            transCurrencyCode = config.terminalCountryCode
            transCurrencyExponent = config.transReferenceCurrencyExponent
            transDate = ahora.format(FECHA)
            transTime = ahora.format(HORA)
            transTraceNo = "0001"
        }
    }

    override fun sondear(esperaMs: Long): Sondeo {
        val r = AppManager.dal.cardReaderHelper.polling(EReaderType.PICC, esperaMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
        return when (r.operationType) {
            PollingResult.EOperationType.OK -> if (r.readerType == EReaderType.PICC) Sondeo.TARJETA else Sondeo.OTRO
            PollingResult.EOperationType.TIMEOUT -> Sondeo.VENCIO
            PollingResult.EOperationType.CANCEL -> Sondeo.PARADO
            else -> Sondeo.OTRO
        }
    }

    override fun pararSondeo() = AppManager.dal.cardReaderHelper.stopPolling()

    override fun leerConElKernel(): Kernel {
        DeviceManager.getInstance().setIDevice(DeviceImplNeptune.getInstance())
        val clss = ClssProcess.getInstance()
        clss.registerClssStatusListener(SIN_PANTALLA)
        val r = clss.startTransProcess(false)
        return Kernel(clss.kernType?.kernType, r.resultCode, r.transResult, r.cvmResult)
    }

    override fun tag(tag: Int): ByteArray? {
        val b = PaxBytes()
        return if (ClssProcess.getInstance().getTlv(tag, b) == RetCode.EMV_OK && b.length > 0) b.data.copyOf(b.length) else null
    }

    override fun cerrarPicc() = AppManager.dal.getPicc(EPiccType.INTERNAL).close()

    override fun ranuraOcupada(): Boolean {
        iniciar()
        return AppManager.dal.icc.detect(RANURA)
    }

    /**
     * Si `getEmvAidList` no estuviera en el AAR, esto no compila: ALTO (no se abre el AAR ni se arma la lista a mano).
     *
     * N81: `preTransProcess` deja que el teclado acepte la verde sin números, y con eso el kernel apunta «no se tecleó el NIP» y ya no lo
     * quita aunque después lo tecleen bien. Los largos se ponen otra vez, sin el 0 y con su mismo minuto. Regresa lo que dijo
     * `preTransProcess`: si esta llamada falla, el teclado se queda como PAX lo dejó y la venta sigue con chip.
     *
     * N83: el aparato se registra antes. Sin él, los largos se pierden callados y la primera tarjeta del proceso usaría los de fábrica,
     * con el 0. [leerChip] lo registra otra vez y no los borra: es el mismo objeto.
     */
    override fun prepararContacto(importeCentavos: Long): Int {
        iniciar()
        DeviceManager.getInstance().setIDevice(DeviceImplNeptune.getInstance())
        val p = AppManager.emvParams
        val config = p.getConfigParam(CountryConstants.MEX)
        return EmvProcess.getInstance().preTransProcess(
            EmvProcessParam.Builder(transaccion(importeCentavos, config, Operacion.VENTA), config, p.getCapkParams())
                .setEmvAidList(sinNipEnLinea(p.getEmvAidList(CountryConstants.MEX)))
                .create(),
        ).also { EMVCallback.EMVSetPCIModeParam(1, "4,5,6,7,8,9,10,11,12".toByteArray(), 60_000) }
    }

    override fun cerrarIcc() {
        iniciar()
        AppManager.dal.icc.close(RANURA)
    }

    override fun cancelarNip() = AppManager.dal.getPed(EPedType.INTERNAL).cancelInput()

    override fun sondearAmbos(esperaMs: Long): Gano = sondearCon(EReaderType.ICC_PICC, esperaMs)

    override fun sondearRanura(esperaMs: Long): Gano = sondearCon(EReaderType.ICC, esperaMs)

    /** Un sondeo con chip; la medición de chip también lo usa sólo con la ranura (`ICC`). */
    internal fun sondearCon(lectores: EReaderType, esperaMs: Long): Gano {
        val r = AppManager.dal.cardReaderHelper.polling(lectores, esperaMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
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
        iniciar()
        val b = PaxBytes()
        return if (EmvProcess.getInstance().getTlv(tag, b) == RetCode.EMV_OK && b.length > 0) b.data.copyOf(b.length) else null
    }

    /**
     * La secuencia de `EmvProcess.completeTransProcess` (8A, 89, el 91 con SU regla y `EMVCompleteTrans`), partida en dos: aquí las
     * cargas y en [segundaGeneracion] la llamada nativa. Sin sus líneas de log ni `EMVGetScriptResult` (sólo alimentaba un log). El
     * retorno de cada `EMVSetTLVData` se guarda (el SDK lo tira).
     */
    override fun cargarRespuesta(rsp: IssuerRspData): Cargas {
        val fallidas = mutableListOf<String>()
        fun anota(tag: String, r: Int) {
            if (r != RetCode.EMV_OK) fallidas += "$tag (código $r)"
        }
        if (rsp.respCode.isNotEmpty()) anota("8A", EMVApi.EMVSetTLVData(0x8A.toShort(), rsp.respCode, rsp.respCode.size))
        if (rsp.authCode.isNotEmpty()) anota("89", EMVApi.EMVSetTLVData(0x89.toShort(), rsp.authCode, rsp.authCode.size))
        val entrega91 = if (rsp.authData.isEmpty()) null else ReglaDel91.pide(EmvProcess.getInstance())
        if (entrega91 == true) anota("91", EMVApi.EMVSetTLVData(0x91.toShort(), rsp.authData, rsp.authData.size))
        return Cargas(entrega91, fallidas)
    }

    /** El resultado se arma igual que el SDK ([resultadoDeLaSegunda]) y el AC sólo vale con `EMV_OK` ([completadoDe]). */
    override fun segundaGeneracion(rsp: IssuerRspData, antesDeLlamar: () -> Boolean): Completado? {
        val ac = ACType()
        if (!antesDeLlamar()) return null
        val ret = EMVApi.EMVCompleteTrans(rsp.onlineResult.toInt(), rsp.script, rsp.script.size, ac)
        return completadoDe(ret, ac.type, entrego91 = null)
    }

    private companion object {
        const val RANURA: Byte = 0 // la ranura del chip del usuario
        val MEXICO: ZoneId = ZoneId.of("America/Mexico_City")
        val FECHA: DateTimeFormatter = DateTimeFormatter.ofPattern("yyMMdd")
        val HORA: DateTimeFormatter = DateTimeFormatter.ofPattern("HHmmss")

        /** Sin pantalla del kernel, como el laboratorio viejo: ni NIP ni «mira tu teléfono». La admisión niega lo que pida NIP. */
        val SIN_PANTALLA = object : IContactlessCallback {
            override fun onReadCardOk() = Unit
            override fun onRemoveCard() = Unit
            override fun needSeePhone(): Boolean = false
            override fun confirmCard(): Int = RetCode.EMV_OK
            override fun onCardHolderPwd(isOnlinePin: Boolean, supportPINByPass: Boolean, leftTimes: Int, pinData: ByteArray?): Int =
                RetCode.EMV_OK
            override fun showEnterTip(): Int = RetCode.EMV_OK
            override fun startOnlineProcess(result: Int): OnlineResultWrapper? = null // el envío al banco es del motor
            override fun onDetect2ndTap() = Unit
        }
    }
}

/**
 * Lo que el contacto le declara al kernel, igual con el AAR de producción que con el de pruebas: sin NIP en línea (el 0x40 del segundo
 * byte) y sin saltarse el NIP. El de producción trae las dos cosas, y el motor sólo sabe el NIP que revisa la tarjeta: con una Visa de NIP
 * bloqueado el kernel pasaba al NIP en línea y el cobro salía cancelado, sin motivo. La lista se lee del asset en cada venta: es sólo suya.
 */
internal fun sinNipEnLinea(aids: ArrayList<EmvAid>): ArrayList<EmvAid> = aids.onEach {
    it.terminalCapability = it.terminalCapability.copyOf().also { c -> c[1] = (c[1].toInt() and 0x40.inv()).toByte() }
    it.bypassPINEntry = 0
    it.subsequentBypassPINEntry = 0
}
