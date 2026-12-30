package com.jaac.avoqado_tpv.features.tables.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.jaac.avoqado_tpv.core.data.local.AvoqadoDatabase
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.shift.data.legacyShiftBoundaryFixture
import com.jaac.avoqado_tpv.features.tables.data.api.TablesApiService
import com.jaac.avoqado_tpv.features.tables.data.api.dto.OrderDetailResponse
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentAck
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsRequest
import com.jaac.avoqado_tpv.features.tables.data.api.dto.SyncIntentsResponse
import com.jaac.avoqado_tpv.features.tables.data.local.SyncIntentEntity
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import com.jaac.avoqado_tpv.features.tables.domain.model.OrderDetail
import com.jaac.avoqado_tpv.features.tables.domain.model.SeparadaDe
import com.jaac.avoqado_tpv.features.tables.presentation.TableCheckoutState
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException
import java.math.BigDecimal

/**
 * hz:14c40593:D5 (T3): cuánto debe cada cuenta de una mesa separada SIN RED. Se separa de verdad ([TablesRepository.separarCuenta]) sobre la
 * cola REAL en Room, con el SERVIDOR callado. La mesa es la del plan: Tacos $118.80 + Refresco $39.60 + Pozole $89.10 = $247.50.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, application = Application::class, sdk = [28])
class SaldoDeCuentaSeparadaTest {

    private val db: AvoqadoDatabase =
        Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), AvoqadoDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    private val secureStorage = mockk<SecureStorage>().also { every { it.getSerialNumber() } returns "AVQD-PRUEBA"; every { it.getFirmaDeAutor() } returns null }
    private val api = mockk<TablesApiService>().also { coEvery { it.syncIntents(VENUE, any()) } throws IOException("sin red") }
    private val outbox = SyncOutbox(db.syncIntentDao(), api, secureStorage, shiftRepository = legacyShiftBoundaryFixture())
    private val repo = TablesRepository(api, outbox, mockk<PermissionsRepository>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
    private var saldos = SaldoDeMesaSinRed(outbox)
    private val alLeer = saldos.sello()

    @After
    fun cerrar() = db.close()

    // ── La cuenta nueva debe lo que se llevó; la original, lo que le quedó ──

    @Test
    fun `cada cuenta debe lo suyo, también después de reiniciar la app`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)

        assertThat(debe(nueva)).isEqualTo("128.70")
        assertThat(debe(ORIGINAL)).isEqualTo("118.80")

        saldos = SaldoDeMesaSinRed(outbox) // lo que vivía en memoria se perdió; la cola no
        assertThat(debe(nueva)).isEqualTo("128.70")
        assertThat(debe(ORIGINAL)).isEqualTo("118.80")
    }

    @Test
    fun `separada dos veces, la original debe lo que le dejó la última y las tres suman la mesa`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        assertThat(debe(ORIGINAL)).isEqualTo("158.40")

        val refresco = separar(MESA_4.sin(POZOLE), REFRESCO)

        assertThat(listOf(debe(pozole), debe(refresco), debe(ORIGINAL))).containsExactly("89.10", "39.60", "118.80").inOrder()
        assertThat(listOf(pozole, refresco, ORIGINAL).sumOf { BigDecimal(debe(it)) }).isEqualTo(BigDecimal("247.50"))
    }

    @Test
    fun `P1 la primera ya subió y la segunda no, la original debe lo que dejó la segunda, no se resta nada a mano`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        val efectivo = cobrar("localOrderId", pozole, 8_910)
        separar(MESA_4.sin(POZOLE), REFRESCO)

        subio(separacionDe(pozole))
        assertThat(debe(ORIGINAL)).isEqualTo("118.80") // con el efectivo del Pozole todavía en la cola
        subio(efectivo)
        assertThat(debe(ORIGINAL)).isEqualTo("118.80") // y ya arriba
    }

    @Test
    fun `si ya subieron todas y no se ha releído, la original espera`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        subio(separacionDe(pozole))

        assertThat(debe(ORIGINAL)).isEqualTo(SALDO_NO_RECUPERADO)
        assertThat(debe(pozole)).isEqualTo(SALDO_NO_RECUPERADO)
    }

    // ── Lo que se pide y se cobra después ───────────────────────────────────

    @Test
    fun `sin descuentos ni cargos, lo que se pide después se suma a cada una`() = runBlocking<Unit> {
        val nueva = separar(MESA_4.copy(sinAjustes = true), REFRESCO, POZOLE)
        pedirCafe("localOrderId", nueva)
        pedirCafe("orderId", ORIGINAL)

        assertThat(debe(nueva)).isEqualTo("173.70") // 128.70 + 45
        assertThat(debe(ORIGINAL)).isEqualTo("163.80") // 118.80 + 45
    }

    @Test
    fun `P1 con descuento o servicio, lo que vale lo pedido después lo dice el SERVIDOR`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)
        pedirCafe("localOrderId", nueva)
        pedirCafe("orderId", ORIGINAL)

        assertThat(debe(nueva)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `una ronda sin su valor, como la guardaba la versión anterior, deja a la cuenta esperando`() = runBlocking<Unit> {
        val nueva = separar(MESA_4.copy(sinAjustes = true), REFRESCO, POZOLE)
        pedirCafe("localOrderId", nueva, valor = null)
        pedirCafe("orderId", ORIGINAL, valor = null)

        assertThat(debe(nueva)).isEqualTo(SALDO_NO_RECUPERADO)
        assertThat(debe(ORIGINAL)).isEqualTo(SALDO_NO_RECUPERADO)
    }

    @Test
    fun `P1 una ronda de antes que ya subió no deja a la original sin poder cobrarse`() = runBlocking<Unit> {
        subio(pedirCafe("orderId", ORIGINAL))

        separar(MESA_4, REFRESCO, POZOLE)

        assertThat(debe(ORIGINAL)).isEqualTo("118.80")
    }

    @Test
    fun `el efectivo de cada cuenta baja sólo la suya, sin contar la propina`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)
        cobrar("localOrderId", nueva, 12_870)
        cobrar("orderId", ORIGINAL, 5_000)

        assertThat(debe(nueva)).isEqualTo("0.00")
        assertThat(debe(ORIGINAL)).isEqualTo("68.80")
    }

    // ── Deshacer ────────────────────────────────────────────────────────────

    @Test
    fun `deshacer la última regresa todo a la original y la nueva ya no se cobra`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        deshacer(nueva)

        assertThat(debe(ORIGINAL)).isEqualTo("247.50")
        assertThat(debe(nueva)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `P1 separar, deshacer y separar otra cosa suma otra vez la mesa`() = runBlocking<Unit> {
        deshacer(separar(MESA_4, POZOLE))
        val refresco = separar(MESA_4, REFRESCO)

        assertThat(debe(refresco)).isEqualTo("39.60")
        assertThat(debe(ORIGINAL)).isEqualTo("207.90")
    }

    @Test
    fun `separar dos y deshacer la segunda deja a la original con lo de la primera`() = runBlocking<Unit> {
        separar(MESA_4, POZOLE)
        deshacer(separar(MESA_4.sin(POZOLE), REFRESCO))

        assertThat(debe(ORIGINAL)).isEqualTo("158.40")
    }

    @Test
    fun `P1 un deshacer con algo en medio no cuenta, la original no cobra lo que ya se pagó`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        val efectivo = cobrar("localOrderId", nueva, 8_910)
        deshacer(nueva)
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)

        outbox.applyAck(efectivo, SyncIntentEntity.STATUS_REJECTED, "SHIFT_CLOSED") // el dinero sigue en el cajón
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `P1 un deshacer que no es de la última, o cuya separación ya subió, deja a la original esperando`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        separar(MESA_4.sin(POZOLE), REFRESCO)
        deshacer(pozole)
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)

        subio(separacionDe(pozole))
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        separar(MESA_4.sin(REFRESCO), TACOS) // detrás de un deshacer que no se sabe si entró
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    // ── En gris, con su razón ───────────────────────────────────────────────

    @Test
    fun `separada sin saber el importe, las dos esperan a la conexión y lo dicen`() = runBlocking<Unit> {
        val nueva = separar(MESA_4.copy(cobrable = false), POZOLE)
        assertThat(debe(nueva)).isEqualTo(FALTA_SU_IMPORTE)
        assertThat(debe(ORIGINAL)).isEqualTo(FALTA_SU_IMPORTE)

        separar(MESA_4.sin(POZOLE), REFRESCO) // aunque la segunda sí lo traiga
        assertThat(debe(ORIGINAL)).isEqualTo(FALTA_SU_IMPORTE)
    }

    @Test
    fun `una separación de la versión anterior, sin foto ni importe, no truena y espera`() = runBlocking<Unit> {
        encolar(SyncIntentTypes.SPLIT_ORDER, """{"orderId":"$ORIGINAL","itemRefs":["item-pozole"],"newLocalOrderId":"K-vieja"}""")

        assertThat(debe("K-vieja")).isEqualTo(FALTA_SU_IMPORTE)
        assertThat(debe(ORIGINAL)).isEqualTo(FALTA_SU_IMPORTE)
        assertThat(paraSeparar(LEIDA)).isNull() // no se sabe qué productos se fueron
    }

    @Test
    fun `cualquier otro cambio por subir deja en gris sólo a la cuenta que lo tiene`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)
        encolar(SyncIntentTypes.APPLY_DISCOUNT, """{"orderId":"$ORIGINAL","discountId":"d-1"}""")
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(debe(nueva)).isEqualTo("128.70")

        encolar(SyncIntentTypes.MOVE_ORDER, """{"localOrderId":"$nueva","targetTableId":"mesa-7"}""")
        assertThat(debe(nueva)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `P1 cambiarle el nombre a cualquiera de las dos no impide cobrarla, las personas sí`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)
        encolar(SyncIntentTypes.UPDATE_DETAILS, """{"localOrderId":"$nueva","name":"Juan"}""")
        encolar(SyncIntentTypes.UPDATE_DETAILS, """{"orderId":"$ORIGINAL","name":"Ana"}""")
        assertThat(listOf(debe(nueva), debe(ORIGINAL))).containsExactly("128.70", "118.80").inOrder()

        encolar(SyncIntentTypes.UPDATE_DETAILS, """{"localOrderId":"$nueva","covers":8}""")
        assertThat(debe(nueva)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `un efectivo rechazado se resuelve antes de volver a cobrar esa cuenta`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, REFRESCO, POZOLE)
        outbox.applyAck(cobrar("localOrderId", nueva, 12_870), SyncIntentEntity.STATUS_REJECTED, "SHIFT_CLOSED")

        assertThat(debe(nueva)).isEqualTo(MESA_COBRO_POR_REVISAR)
        assertThat(debe(ORIGINAL)).isEqualTo("118.80")
    }

    // ── Una separación que no procedió: la cuenta nueva no nace y sus productos siguen en la original ──

    @Test
    fun `P1 rechazada la primera y con la segunda en la cola, la original no se cobra por lo que dejó la segunda`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        val refresco = separar(MESA_4.sin(POZOLE), REFRESCO)
        rechazar(separacionDe(pozole))
        assertThat(saldos.saldo(VENUE, ORIGINAL)).isInstanceOf(SaldoSinRed.EnGris::class.java)
        outbox.dismissRejected(VENUE, separacionDe(pozole)) // «Marcar resuelta», o la hoja que ya enseñó el rechazo

        // La segunda le dejó $118.80, pero el Pozole sigue ahí: debe $207.90.
        assertThat(debe(ORIGINAL)).isEqualTo(FALTA_SU_IMPORTE)
        assertThat(paraSeparar(null)).isNull() // tampoco se sabe qué productos le quedaron
        val enElPlano = saldos.cuentasSinSubir(VENUE, horaMs = 0L).associate { it.cuenta.id to it.cuenta.importeDesconocido }
        assertThat(enElPlano).containsExactly(refresco, false, ORIGINAL, true)
        assertThat(debe(refresco)).isEqualTo("39.60")
    }

    @Test
    fun `P1 separada otra vez con la cuenta al día, la que se rechazó ya no frena a la original`() = runBlocking<Unit> {
        val rechazada = separacionDe(separar(MESA_4, POZOLE))
        rechazar(rechazada)
        val pozole = separar(MESA_4, POZOLE)
        assertThat(debe(ORIGINAL)).isEqualTo("158.40") // la foto ya traía el Pozole: no espera a que alguien la resuelva

        outbox.dismissRejected(VENUE, rechazada)
        assertThat(debe(ORIGINAL)).isEqualTo("158.40")

        subio(separacionDe(pozole)) // ahora sí se fue el Pozole
        separar(MESA_4.sin(POZOLE), REFRESCO)
        assertThat(debe(ORIGINAL)).isEqualTo("118.80")
    }

    /** Un cambio que el SERVIDOR no aceptó y nadie ha marcado como resuelto: separada sin internet, la original no se podía cobrar. */
    @Test
    fun `P1 un rechazo de antes que no es un cobro no deja a la original sin importe`() = runBlocking<Unit> {
        for (tipo in listOf(SyncIntentTypes.MOVE_ORDER, SyncIntentTypes.COMP_ORDER, SyncIntentTypes.ADD_ITEMS)) rechazar(encolar(tipo, """{"orderId":"$ORIGINAL"}"""))
        val pozole = separar(MESA_4, POZOLE)
        assertThat(listOf(debe(ORIGINAL), debe(pozole))).containsExactly("158.40", "89.10").inOrder()
        assertThat(paraSeparar(null)).isEqualTo(MESA_4.sin(POZOLE)) // y otra parte también nace con su importe

        encolar(SyncIntentTypes.COMP_ORDER, """{"orderId":"$ORIGINAL"}""")
        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR) // lo que sí va a llegar, sí
    }

    /** Se separó otra vez contando con que el Pozole regresaba, y no regresó: la original se cobraría de más. */
    @Test
    fun `P1 un «Deshacer» rechazado de antes sí deja a la original esperando`() = runBlocking<Unit> {
        val pozole = separar(MESA_4, POZOLE)
        val deshacer = deshacer(pozole)
        val refresco = separar(MESA_4, REFRESCO)
        subio(separacionDe(pozole))
        rechazar(deshacer)

        assertThat(debe(ORIGINAL)).isEqualTo(CAMBIOS_SIN_SINCRONIZAR)
        assertThat(debe(refresco)).isEqualTo("39.60")
    }

    /** Lo que se cobró en una cuenta que no se pudo crear cae donde siguen sus productos; mientras no suba, la original leída no lo trae. */
    @Test
    fun `P1 con la separación rechazada, el efectivo de la nueva frena a la original hasta que sube`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        val efectivo = cobrar("localOrderId", nueva, 8_910)
        rechazar(separacionDe(nueva))
        assertThat(saldos.pendienteDeSubir(VENUE, ORIGINAL)).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)

        outbox.dismissRejected(VENUE, separacionDe(nueva)) // «Marcar resuelta» no se lleva el efectivo
        assertThat(saldos.pendienteDeSubir(VENUE, ORIGINAL)).isEqualTo(MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(saldos.pendienteDeSubir(VENUE, "otra-cuenta")).isNull()

        subio(efectivo)
        assertThat(saldos.pendienteDeSubir(VENUE, ORIGINAL)).isNull()
    }

    // ── El SERVIDOR sí la separó y se perdió la respuesta: la misma cuenta llega con su folio antes que el acuse ──

    @Test
    fun `P1 cobrada con su llave, la misma cuenta ya con folio no se cobra otra vez mientras no suba`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        val efectivo = cobrar("localOrderId", nueva, 8_910)

        val conFolio = leerConFolio(separadaCon(nueva))

        assertThat(conFolio.separadaDe).isEqualTo(SeparadaDe(ORIGINAL, "A-101", nueva))
        assertThat(efectivoYTarjeta(conFolio)).containsExactly(MESA_COBRO_SIN_SINCRONIZAR, MESA_COBRO_SIN_SINCRONIZAR)
        assertThat(saldos.fotoDelDinero(VENUE, CON_FOLIO, emptyList(), emptyList()).keys).containsExactly(efectivo)
        assertThat(saldos.estadosEnLaCola(VENUE, CON_FOLIO)).containsKey(efectivo)
        assertThat(saldos.tieneAlgoSinSubir(VENUE, CON_FOLIO)).isTrue() // «Cobrar» del plano no le pone importe
    }

    @Test
    fun `P1 sin cobrar todavía, la cuenta con folio tampoco se cobra mientras su separación siga en la cola`() = runBlocking<Unit> {
        val conFolio = leerConFolio(separadaCon(separar(MESA_4, POZOLE)))

        assertThat(efectivoYTarjeta(conFolio)).containsExactly(CAMBIOS_SIN_SINCRONIZAR, CAMBIOS_SIN_SINCRONIZAR)
    }

    @Test
    fun `P1 antes y después del acuse, la cuenta con folio cuenta ese efectivo una sola vez`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        val efectivo = cobrar("localOrderId", nueva, 8_910)
        val sello = saldos.sello()
        val conFolio = leerConFolio(separadaCon(nueva))
        suspend fun porConfirmar() = saldos.efectivoPorConfirmar(VENUE, CON_FOLIO, emptyList(), sello, conFolio).toPlainString()
        assertThat(porConfirmar()).isEqualTo("89.10")

        subio(separacionDe(nueva), ACUSE_DEL_POZOLE)
        assertThat(porConfirmar()).isEqualTo("89.10") // ahora la conocen su llave y su acuse
        subio(efectivo)
        assertThat(porConfirmar()).isEqualTo("89.10") // esa lectura salió antes de que subiera
        assertThat(saldos.pendienteDeSubir(VENUE, CON_FOLIO)).isNull()
    }

    @Test
    fun `la cuenta que separó otra terminal se cobra, aunque ésta tenga otra separación de la misma mesa en la cola`() = runBlocking<Unit> {
        separar(MESA_4, POZOLE)

        assertThat(efectivoYTarjeta(leerConFolio(separadaCon("llave-de-otra-terminal")))).containsExactly(null, null)
    }

    @Test
    fun `con un SERVIDOR que todavía no manda la llave, la cuenta con folio se cobra como hoy`() = runBlocking<Unit> {
        separar(MESA_4, POZOLE)

        for (sinLlave in listOf("null", """{"orderId":"$ORIGINAL","orderNumber":"A-101"}""", """{"orderId":"$ORIGINAL","orderNumber":"A-101","newLocalOrderId":null}""")) {
            assertThat(efectivoYTarjeta(leerConFolio(sinLlave))).containsExactly(null, null)
        }
    }

    @Test
    fun `cancelar o fusionar cualquier cuenta espera a que suba la separación, como con una mesa abierta sin red`() = runBlocking<Unit> {
        val separacion = separacionDe(separar(MESA_4, POZOLE))
        assertThat(saldos.faltaSubirAlgo(VENUE, listOf("otra-cuenta"))).isTrue()

        subio(separacion)
        assertThat(saldos.faltaSubirAlgo(VENUE, listOf("otra-cuenta"))).isFalse()
    }

    // ── La hoja: qué productos hay y si se sabe cuánto debe cada parte ──────

    @Test
    fun `de la cuenta leída salen los productos con su parte y sus combos`() = runBlocking<Unit> {
        assertThat(paraSeparar(LEIDA)).isEqualTo(MESA_4.copy(version = 7))
        assertThat(paraSeparar(null)).isNull() // sin leerla y sin separaciones no hay nada que ofrecer
    }

    @Test
    fun `P1 lo que ya se separó no se vuelve a ofrecer, aunque la cuenta leída todavía lo traiga`() = runBlocking<Unit> {
        val nueva = separar(MESA_4, POZOLE)
        assertThat(paraSeparar(LEIDA)).isEqualTo(MESA_4.sin(POZOLE))
        assertThat(paraSeparar(null)).isEqualTo(MESA_4.sin(POZOLE))

        deshacer(nueva)
        assertThat(paraSeparar(null)).isEqualTo(MESA_4)
    }

    @Test
    fun `P1 la separación subió sin avisarle a la pantalla y la lectura de antes no vuelve a ofrecer el Pozole`() = runBlocking<Unit> {
        separar(MESA_4, POZOLE) // se queda en la cola; la pantalla sigue con la cuenta que leyó, en la versión 7
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            val acuseDe = mapOf(SyncIntentTypes.SPLIT_ORDER to json(ACUSE_DEL_POZOLE).asJsonObject)
            Response.success(SyncIntentsResponse(data = secondArg<SyncIntentsRequest>().intents.map { SyncIntentAck(it.id, "ACKED", result = acuseDe[it.type]) }))
        }
        repo.updateOrderDetails(VENUE, ORIGINAL, isProvisional = false, name = null, covers = 3).getOrThrow() // esto sube toda la cola

        assertThat(paraSeparar(LEIDA)).isNull()

        val sinPozole = json(LEIDA_JSON).asJsonObject.getAsJsonArray("items").apply { remove(2) }
        assertThat(paraSeparar(leida("version" to 8, "total" to 158.40, "items" to sinPozole), sello = saldos.sello())).isEqualTo(MESA_4.sin(POZOLE).copy(version = 8))
    }

    @Test
    fun `P1 la ronda subió con otro cambio y la lectura de antes ya no sirve para separar, la de otra mesa sí`() = runBlocking<Unit> {
        pedirCafe("orderId", ORIGINAL)
        coEvery { api.syncIntents(VENUE, any()) } coAnswers {
            Response.success(SyncIntentsResponse(data = secondArg<SyncIntentsRequest>().intents.map { SyncIntentAck(it.id, "ACKED", result = json("{}").asJsonObject) }))
        }
        repo.updateOrderDetails(VENUE, "otra-cuenta", isProvisional = false, name = null, covers = 3).getOrThrow() // esto sube toda la cola

        assertThat(paraSeparar(LEIDA)).isNull() // sin el café: se cobraría de menos

        val alReleer = saldos.sello()
        repo.updateOrderDetails(VENUE, "otra-cuenta", isProvisional = false, name = null, covers = 4).getOrThrow()
        assertThat(paraSeparar(LEIDA, sello = alReleer)).isEqualTo(MESA_4.copy(version = 7))
    }

    @Test
    fun `P1 una lectura de antes de lo último que se supo de la cuenta no cuenta como leída`() = runBlocking<Unit> {
        // Una ronda dejó la cuenta en la 8, y eso sí lo sabe la sesión: la lectura 7 ya no dice qué productos hay.
        assertThat(paraSeparar(LEIDA, version = 8)).isNull()
        assertThat(paraSeparar(leida("version" to 8), version = 8)).isEqualTo(MESA_4.copy(version = 8))
    }

    @Test
    fun `no se promete un importe que no cuadra, ni con un abono, un cobro en curso o algo por subir`() = runBlocking<Unit> {
        fun tarjeta(pagado: Int, enCurso: Int) = "tarjeta" to json("""{"total":247.50,"pagado":$pagado,"enCurso":$enCurso,"restante":${247.5 - pagado}}""")
        assertThat(paraSeparar(leida(tarjeta(pagado = 0, enCurso = 0)))?.cobrable).isTrue()

        val sinPartes = Gson().fromJson(LEIDA_JSON.replace("parteCents", "parteQueNadieLee"), OrderDetail::class.java)
        val dudosas = listOf(
            leida("total" to 247.51), leida("paidAmount" to 50), leida(tarjeta(pagado = 50, enCurso = 0)), leida(tarjeta(pagado = 0, enCurso = 50)), sinPartes,
        )
        for (cuenta in dudosas) assertThat(paraSeparar(cuenta)?.cobrable).isFalse()

        encolar(SyncIntentTypes.UPDATE_DETAILS, """{"orderId":"$ORIGINAL","covers":3}""")
        assertThat(paraSeparar(LEIDA)?.cobrable).isFalse()
    }

    @Test
    fun `con algo más que separaciones en la cola tampoco se promete`() = runBlocking<Unit> {
        separar(MESA_4, POZOLE)
        cobrar("orderId", ORIGINAL, 5_000)

        assertThat(paraSeparar(LEIDA)).isEqualTo(MESA_4.sin(POZOLE).copy(cobrable = false))
    }

    @Test
    fun `sin ajustes es sin descuentos, sin cargos y con el IVA incluido`() = runBlocking<Unit> {
        val limpia = arrayOf("subtotal" to 247.50, "discountAmount" to 0, "serviceChargeAmount" to 0, "orderDiscounts" to json("[]"), "serviceCharges" to json("[]"))
        assertThat(paraSeparar(leida(*limpia))?.sinAjustes).isTrue()

        for (ajuste in listOf("discountAmount" to 10, "serviceChargeAmount" to 10, "subtotal" to 213.36, "orderDiscounts" to json("""[{"id":"d-1"}]"""))) {
            assertThat(paraSeparar(leida(*limpia, ajuste))?.sinAjustes).isFalse()
        }
    }

    // ── Dobles ──────────────────────────────────────────────────────────────

    /** Separa [seVan] de la cuenta original, que se ve como [cuenta]; regresa la llave de la cuenta nueva. */
    private suspend fun separar(cuenta: CuentaParaSeparar, vararg seVan: RenglonDeCuenta): String =
        repo.separarCuenta(VENUE, ORIGINAL, MESA, "Mesa 4", cuenta, seVan.map { it.id }.toSet()).getOrThrow().orderId

    private fun CuentaParaSeparar.sin(renglon: RenglonDeCuenta) = copy(renglones = renglones - renglon)

    /** Lo que falta por pagar o, si no se puede saber, la razón. */
    private suspend fun debe(cuenta: String): String = when (val saldo = saldos.saldo(VENUE, cuenta)) {
        is SaldoSinRed.Conocido -> saldo.porPagar.toPlainString()
        is SaldoSinRed.EnGris -> saldo.motivo
    }

    /** Con la sesión en la [version] de la cuenta que esta terminal conoce y [leida] pedida con ese [sello]. */
    private suspend fun paraSeparar(leida: OrderDetail?, version: Int = 7, sello: Long = alLeer): CuentaParaSeparar? =
        saldos.paraSeparar(VENUE, TableSession.Active(tableId = MESA, orderId = ORIGINAL, version = version), leida, sello)

    private suspend fun cobrar(llave: String, cuenta: String, centavos: Long): String =
        encolar(SyncIntentTypes.PAY_CASH, """{"$llave":"$cuenta","amountCents":$centavos,"tipCents":1000,"method":"CASH"}""")

    /** Un café de $45 que se queda en la cola, con su [valor] como lo guarda «Enviar ronda»; regresa su llave. */
    private suspend fun pedirCafe(llave: String, cuenta: String, valor: String? = "45.00"): String =
        encolar(SyncIntentTypes.ADD_ITEMS, """{"$llave":"$cuenta","items":[{"productId":"cafe","quantity":1}],"valorLocal":$valor}""")

    private suspend fun deshacer(nueva: String): String =
        encolar(SyncIntentTypes.MERGE_ORDERS, """{"orderId":"$ORIGINAL","sourceLocalOrderId":"$nueva","deshacerSeparacion":true,"porCuenta":true}""")

    private suspend fun encolar(tipo: String, payload: String): String = outbox.enqueue(VENUE, tipo, json(payload).asJsonObject)

    private suspend fun separacionDe(nueva: String): String = db.syncIntentDao().separacionesQueMencionan(VENUE, nueva).single().id

    private suspend fun subio(id: String, acuse: String? = null) = outbox.applyAck(id, SyncIntentEntity.STATUS_ACKED, null, resultJson = acuse)

    private suspend fun rechazar(id: String) = outbox.applyAck(id, SyncIntentEntity.STATUS_REJECTED, "ORDER_CANCEL_BLOCKED_BY_TERMINAL_CHARGE")

    /** De dónde salió una cuenta, como lo dice el SERVIDOR al leerla: la [llave] es la que le puso la terminal que la separó. */
    private fun separadaCon(llave: String) = """{"orderId":"$ORIGINAL","orderNumber":"A-101","newLocalOrderId":"$llave"}"""

    /** El Pozole ya separado, leído por su folio como lo leen «Cobrar mesa», «Ver cuenta» y el plano. */
    private suspend fun leerConFolio(separadaDe: String): OrderDetail {
        val cuenta = """{"id":"$CON_FOLIO","orderNumber":"A-102","version":3,"total":89.10,"payments":[],"tarjeta":{"total":89.10,"restante":89.10},"separadaDe":$separadaDe}"""
        coEvery { api.getOrder(VENUE, CON_FOLIO) } returns Response.success(OrderDetailResponse(data = Gson().fromJson(cuenta, OrderDetail::class.java)))
        return repo.getOrder(VENUE, CON_FOLIO).getOrThrow()
    }

    /** Por qué esperan «Efectivo» y «Tarjeta» en «Cobrar mesa» con la cuenta [leida]; `null` = se puede cobrar. */
    private suspend fun efectivoYTarjeta(leida: OrderDetail): List<String?> {
        val pantalla = TableCheckoutState(check = leida, pendienteSinSubir = saldos.pendienteDeSubir(VENUE, leida.id, mesa = MESA))
        return listOf(pantalla.efectivoBloqueadoPor, pantalla.cardPaymentDisabledReason)
    }

    /** La cuenta como la contesta el SERVIDOR, con esos campos cambiados. */
    private fun leida(vararg cambios: Pair<String, Any>): OrderDetail {
        val cuenta = json(LEIDA_JSON).asJsonObject
        for ((campo, valor) in cambios) cuenta.add(campo, valor as? JsonElement ?: json(valor.toString()))
        return Gson().fromJson(cuenta, OrderDetail::class.java)
    }

    private fun json(texto: String): JsonElement = JsonParser.parseString(texto)

    private companion object {
        const val VENUE = "venue-1"
        const val ORIGINAL = "cuenta-original"
        const val CON_FOLIO = "cuenta-nueva"
        const val MESA = "mesa-4"

        /** Lo que contesta el SERVIDOR al separar el Pozole: la original queda en la 8 y nace la cuenta con folio. */
        const val ACUSE_DEL_POZOLE =
            """{"orderId":"$ORIGINAL","sourceVersion":8,"createdOrderId":"$CON_FOLIO","createdOrderNumber":"A-102","createdVersion":3}"""
        const val FALTA_SU_IMPORTE = "Esta cuenta se separó sin internet y falta confirmar su importe: cóbrala cuando vuelva la conexión."

        val TACOS = RenglonDeCuenta("item-tacos", "Tacos", cantidad = 1, parteCents = 11_880)
        val REFRESCO = RenglonDeCuenta("item-refresco", "Refresco", cantidad = 1, parteCents = 3_960, combo = "combo-1")
        val POZOLE = RenglonDeCuenta("item-pozole", "Pozole", cantidad = 1, parteCents = 8_910)
        val MESA_4 = CuentaParaSeparar(listOf(TACOS, REFRESCO, POZOLE), sinAjustes = false, cobrable = true)

        const val LEIDA_JSON = """{"id":"$ORIGINAL","version":7,"subtotal":250,"discountAmount":25,"serviceChargeAmount":22.50,"total":247.50,"paidAmount":0,
            "orderDiscounts":[{"id":"d-1","name":"10 %","amount":25}],"serviceCharges":[{"id":"s-1","name":"Servicio","amount":22.50}],
            "items":[{"id":"item-tacos","productName":"Tacos","quantity":1,"parteCents":11880},
                {"id":"item-refresco","productName":"Refresco","quantity":1,"parteCents":3960,"orderPromotionId":"combo-1"},
                {"id":"item-pozole","productName":"Pozole","quantity":1,"parteCents":8910}]}"""
        val LEIDA: OrderDetail = Gson().fromJson(LEIDA_JSON, OrderDetail::class.java)
    }
}
