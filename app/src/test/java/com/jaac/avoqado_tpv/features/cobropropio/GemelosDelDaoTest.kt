package com.jaac.avoqado_tpv.features.cobropropio

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import com.avoqado.cobropropio.libreta.IntentoEntity
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.features.payment.data.ledger.FilaSinPareja
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptDao
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.KIND_REFUND
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_AUTORIZADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_AUTORIZANDO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_CERRADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_DESCARTADA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_ENTREGADA_A_COLA
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_HOST_RESPONDIO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_INDETERMINADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_KERNEL_ACTIVO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_PREPARANDO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_REGISTRADO
import com.jaac.avoqado_tpv.features.payment.data.ledger.PaymentAttemptEntity.Companion.STATE_REGISTRO_FALLIDO
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * V12 v4: los gemelos bloqueantes (`…Ahora`) que escribe el gancho del motor DENTRO de la transacción de la libreta llevan el
 * MISMO SQL que su original `suspend`. En dos copias idénticas de la fila, el original y su gemelo dan el mismo `n` y dejan la
 * misma fila columna por columna, para cada estado × evidencia × motivo, repetidos y sin fila. Al final, las dos consultas nuevas
 * del barrido del motor (D7).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class GemelosDelDaoTest {
    private lateinit var db: AvoqadoDatabase
    private lateinit var dao: PaymentAttemptDao

    @Before fun abrir() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.paymentAttemptDao()
    }

    @After fun cerrar() = db.close()

    private data class Variante(val estado: String, val evidencia: String, val motivo: String?)

    private val variantes = ESTADOS.flatMap { e -> EVIDENCIAS.keys.flatMap { ev -> MOTIVOS.map { m -> Variante(e, ev, m) } } }

    private fun fila(id: String, v: Variante) = EVIDENCIAS.getValue(v.evidencia)(
        PaymentAttemptEntity(
            attemptId = id, venueId = "venue-1", processor = "BLUMON", state = v.estado, amountCents = 12_300, tipCents = 0,
            recordingRoute = "FAST", paymentContextJson = CONTEXTO, lastError = v.motivo, createdAt = 1_000, updatedAt = 1_000,
        ),
    )

    /**
     * El original sobre la copia A y el gemelo sobre la B, con los mismos argumentos, dos vueltas (la segunda con otra hora);
     * después, sin fila. Regresa los `n` que vio.
     */
    private suspend fun mismoEfecto(nombre: String, original: suspend (String, Long) -> Int, gemelo: (String, Long) -> Int): Set<Int> {
        val vistos = mutableSetOf<Int>()
        for ((i, v) in variantes.withIndex()) {
            val a = "a-$nombre-$i"
            val b = "b-$nombre-$i"
            check(dao.insert(fila(a, v)) > 0 && dao.insert(fila(b, v)) > 0)
            for (vuelta in 0..1) {
                val ahora = 5_000L + vuelta
                val n = original(a, ahora)
                assertEquals("$nombre $v vuelta $vuelta", n, gemelo(b, ahora))
                assertEquals("$nombre $v vuelta $vuelta", dao.getById(a)!!.copy(attemptId = "x"), dao.getById(b)!!.copy(attemptId = "x"))
                vistos += n
            }
        }
        assertEquals("$nombre sin fila", original("no-existe", 5_000), gemelo("no-existe", 5_000))
        assertEquals("$nombre sin fila", 0, gemelo("no-existe", 5_000))
        return vistos
    }

    @Test fun `casHostRespondedAhora aprobado es casHostResponded`() = runBlocking<Unit> {
        val vistos = mismoEfecto(
            "aprobado",
            { id, t -> dao.casHostResponded(id, ORIGEN, STATE_HOST_RESPONDIO, t, "4321000", "REF-1", "AUT123", true) },
            { id, t -> dao.casHostRespondedAhora(id, ORIGEN, STATE_HOST_RESPONDIO, t, "4321000", "REF-1", "AUT123", true) },
        )
        assertEquals(setOf(0, 1), vistos)
    }

    @Test fun `casHostRespondedAhora rechazo es casHostResponded`() = runBlocking<Unit> {
        val vistos = mismoEfecto(
            "rechazo",
            { id, t -> dao.casHostResponded(id, ORIGEN, STATE_DESCARTADA, t, null, null, null, false) },
            { id, t -> dao.casHostRespondedAhora(id, ORIGEN, STATE_DESCARTADA, t, null, null, null, false) },
        )
        assertEquals(setOf(0, 1), vistos)
    }

    @Test fun `casWithErrorAhora es casWithError, a DESCARTADA y a INDETERMINADO`() = runBlocking<Unit> {
        val aDescartada = mismoEfecto(
            "descartada",
            { id, t -> dao.casWithError(id, ORIGEN, STATE_DESCARTADA, t, "motor_no_se") },
            { id, t -> dao.casWithErrorAhora(id, ORIGEN, STATE_DESCARTADA, t, "motor_no_se") },
        )
        val enCurso = listOf(STATE_AUTORIZANDO, STATE_KERNEL_ACTIVO, STATE_PREPARANDO)
        val aIndeterminado = mismoEfecto(
            "indeterminado",
            { id, t -> dao.casWithError(id, enCurso, STATE_INDETERMINADO, t, "TIMEOUT") },
            { id, t -> dao.casWithErrorAhora(id, enCurso, STATE_INDETERMINADO, t, "TIMEOUT") },
        )
        assertEquals(setOf(0, 1), aDescartada)
        assertEquals(setOf(0, 1), aIndeterminado)
    }

    @Test fun `marcarSdkRegresoAhora es marcarSdkRegreso y conserva la primera hora`() = runBlocking<Unit> {
        val vistos = mismoEfecto("regreso", { id, t -> dao.marcarSdkRegreso(id, t) }, { id, t -> dao.marcarSdkRegresoAhora(id, t) })
        assertEquals(setOf(1), vistos)
        assertEquals(5_000L, dao.getById("b-regreso-0")!!.sdkReturnedAt)
    }

    @Test fun `casWithCardDetailsAhora es casWithCardDetails de HOST_RESPONDIO a HOST_RESPONDIO`() = runBlocking<Unit> {
        val respondio = listOf(STATE_HOST_RESPONDIO)
        val vistos = mismoEfecto(
            "tarjeta",
            { id, t -> dao.casWithCardDetails(id, respondio, STATE_HOST_RESPONDIO, t, "400000******0010", "VISA", "CONTACTLESS") },
            { id, t -> dao.casWithCardDetailsAhora(id, respondio, STATE_HOST_RESPONDIO, t, "400000******0010", "VISA", "CONTACTLESS") },
        )
        assertEquals(setOf(0, 1), vistos)
    }

    // ── D7: las dos consultas del barrido del motor ─────────────────────────────────────────────────────────────────────────

    private fun delMotor(id: String, creada: Long, estado: String = STATE_KERNEL_ACTIVO) = PaymentAttemptEntity(
        attemptId = id, venueId = "venue-1", processor = "BLUMON", state = estado, amountCents = 12_300, tipCents = 0,
        recordingRoute = "FAST", paymentContextJson = CONTEXTO, createdAt = creada, updatedAt = creada,
    )

    private fun pareja(id: String) = IntentoEntity(
        attemptId = id, operacion = Operacion.VENTA, venueId = "venue-1", importeCentavos = 12_300, vinculado = true, posId = "4321",
        serieBlumon = "SERIE00099", ambiente = Ambiente.SANDBOX, versionSdk = "tpv-prueba", origen = Origen.VINCULADO_AL_POS,
    )

    @Test fun `D7 filasDelMotorSinFila trae solo las que el CAS puede cerrar, sin pareja, en orden y con tope`() = runBlocking<Unit> {
        val incluidas = listOf(
            delMotor("inc-1", 2_000, STATE_PREPARANDO),
            delMotor("inc-2", 2_001),
            delMotor("inc-3", 2_002, STATE_AUTORIZANDO),
            delMotor("inc-4", 2_003, STATE_INDETERMINADO),
            delMotor("inc-5", 2_004).copy(hostApproved = false),
            delMotor("inc-6", 2_004).copy(serverProcessorEvidence = "DECLINED"),
        )
        val excluidas = listOf(
            delMotor("exc-reembolso", 1_000).copy(kind = KIND_REFUND),
            delMotor("exc-respondio", 1_000, STATE_HOST_RESPONDIO),
            delMotor("exc-descartada", 1_000, STATE_DESCARTADA),
            delMotor("exc-sin-marca", 1_000).copy(paymentContextJson = """{"cobradoPor":"SDK"}"""),
            delMotor("exc-con-pareja", 1_000),
            delMotor("exc-host-aprobo", 1_000).copy(hostApproved = true),
            delMotor("exc-evidencia", 1_000).copy(serverProcessorEvidence = "APPROVED"),
            delMotor("exc-veto", 1_000).copy(serverVeto = "VETO_DE_PRUEBA"),
            delMotor("exc-pago", 1_000).copy(serverPaymentId = "pago-1"),
            delMotor("exc-desenlace", 1_000).copy(serverOutcome = "RECORDED"),
        )
        (incluidas.reversed() + excluidas).forEach { check(dao.insert(it) > 0) }
        check(db.libretaDao().insertar(pareja("exc-con-pareja")) > 0)

        assertEquals(incluidas.map { FilaSinPareja(it.attemptId, it.createdAt) }, dao.filasDelMotorSinFila(MARCA))

        repeat(60) { check(dao.insert(delMotor("tope-%02d".format(it), 3_000L + it)) > 0) }
        val lote = dao.filasDelMotorSinFila(MARCA)
        assertEquals(50, lote.size)
        assertEquals(incluidas.map { it.attemptId } + (0 until 44).map { "tope-%02d".format(it) }, lote.map { it.attempt_id })
    }

    @Test fun `D7 filasDelMotorAprobadasSinRegistrar trae los aprobados del motor sin registrar, en orden y con tope`() = runBlocking<Unit> {
        val aprobada = { id: String, creada: Long, estado: String -> delMotor(id, creada, estado).copy(hostApproved = true) }
        val incluidas = listOf(
            aprobada("inc-1", 2_000, STATE_HOST_RESPONDIO),
            aprobada("inc-2", 2_001, STATE_AUTORIZADO),
            aprobada("inc-3", 2_001, STATE_REGISTRO_FALLIDO),
        )
        val excluidas = listOf(
            delMotor("exc-sin-aprobar", 1_000, STATE_HOST_RESPONDIO),
            delMotor("exc-rechazo", 1_000, STATE_HOST_RESPONDIO).copy(hostApproved = false),
            aprobada("exc-registrada", 1_000, STATE_REGISTRADO),
            aprobada("exc-cola", 1_000, STATE_ENTREGADA_A_COLA),
            aprobada("exc-cerrada", 1_000, STATE_CERRADA),
            aprobada("exc-indeterminado", 1_000, STATE_INDETERMINADO),
            aprobada("exc-reembolso", 1_000, STATE_HOST_RESPONDIO).copy(kind = KIND_REFUND),
            aprobada("exc-sin-marca", 1_000, STATE_HOST_RESPONDIO).copy(paymentContextJson = """{"cobradoPor":"SDK"}"""),
        )
        (incluidas.reversed() + excluidas).forEach { check(dao.insert(it) > 0) }

        assertEquals(incluidas.map { it.attemptId }, dao.filasDelMotorAprobadasSinRegistrar(MARCA))

        repeat(60) { check(dao.insert(aprobada("tope-%02d".format(it), 3_000L + it, STATE_HOST_RESPONDIO)) > 0) }
        assertEquals(
            incluidas.map { it.attemptId } + (0 until 47).map { "tope-%02d".format(it) },
            dao.filasDelMotorAprobadasSinRegistrar(MARCA),
        )
    }

    private companion object {
        const val CONTEXTO = """{"cobradoPor":"MOTOR"}"""
        const val MARCA = "\"cobradoPor\":\"MOTOR\""

        val ORIGEN = listOf(STATE_PREPARANDO, STATE_KERNEL_ACTIVO, STATE_AUTORIZANDO, STATE_INDETERMINADO)

        val ESTADOS = listOf(
            STATE_PREPARANDO, STATE_KERNEL_ACTIVO, STATE_AUTORIZANDO, STATE_HOST_RESPONDIO, STATE_AUTORIZADO, STATE_REGISTRADO,
            STATE_REGISTRO_FALLIDO, STATE_ENTREGADA_A_COLA, STATE_CERRADA, STATE_DESCARTADA, STATE_INDETERMINADO,
        )

        val EVIDENCIAS: Map<String, (PaymentAttemptEntity) -> PaymentAttemptEntity> = mapOf(
            "sin evidencia" to { it },
            "server_veto" to { it.copy(serverVeto = "VETO_DE_PRUEBA") },
            "server_processor_evidence" to { it.copy(serverProcessorEvidence = "APPROVED") },
            "host_approved" to { it.copy(hostApproved = true) },
        )

        val MOTIVOS = listOf(null, "TIMEOUT", "handoff_contrato_contradictorio")
    }
}
