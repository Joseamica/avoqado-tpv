package com.jaac.avoqado_tpv.core.data.local

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.EstadoDelIntento
import com.avoqado.cobropropio.libreta.EstadoDelRegistro
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.data.local.entity.PendingPaymentEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** hz:15ec4b14:D11: qué cobros con tarjeta YA aprobados siguen sólo en esta terminal: en la cola, en los intentos del SDK y en la libreta del motor de la PAX. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class AprobadosPorSubirRoomTest {
    private lateinit var db: AvoqadoDatabase

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun cerrar() = db.close()

    private suspend fun enCola(
        ref: String, monto: String, propina: String, hora: Long, estado: String = "PENDING", permanente: Boolean = false, autorizacion: String = "502511",
    ) = db.pendingPaymentDao().insertRow(
        PendingPaymentEntity(
            referenceNumber = ref, venueId = "v", staffId = "s", amount = monto, tip = propina, rating = null, merchantAccountId = "m",
            blumonSerialNumber = "", maskedPan = null, cardBrand = null, entryMode = "CHIP", isInternational = false,
            authorizationNumber = autorizacion, idempotencyKey = "k-$ref", createdAt = hora, syncStatus = estado, permanent = permanente,
        ),
    )

    private fun delMotor(folio: String, centavos: Long, hora: Long, estado: EstadoDelIntento, registro: EstadoDelRegistro?, operacion: Operacion = Operacion.VENTA) =
        db.libretaDao().insertar(
            IntentoEntity(
                attemptId = folio.padStart(32, '0'), operacion = operacion, venueId = "v", importeCentavos = centavos, vinculado = false,
                posId = "4321", serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba",
                origen = Origen.LOCAL_SIN_SOLICITUD, estado = estado, registro = registro, creadoEnParedMs = hora,
            ),
        )

    private suspend fun delSdk(
        id: String, estado: String, aprobado: Boolean?, contexto: String = "{}", tipo: String = "SALE", procesador: String = "BLUMON", sdkTermino: Long? = null,
    ) = db.paymentAttemptDao().insert(
        PaymentAttemptEntity(id, "v", procesador, kind = tipo, state = estado, amountCents = 4_000, tipCents = 500, recordingRoute = "FAST",
            paymentContextJson = contexto, createdAt = 400, updatedAt = 900, hostApproved = aprobado, sdkReturnedAt = sdkTermino))

    /** El aviso verde de «sin confirmar»: un aprobado no puede salir en los dos con textos que se contradicen (Codex plan r1 #4). */
    private suspend fun enDuda() = db.remotePaymentRequestDao().observePendingObligations("v").first().size

    @Test fun `trae lo que el banco aprobó por el SDK y todavía no llega a la cola, y deja de salir como sin confirmar`() = runBlocking<Unit> {
        delSdk("autorizado", "AUTORIZADO", aprobado = null)
        delSdk("respondio", "HOST_RESPONDIO", aprobado = true, sdkTermino = 800)
        delSdk("fallido", "REGISTRO_FALLIDO", aprobado = true)

        assertThat(leidos()).containsExactly(Triple(4_500L, 400L, false), Triple(4_500L, 400L, false), Triple(4_500L, 400L, false))
        assertThat(enDuda()).isEqualTo(0)
    }

    @Test fun `no llama aprobado a un intento del SDK en duda, rechazado, ya entregado a la cola, del motor o de una devolución`() = runBlocking<Unit> {
        delSdk("sin-respuesta", "HOST_RESPONDIO", aprobado = false)
        delSdk("en-duda", "INDETERMINADO", aprobado = null)
        delSdk("chip-rechazo", "INDETERMINADO", aprobado = null) // el banco aprobó y el chip rechazó el cierre: no se sabe
        delSdk("en-la-cola", "ENTREGADA_A_COLA", aprobado = true)
        delSdk("motor", "AUTORIZADO", aprobado = true, contexto = """{"cobradoPor":"MOTOR"}""")
        delSdk("devolucion", "AUTORIZADO", aprobado = true, tipo = PaymentAttemptEntity.KIND_REFUND)

        assertThat(leidos()).isEmpty()
        assertThat(enDuda()).isEqualTo(3)
    }

    /** Codex código r1 #1: en la PAX el banco aprueba y después el chip todavía puede rechazar el cierre: mientras no termine, no se sabe. */
    @Test fun `con el chip de la PAX todavía cerrando no lo llama aprobado, y la Nexgo, que no marca ese final, sí`() = runBlocking<Unit> {
        delSdk("chip-cerrando", "HOST_RESPONDIO", aprobado = true)
        assertThat(leidos()).isEmpty()
        assertThat(enDuda()).isEqualTo(1)

        delSdk("nexgo", "HOST_RESPONDIO", aprobado = true, procesador = "ANGELPAY")
        assertThat(leidos()).hasSize(1)
        assertThat(enDuda()).isEqualTo(1)
    }

    /** Codex código r2 #1: la app murió con el chip cerrando; la recuperación no pudo registrar, y eso no prueba que el chip haya aceptado. */
    @Test fun `un chip a medias sigue sin confirmar aunque la recuperación falle, y el que sí terminó se anuncia`() = runBlocking<Unit> {
        delSdk("a-medias", "HOST_RESPONDIO", aprobado = true)
        delSdk("terminado", "HOST_RESPONDIO", aprobado = true, sdkTermino = 800)
        for (id in listOf("a-medias", "terminado")) {
            assertThat(db.paymentAttemptDao().claimRecoveryConElSdkFuera(id, "v", now = 1_000, leaseUntil = 5_000, processToken = "otro-proceso")).isEqualTo(1)
            assertThat(db.paymentAttemptDao().completeRecovery(id, "v", 5_000, "REGISTRO_FALLIDO", 2_000, "Cobrado; registro pendiente")).isEqualTo(1)
        }

        assertThat(db.pendingPaymentDao().observarAprobadosPorSubir().first().map { it.id }).containsExactly("terminado")
        assertThat(enDuda()).isEqualTo(1)
        // Y en cuanto se registra, deja de salir en los dos.
        assertThat(db.paymentAttemptDao().claimRecoveryConElSdkFuera("a-medias", "v", 6_000, 9_000, "otro-proceso")).isEqualTo(1)
        assertThat(db.paymentAttemptDao().completeRecovery("a-medias", "v", 9_000, "REGISTRADO", 7_000, null)).isEqualTo(1)
        assertThat(enDuda()).isEqualTo(0)
    }

    /** Codex código r2 #2: con otro `id` en la cola, la espera de 15 s volvía a empezar y el aviso desaparecía. */
    @Test fun `al pasar a la cola conserva la llave del cobro, y sin llave lleva la de su fila`() = runBlocking<Unit> {
        enCola("REF-1", "20.00", "0.00", hora = 2)
        val sinLlave = db.pendingPaymentDao().insertRow(
            db.pendingPaymentDao().findByReference("REF-1", "v")!!.copy(id = 0, referenceNumber = "REF-2", idempotencyKey = null, createdAt = 1),
        )
        assertThat(db.pendingPaymentDao().observarAprobadosPorSubir().first().map { it.id }).containsExactly("k-REF-1", "cola-$sinLlave").inOrder()
    }

    private suspend fun leidos() = db.pendingPaymentDao().observarAprobadosPorSubir().first().map { Triple(it.totalCentavos, it.desdeMillis, it.enLaCola) }

    @Test fun `trae las tarjetas aprobadas de la cola y del motor, con propina y de la mas nueva a la mas vieja`() = runBlocking<Unit> {
        enCola("REF-1", "20.00", "3.35", hora = 100)
        enCola("REF-2", "85.10", "0.00", hora = 300, estado = "SYNCING")
        enCola("REF-3", "7.00", "0.00", hora = 50, estado = "FAILED")
        delMotor("a", 30_000, hora = 200, EstadoDelIntento.APROBADO, EstadoDelRegistro.PENDIENTE)

        assertThat(leidos()).containsExactly(
            Triple(8_510L, 300L, true), Triple(30_000L, 200L, false), Triple(2_335L, 100L, true), Triple(700L, 50L, true),
        ).inOrder()
        assertThat(db.pendingPaymentDao().observarAprobadosPorSubir().first().map { it.fallo }).containsExactly(false, false, false, true).inOrder()
    }

    @Test fun `no llama aprobado al efectivo, a lo ya subido, a lo rechazado ni a lo que sigue en duda`() = runBlocking<Unit> {
        enCola("CASH-1", "20.00", "0.00", hora = 1)
        enCola("REF-4", "20.00", "0.00", hora = 1, autorizacion = "EFECTIVO-9")
        enCola("REF-5", "20.00", "0.00", hora = 1, estado = "SUCCESS")
        enCola("REF-6", "20.00", "0.00", hora = 1, estado = "FAILED", permanente = true)
        delMotor("b", 100, hora = 1, EstadoDelIntento.APROBADO, EstadoDelRegistro.REGISTRADO)
        delMotor("c", 100, hora = 1, EstadoDelIntento.ENVIADO, EstadoDelRegistro.PENDIENTE)
        delMotor("d", 100, hora = 1, EstadoDelIntento.RECHAZADO, null)
        delMotor("e", 100, hora = 1, EstadoDelIntento.NO_SE, null)
        delMotor("f", 100, hora = 1, EstadoDelIntento.APROBADO, EstadoDelRegistro.PENDIENTE, operacion = Operacion.CANCELACION)

        assertThat(leidos()).isEmpty()
    }
}
