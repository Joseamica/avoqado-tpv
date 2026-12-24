package com.jaac.avoqado_tpv.features.payment.presentation

import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.features.payment.data.ledger.TerminalAttemptApiService
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateProvider
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Lo que la terminal DICE y OFRECE cuando el cobro lo pidió el POS (C.5 / H.3, 11-sep-2026).
 *
 * Vive en un solo sitio y lo usan los dos rieles (Blumon en sus dos variantes y AngelPay) y las dos
 * pantallas: un texto distinto en cada lado es un texto que nadie revisa.
 */
internal object CobroRemotoDelPos {

    /** El POS canceló ANTES de que nada capaz de autorizar empezara, y la terminal lo aceptó. */
    const val CANCELADO_POR_EL_POS = "El POS canceló este cobro. No se cobró."

    /** Ya salió el desenlace final de esa solicitud: esta terminal no la vuelve a ejecutar. */
    const val SOLICITUD_CERRADA = "Este cobro ya se cerró. Pídele al POS que lo vuelva a enviar."

    /** El POS pidió cancelar cuando el cobro ya estaba en marcha: la terminal NO lo detiene. */
    const val CANCEL_TARDE = "El POS pidió cancelar, pero el cobro ya empezó: termina o cancela en la terminal."

    /** Nadie retomó el cobro: salió su desenlace y la solicitud queda cerrada para esta terminal. */
    const val CERRADO_POR_ABANDONO = "El cobro se cerró sin cobrar. Vuelve a cobrar desde el punto de venta."

    // ── §3.8 (rechazo MUDO, 18-sep): la barrera de la libreta rechazó un cobro que mandó el POS. NO se inició nada: se
    //    dice AL INSTANTE (`failed + PRE_AUTHORIZATION`, verificado por la bandeja en su transacción) en vez de dejar a la
    //    tablet «esperando a la terminal» hasta que el servidor retenga la ranura como UNKNOWN (medido el 17-sep 21:45). ──

    /** Lo que ve la tablet cuando la terminal tiene otro cobro en curso (founder, 25-sep: sólo eso la aparta). */
    const val NO_INICIADO_POR_COBRO_EN_CURSO =
        "La terminal tiene otro cobro en curso: este cobro NO se inició. Espera a que termine y vuelve a enviarlo, o cobra con otra terminal."

    /** Lo que ve la tablet cuando la terminal está terminando una devolución con AngelPay (unos segundos, founder 29-sep). */
    const val NO_INICIADO_POR_DEVOLUCION_EN_CURSO =
        "La terminal está terminando un reembolso: este cobro NO se inició. Vuelve a enviarlo en unos segundos, o cobra con otra terminal."

    /**
     * 6a2254: lo que ve la tablet cuando la PAX tiene abierto el error de registro del efectivo de ESA cuenta (a la vista o tapado
     * por otra pantalla, p. ej. Pagos al abrir una devolución del POS: Codex r1). El efectivo pudo entrar al cajón: no se le dice
     * «vuelve a enviarlo», se le dice que revise la terminal antes de volver a cobrar.
     */
    const val NO_INICIADO_POR_EFECTIVO_SIN_REGISTRO =
        "La terminal tiene abierto un error al registrar el EFECTIVO de esta cuenta: este cobro NO se inició. " +
            "El cliente pudo haber pagado ya en efectivo; revisa la terminal antes de volver a cobrar."

    /**
     * 6a2254 (founder, 24-nov): ¿la pantalla de cobro tiene abierto el error de registro del efectivo de [orderId]? Entonces el
     * cobro del POS de ESA cuenta no se inicia. Las demás cuentas y el Pago rápido del POS (sin cuenta) pasan. `null` = puede.
     * Dura mientras ESA pantalla siga en el estado de error, aunque otra la tape (Codex r1, a propósito: soltarlo al taparla
     * dejaría cobrar X con tarjeta con su efectivo sin registrar). Se suelta al salir del error o al cerrarse la pantalla.
     */
    fun motivoPorEfectivoSinRegistro(orderId: String?, estado: PaymentStateProvider): String? =
        if (orderId != null && estado.hayEfectivoSinRegistro(orderId)) NO_INICIADO_POR_EFECTIVO_SIN_REGISTRO else null

