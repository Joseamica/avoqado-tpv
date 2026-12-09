package com.avoqado.cobropropio.motor

import com.avoqado.cobropropio.blumon.ClaseDelReverso
import com.avoqado.cobropropio.blumon.Clasificador
import com.avoqado.cobropropio.blumon.CuerpoCongelado
import com.avoqado.cobropropio.libreta.Compromiso
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelReverso
import com.avoqado.cobropropio.libreta.ResultadoParaReportar
import com.avoqado.cobropropio.libreta.TX_008
import com.avoqado.cobropropio.red.LimitesDelEnvio
import com.avoqado.cobropropio.red.Respuesta
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds

/**
 * Pasos 11 y 12 de §4: el compromiso y las vueltas del reverso con su techo, y el plazo. Corre en `NonCancellable` (paso 8).
 * El compromiso es UNA transacción que lee el reloj dentro ([com.avoqado.cobropropio.libreta.Libreta.comprometerYReclamar]): a
 * `t0 + limiteCompromiso` o después ya no se compromete (incierta, `NO_SE` sin reverso); antes, reclama la vuelta 1 en la misma
 * escritura; si el token de la venta contestó 401/403, tampoco (Task 14). El reverso no le pide permiso al SERVIDOR (bloque S,
 * D-2). Un reverso que Blumon confirma es `NoSeCobro` en ese instante; el reporte al SERVIDOR queda en la libreta (D-3). Cada
 * vuelta cierra con `salio` = su cuerpo salió completo o leyó `REVERSADA`. Un 401/403 corta las vueltas (L3).
 * Task 9: el compromiso y el cierre de cada vuelta guardan lo leído con [guardarLeido] (si no se puede, relanza).
 */
internal suspend fun MotorDeCobro.caminoDelReverso(r: MotorDeCobro.Registro, salida: MotorDeCobro.Salida, t0: Long) {
    val id = r.id
    val tope = t0 + relojes.techoDelReverso
    // Si el reverso ni se puede armar nunca sale un byte: no se compromete (dejaría una intención huérfana).
    if (runCatching { salida.cuerpo.conMotivoDeReverso() }.isFailure) return alPlazo(r)
    // #5 (paso 11): si el token de la venta contestó 401/403, la venta queda incierta sin compromiso ni vueltas.
    // Nunca se compromete sin plazo para una vuelta: con un techo menor que el límite (sólo en pruebas), manda el techo. Un
    // compromiso sin vuelta dejaría `NO_SE` + `NO_CONCLUYENTE`, que la pantalla de hoy (`decidir`) pinta «No se cobró».
    val limite = minOf(relojes.limiteCompromiso, relojes.techoDelReverso)
    val compromiso = guardarLeido(t0) { libreta.comprometerYReclamar(id, t0, tokenRechazado(salida.congelado.token), limite = limite) }
    if (compromiso != Compromiso.RECLAMADO) return emitirFila(r) // incierta o ya resuelta: manda la fila

    // Cada vuelta: reclamo durable ⇒ plazo ⇒ POST ⇒ clasificación, y su cierre en una transacción. El MISMO cuerpo congelado y el
    // MISMO token: después del CAS nunca se renueva (paso 7). Con el dueño de la venta: ningún otro reverso sale a la vez.
    terminandoAnterior(r)
    val congelado = salida.congelado
    var reclamada = true // la vuelta 1 ya la reclamó el compromiso
    while (reclamada || ahora() < tope) {
        // L3 (paso 12): el token ya contestó 401/403 (una vuelta, o la lectura tardía de la venta): no salen más vueltas. Una
        // vuelta ya reclamada se cierra sin envío.
        if (tokenRechazado(congelado.token)) {
            if (reclamada) enLibreta { libreta.cerrarVuelta(id, ClaseDelReverso.NoEnviado, null, null, salio = false) }
            break
        }
        if (!reclamada && !enLibreta { libreta.reclamarReverso(id) }) break
        reclamada = false
        val respuesta = if (ahora() >= tope) Respuesta.NoEnviada else unaVuelta(congelado, t0)
        if (Clasificador.pideLlavesNuevas(respuesta)) pedirLlavesNuevas() // T8 arreglos 1 (D): sólo una bandera
        if (respuesta is Respuesta.Http && respuesta.codigo in MotorDeCobro.TOKEN_VENCIDO) tokenVencido(congelado.token)
        val clase = Clasificador.reverso(respuesta, salida.esperado, catalogo, relojDePared)
        // Un `REVERSADA` leído prueba que el reverso llegó, aunque el transporte no viera regresar el vaciado (revisión Task 10).
        val salio = respuesta.cuerpoVaciado || clase is ClaseDelReverso.Confirmado
        when (clase) {
            is ClaseDelReverso.Confirmado -> {
                guardarLeido(t0) { libreta.cerrarVuelta(id, clase, ResultadoParaReportar.CONFIRMADO, EstadoDelIntento.NO_SE_COBRO, salio) }
                // El reporte es una obligación durable de la libreta: aquí sólo se adelanta un intento; `recuperar()` lo repite.
                fondo.launch { intentar { cola.entregar(id) } }
                emitirFila(r)
                return
            }
            is ClaseDelReverso.Rechazado -> {
                guardarLeido(t0) { libreta.cerrarVuelta(id, clase, ResultadoParaReportar.RECHAZADO, EstadoDelIntento.NO_SE, salio) }
                return emitirFila(r)
            }
            is ClaseDelReverso.Reintentar -> {
                guardarLeido(t0) { libreta.cerrarVuelta(id, clase, null, null, salio) }
                if (tokenRechazado(congelado.token) || ahora() + relojes.pausaEntreReversos >= tope) break // L3: sin pausa
                delay(relojes.pausaEntreReversos)
            }
            // Cero bytes sólo pasa con el primer byte ya vencido (el techo): no queda otra vuelta (§4 paso 12, «pausa y otra»).
            ClaseDelReverso.NoEnviado -> {
                guardarLeido(t0) { libreta.cerrarVuelta(id, clase, null, null, salio) }
                break
            }
        }
    }
    alPlazo(r)
}

/**
 * Una vuelta: su respuesta tal cual. Una excepción del puerto pudo pasar con bytes escritos: es un «sin respuesta» (pudo
 * entrar), nunca un «no salió».
 *
 * R3-2 e I2 (Task 6): lo que llegó nunca lo tira el reloj. El transporte deja la respuesta en el [buzon] en cuanto la lee (o
 * corta la lectura en `lecturaHasta`), antes de reanudar esta corrutina; el reloj de afuera vence DESPUÉS de `lecturaHasta`, así
 * que sólo frena a un puerto que no respeta sus límites, y aun entonces se devuelve lo del buzón (con su `cuerpoVaciado`).
 */
private suspend fun MotorDeCobro.unaVuelta(congelado: CuerpoCongelado, t0: Long): Respuesta {
    val buzon = AtomicReference<Respuesta?>(null)
    // Task 3: los plazos absolutos de ESTA vuelta. Su primer byte, antes del techo; su cuerpo, a lo más `envioVuelta` desde que
    // empieza y nunca después del techo; su lectura, a lo más `esperaReverso` y nunca después del fin del veto.
    val tope = t0 + relojes.techoDelReverso
    val inicio = ahora()
    val limites = LimitesDelEnvio(
        tope, minOf(inicio + relojes.envioVuelta, tope), minOf(inicio + relojes.esperaReverso, t0 + relojes.finDelVeto),
    )
    val respuesta = withTimeoutOrNull(limites.lecturaHasta - ahora() + MARGEN_DEL_RELOJ_DE_AFUERA) {
        intentar {
            blumon.reversar(congelado, relojes.esperaReverso.milliseconds, limites) { buzon.compareAndSet(null, it) }
        } ?: Respuesta.SinRespuesta("EXCEPCION", false)
    }
    return buzon.get() ?: respuesta ?: Respuesta.SinRespuesta("TIEMPO", false)
}

/** I2: el reloj de afuera de una vuelta vence esto DESPUÉS de su `lecturaHasta`, para que el transporte corte primero. */
private const val MARGEN_DEL_RELOJ_DE_AFUERA = 1_000L

/**
 * F. Al vencer el plazo, o si ya no había tiempo (o forma) para reversar: cierra como `NO_SE` lo que siga en duda y publica lo
 * que diga la fila (si una aprobación ganó la escritura justo antes, manda ella).
 */
private suspend fun MotorDeCobro.alPlazo(r: MotorDeCobro.Registro) {
    val id = r.id
    enLibreta {
        val f = libreta.buscar(id)
        when {
            f == null -> Unit
            f.reverso == EstadoDelReverso.COMPROMETIDO -> libreta.cerrarSinVuelta(id)
            f.reverso == EstadoDelReverso.NO_CONCLUYENTE && f.pudoEntrar ->
                libreta.cerrarVuelta(id, ClaseDelReverso.NoEnviado, ResultadoParaReportar.PUDO_ENTRAR, EstadoDelIntento.NO_SE, salio = false)
            f.reverso == EstadoDelReverso.NO_CONCLUYENTE && f.ultimoCodigoReverso == TX_008 ->
                libreta.cerrarVuelta(id, ClaseDelReverso.NoEnviado, ResultadoParaReportar.RECHAZADO, EstadoDelIntento.NO_SE, salio = false)
            // Revisión final B1 (§3 «`NO_SE`, `reverso_salio = true` | + reporte»): el reverso salió completo y sólo hubo una prueba
            // de que no entró (`RQ_006`): su reporte «sin confirmar» (`PUDO_ENTRAR` ⇒ `SIN_RESPUESTA`) en la misma escritura.
            f.reverso == EstadoDelReverso.NO_CONCLUYENTE && f.reversoSalio && f.estado == EstadoDelIntento.ENVIADO ->
                libreta.cerrarVuelta(id, ClaseDelReverso.NoEnviado, ResultadoParaReportar.PUDO_ENTRAR, EstadoDelIntento.NO_SE, salio = false)
            else -> ponerNoSe(id) // ninguna vuelta salió completa, o la fila ya no está en vuelo
        }
        Unit
    }
    emitirFila(r)
}