    /**
     * ¿Por qué la terminal NO inicia AHORA un cobro que mandó el POS? `null` = puede iniciarlo. Una sola regla para las dos
     * pantallas: sólo la aparta lo que está ejecutándose en ese instante — un cobro en su pantalla, o una devolución hablando
     * con AngelPay (marca con tope de 2 min). Nada guardado ni en duda detiene un cobro (founder, 25 y 29-sep).
     */
    fun motivoParaNoIniciar(enPantallaDeCobro: Boolean, cobroActivo: Boolean, devolucionEnCurso: Boolean): String? = when {
        devolucionEnCurso -> NO_INICIADO_POR_DEVOLUCION_EN_CURSO
        enPantallaDeCobro && cobroActivo -> NO_INICIADO_POR_COBRO_EN_CURSO
        else -> null
    }

    /**
     * La MISMA regla, leída de las banderas que publican las pantallas ([PaymentStateProvider]). La usan la navegación (con la
     * ruta real, al admitir una venta del POS) y la bandeja ([laTerminalRechazariaUnaVentaNueva], antes de certificar el cese):
     * así no pueden divergir.
     */
    fun motivoParaNoIniciar(enPantallaDeCobro: Boolean, estado: PaymentStateProvider): String? =
        motivoParaNoIniciar(enPantallaDeCobro, cobroActivo = estado.isChargeAttemptActive(), devolucionEnCurso = estado.isRefundInFlight())

    /**
     * 🔒 Codex TPV r1, ronda 2 (N1, 22-oct): ¿la terminal rechazaría AHORA una venta NUEVA del POS? Es [motivoParaNoIniciar] con
     * la peor ruta posible (la pantalla de cobro abierta): la bandeja no ve la navegación, y la bandera de cobro activo sólo
     * vive mientras esa pantalla existe. Mientras sea true la sonda y el cancel NO certifican el cese: «libre» en el SERVIDOR
     * tiene que significar que la terminal SÍ aceptaría otra venta. Caso real: la PAX con `CompleteEmvTrans` fallido tras la
     * aprobación se queda en «Cobrado. Sincronización pendiente» con la bandera arriba hasta que el cajero toca «Cancelar».
     */
    fun laTerminalRechazariaUnaVentaNueva(estado: PaymentStateProvider): Boolean =
        motivoParaNoIniciar(enPantallaDeCobro = true, estado = estado) != null

    /**
     * D669: con la terminal bloqueada (o en mantenimiento) desde Avoqado, ni el cobro ni la devolución que manda el POS se abren,
     * y la tablet dice por qué. `null` = sin candado. El bloqueo manda: sólo Avoqado lo quita (el mantenimiento, el cajero). El
     * texto del cobro va detrás del «En la terminal: » de la admisión (D8); el de la devolución viaja tal cual.
     */
    fun motivoDelCandado(
        bloqueada: Boolean,
        enMantenimiento: Boolean,
        esDevolucion: Boolean = false,
        sucursalSuspendida: Boolean = false,
    ): String? {
        val estado = when {
            bloqueada -> "está bloqueada desde Avoqado"
            enMantenimiento -> "está en mantenimiento"
            // hz:77a30fe8:D2: suspendida sí se puede reembolsar.
            sucursalSuspendida && !esDevolucion -> return "La sucursal está suspendida. Este cobro NO se inició."
            else -> return null
        }
        return if (esDevolucion) "La terminal $estado. No se abrió el reembolso."
        else "${estado.replaceFirstChar { it.uppercase() }}. Este cobro NO se inició."
    }

    /** Lo que ve la tablet cuando la terminal no puede nombrar qué la aparta (p. ej. no pudo guardar el intento). */
    const val NO_INICIADO_SIN_DETALLE =
        "La terminal no pudo iniciar este cobro (tiene un cobro pendiente o no pudo guardar el intento): este cobro NO se inició."

    /** La pantalla de la terminal, NOMBRANDO la fila que la aparta («$10.00, hace 2 min») cuando se conoce. */
    fun noIniciadoEnLaTerminal(queLaAparta: String?): String = if (queLaAparta != null) {
        "Este cobro del POS NO se inició: la terminal tiene otro cobro en curso ($queLaAparta). " +
            "Espera a que termine o cobra con otra terminal."
    } else {
        "Este cobro del POS NO se inició: la terminal tiene un cobro pendiente o no pudo guardar el intento. No se cobró."
    }

    // ── Checkpoint 2 · N1 (16-sep): la decisión del servidor sobre el vínculo intento→solicitud, ANTES del SDK ──
    /** `NOT_OWNER`: el servidor no acredita que ESTA conexión sea la dueña de la solicitud. Nunca se toca el SDK. */
    const val NO_ES_LA_DUENA = "No se pudo verificar que esta terminal sea la dueña de este cobro. No se inició ningún cobro. " +
        "Vuelve a enviarlo desde el POS; si se repite, cierra sesión y vuelve a entrar en la terminal."

    /** La solicitud ya no es ejecutable en el servidor (cancelada, vencida, sin resolver): no se inició OTRO cobro. */
    fun noEjecutable(requestStatus: String?, yaCobrada: Boolean): String = if (yaCobrada) {
        "Este cobro ya está registrado en el POS. No se inició otro cobro."
    } else {
        "Este cobro ya no está activo en el POS (estado ${requestStatus ?: "desconocido"}). No se inició otro cobro."
    }

    /** `ATTEMPT_OWNED_BY_OTHER_REQUEST` / `INVALID`: la llave del intento no sirvió; el reintento abre una NUEVA. */
    const val LLAVE_RECHAZADA = "No se pudo iniciar el cobro (la llave del intento fue rechazada). No se cobró. Inténtalo de nuevo."

    /** E4: una segunda captura con ganador acreditado — el banco aprobó, pero NO es una venta más. */
    const val SEGUNDA_CAPTURA = "Avoqado registró este cobro como posible cobro DOBLE y lo concilia. No lo vuelvas a cobrar."

    /**
     * Codex (código, P1-1): el REST registró el cobro pero la libreta NO pudo dar el veredicto por bueno (importes distintos
     * a los de esta terminal, otro Payment para la misma llave, o datos que contradicen lo ya guardado): la pantalla no
     * afirma «cobrado» a secas y no reporta `success` — el servidor arbitra y Avoqado lo concilia.
     */
    const val REGISTRADO_CON_DISCREPANCIA = "El banco aprobó y Avoqado registró el cobro, pero con datos distintos a los de esta terminal. " +
        "No lo vuelvas a cobrar: Avoqado lo concilia. Revisa Transacciones antes de intentar otra vez."

    /** E4: evidencia sin ganador acreditado (colisión de referencia o pendiente sin clasificar). */
    const val EVIDENCIA_SIN_GANADOR = "El banco aprobó; Avoqado conserva el cobro como evidencia y lo concilia. No lo vuelvas a cobrar."

    /**
     * 🔴 INTERINO — decisión de producto PENDIENTE (P2-9, auditoría del 11-sep).
     *
     * Efectivo y cripto de un cobro que pidió el POS son hoy una ruta de doble registro medida: la
     * terminal los cobra y los registra por su cuenta, pero el servidor sólo cierra la solicitud con
     * TARJETA, así que la fila queda UNKNOWN con el dinero ya cobrado y la tablet ofreciendo cobrar otra
     * vez. Mientras el founder decide (ocultarlos o aceptar CASH como cierre), se ocultan.
     *
     * Revertir es cambiar esta constante a `false`: la barrera durable
     * ([com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptLedger.iniciarEjecucionNoTarjeta])
     * sigue protegiendo la carrera contra el cancel en los dos casos.
     *
     * ⚠️ Pero ya NO basta con revertir (D6, 2-nov; M3 de su revisión): con el enlace remoto perdido (`_socketRequestId` nulo)
     * `puedeArrancarEfectivoOCripto` devuelve true, y un ViewModel nacido remoto registraría el efectivo como venta LOCAL con el
     * POS ya avisado de «cancelado». Antes de revertir hay que cerrar ese hueco (la guarda de identidad de D6 sólo cubre tarjeta).
     */
    const val OCULTAR_EFECTIVO_Y_CRIPTO_EN_COBRO_REMOTO = true

    /** ¿Este cobro lo pidió el POS? Al salir de él, la terminal le contesta y regresa a donde estaba (PAX, 3-nov). */
    fun esCobroDelPos(paymentSource: String?): Boolean = paymentSource == FUENTE_SOCKET

    /** ¿Se ofrecen Efectivo y Cripto en esta pantalla? `paymentSource` == "SOCKET" ⇒ cobro del POS. */
    fun permiteEfectivoYCripto(paymentSource: String?): Boolean =
        !(OCULTAR_EFECTIVO_Y_CRIPTO_EN_COBRO_REMOTO && paymentSource == FUENTE_SOCKET)

    /**
     * D18 (PAX sin WiFi, 3-nov): lo que dice la pantalla cuando la terminal no tiene red ANTES de tocar el lector. Es certeza, no
     * duda: no se llegó al SDK. El cobro del POS no trae botón de efectivo, así que no se le ofrece; y este texto también le llega
     * al POS como `errorMessage` si nadie toca nada.
     */
    fun textoSinRedAntesDeCobrar(paymentSource: String?): String =
        if (permiteEfectivoYCripto(paymentSource)) "Sin conexión a internet.\n\n¿Cobrar en efectivo?"
        else "Sin conexión a internet: no se cobró.\n\nReintenta cuando vuelva la red."

    /** hz:6e9bf65f:D1: hay red, pero Avoqado no contestó antes de tocar el lector. No se reintenta aquí un cobro
     *  del POS: mientras tanto el servidor pudo soltarlo y la tablet cobrarlo otra vez. Este texto también le llega a la tablet. */
    fun textoServidorCallado(paymentSource: String?): String =
        "Sin conexión con el servidor: no se cobró.\n\n" +
            if (permiteEfectivoYCripto(paymentSource)) "¿Cobrar en efectivo?" else "Vuelve a mandar el cobro cuando regrese la conexión."

    /**
     * hz:29b088b2:D1: ¿por qué NO se abre el lector para [requestId]? `null` = se puede. La PAX no anuncia su intento (S1, sólo Nexgo) y su
     * bandeja se entera tarde: sin internet el servidor soltó el cobro, la tablet recibió «no se cobró» y «Reintentar» abría el lector.
     * Misma regla que S1: sólo en vuelo se ejecuta. Sin respuesta no se abre; un error que sí contesta (404: servidor sin la ruta) no frena.
     */
    suspend fun motivoParaNoAbrirElLector(api: TerminalAttemptApiService, venueId: String, requestId: String): String? {
        val respuesta = try {
            api.getRequestStatus(venueId, requestId)
        } catch (cancelada: CancellationException) {
            throw cancelada
        } catch (error: Exception) {
            Timber.w(error, "📡 [Socket-Payment] El servidor no contestó por la solicitud %s", requestId)
            return textoServidorCallado(FUENTE_SOCKET)
        }
        if (!respuesta.isSuccessful)
            return textoServidorCallado(FUENTE_SOCKET).takeIf { ApiException.HttpError(respuesta.code(), "").servidorNoContesto }
        val cuerpo = respuesta.body()
        val estado = cuerpo?.request?.get("status")?.takeIf { it.isJsonPrimitive }?.asString
        return when {
            estado == "COMPLETED" -> noEjecutable(estado, yaCobrada = true)
            // `ejecutable` y no sólo el estado: en los 10 s en que el servidor decide soltarla, la sigue enseñando SENT.
            cuerpo?.ejecutable == false || estado !in listOf(null, "PENDING", "SENT") -> SOLICITUD_CERRADA
            else -> null
        }
    }

    const val FUENTE_SOCKET = "SOCKET"
}
