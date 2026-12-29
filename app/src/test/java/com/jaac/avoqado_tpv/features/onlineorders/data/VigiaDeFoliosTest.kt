package com.jaac.avoqado_tpv.features.onlineorders.data

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jaac.avoqado_tpv.core.data.local.SecureStorage
import com.jaac.avoqado_tpv.core.data.network.BackendHttpException
import com.jaac.avoqado_tpv.core.data.local.entities.CachedTimeEntryEntity
import com.jaac.avoqado_tpv.core.domain.models.ApiException
import com.jaac.avoqado_tpv.core.data.manager.LockScreenManager
import com.jaac.avoqado_tpv.core.data.manager.MaintenanceManager
import com.jaac.avoqado_tpv.core.domain.models.Result as AppResult
import com.jaac.avoqado_tpv.core.presentation.navigation.NavRoute
import com.jaac.avoqado_tpv.core.presentation.screens.avisoDeComandasSinSalir
import com.jaac.avoqado_tpv.core.presentation.screens.avisoDePagadosEnLinea
import com.jaac.avoqado_tpv.core.presentation.screens.recuadroPorPagar
import com.jaac.avoqado_tpv.core.printer.ComandaNoEmpezada
import com.jaac.avoqado_tpv.core.printer.PrinterManager
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaDeFolio
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.Folio
import com.jaac.avoqado_tpv.features.onlineorders.domain.FolioProducto
import com.jaac.avoqado_tpv.features.onlineorders.domain.Guardado
import com.jaac.avoqado_tpv.features.onlineorders.domain.PaginaDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.ResultadoYaLlego
import com.jaac.avoqado_tpv.features.onlineorders.domain.Salida
import com.jaac.avoqado_tpv.features.onlineorders.domain.SeccionDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.onlineorders.presentation.PorPagarViewModel
import com.jaac.avoqado_tpv.features.payment.data.processor.angelpay.PaymentStateHolder
import com.jaac.avoqado_tpv.features.payment.data.repository.TpvSettingsRepository
import com.jaac.avoqado_tpv.features.payment.domain.model.TpvSettings
import com.jaac.avoqado_tpv.features.permissions.presentation.override.Autorizacion
import com.jaac.avoqado_tpv.features.shift.data.repository.ShiftRepository
import com.jaac.avoqado_tpv.features.shift.domain.Shift
import com.jaac.avoqado_tpv.features.shift.domain.ShiftStatus
import com.jaac.avoqado_tpv.features.timeclock.data.colaSinPendientes
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntry
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import com.jaac.avoqado_tpv.features.timeclock.domain.repository.TimeEntryRepository
import com.jaac.avoqado_tpv.soltarMain
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.Instant
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class VigiaDeFoliosTest {

    private val folios = mockk<FoliosRepository>()
    private val shifts = mockk<ShiftRepository>()
    private val asistencia = mockk<TimeEntryRepository>()
    private val ajustes = mockk<TpvSettingsRepository>()
    private val storage = mockk<SecureStorage>()

    private var sesion = true
    private var sistemaDeTurnos = true
    private var checadaObligatoria = false
    private var turnoAbierto = true
    private var entradaRegistrada = true
    private var hora = 1_000_000L

    private fun shift(status: ShiftStatus) = Shift(
        id = "s1", venueId = "v1", staffId = "st1", staffName = "Ana", startTime = "2026-11-06T09:00:00Z", endTime = null,
        status = status, startingCash = BigDecimal.ZERO, endingCash = null, totalSales = BigDecimal.ZERO, totalTips = BigDecimal.ZERO,
        totalOrders = 0, totalCashPayments = BigDecimal.ZERO, totalCardPayments = BigDecimal.ZERO, totalVoucherPayments = BigDecimal.ZERO,
        totalOtherPayments = BigDecimal.ZERO, totalProductsSold = 0, durationMinutes = null,
    )

    private fun entrada(estado: TimeEntryStatus = TimeEntryStatus.CLOCKED_IN) = TimeEntry(
        id = "e1", staffId = "st1", staffName = "Ana", venueId = "v1", clockInTime = java.time.LocalDateTime.of(2026, 11, 6, 9, 0),
        clockOutTime = null, jobRole = null, totalHours = null, breakMinutes = 0, status = estado,
        checkInPhotoUrl = null, breaks = emptyList(),
    )

    private fun folio(id: String, falta: String = "10.00") = Folio(
        orderId = id, onlineOrderId = null, folio = "W$id", estado = "PENDING_ACCEPTANCE", nombre = "Ana", telefono = null, nota = null,
        creadoEn = null, venceEn = null, total = BigDecimal("10.00"), falta = BigDecimal(falta), estadoDePago = "PENDING",
        necesitaImprimir = false, productos = emptyList(),
    )

    private fun pagina(
        showTile: Boolean = true,
        poll: Int? = 30,
        porPagar: List<Folio> = listOf(folio("a")),
        porEntregar: List<Folio> = emptyList(),
        siguientes: Map<SeccionDeFolios, String> = emptyMap(),
        serverTime: Instant? = null,
        tarjetas: List<TarjetaPorAbrir> = emptyList(),
        comandas: List<ComandaPorImprimir> = emptyList(),
        proximaSalida: Instant? = null,
    ) = PaginaDeFolios(
        serverTime, showTile, poll, ConteoDeFolios(porPagar.size, porEntregar.size), porPagar, porEntregar, siguientes, tarjetas, comandas,
        proximaSalida = proximaSalida,
    )

    private val cabeceras = mutableListOf<Boolean>()
    /** D661 (Ruling 45): lo que el vigía mandó en `x-online-orders-card-alert` en cada sondeo. */
    private val avisos = mutableListOf<Boolean>()
    private var respuesta: suspend () -> Result<PaginaDeFolios> = { Result.success(pagina()) }
    private var primerPlano = true
    /** D661 (Ruling 68): la pantalla con la que el vigía preguntó si la caja puede anunciarse como «puedo avisar». */
    private val rutas = mutableListOf<String?>()
    private val anunciaPorDefecto: (String?) -> Boolean = { ruta -> rutas += ruta; primerPlano }
    private var timbres = 0
    /** hz:a5bfc2b4:D1: lo que el vigía le pidió a la alarma, en orden: los milisegundos que faltan o null (quitarla). */
    private val alarmas = mutableListOf<Long?>()
    private var ponerAlarma: (Long?) -> Unit = { alarmas += it }
    /** «Pedir sin caja prendida»: la marca `recuadroPorPagarVisto` del negocio en `SecureStorage`, y lo que el vigía escribió. */
    private var recuadroVisto = false
    private val marcas = mutableListOf<Boolean>()
    /** D661 (Ruling 50): el reloj monótono de la comanda (la edad de su reclamo). */
    private var monotonico = 0L
    // Sin impresora por defecto (relaxed: isPrinterAvailable = false): ninguna prueba vieja imprime ni lee pedidos.
    private val impresora = mockk<PrinterManager>(relaxed = true)

    private fun preparar() {
        every { storage.getToken() } answers { if (sesion) "tok" else null }
        every { storage.getVenueId() } answers { if (sesion) "v1" else null }
        every { storage.getStaffId() } returns "st1"
        every { storage.isShiftSystemEnabled() } answers { sistemaDeTurnos }
        every { storage.getRecuadroPorPagarVisto("v1") } answers { recuadroVisto }
        every { storage.setRecuadroPorPagarVisto("v1", any()) } answers { recuadroVisto = secondArg(); marcas += secondArg<Boolean>() }
        every { ajustes.getCurrentSettings() } answers { TpvSettings(requireClockInToLogin = checadaObligatoria) }
        coEvery { shifts.getCurrentShift("v1") } answers {
            AppResult.Success(if (turnoAbierto) shift(ShiftStatus.OPEN) else null)
        }
        coEvery { shifts.getCachedOpenShift("v1") } returns null
        coEvery { asistencia.findActiveEntryForStaff("v1", "st1") } answers {
            kotlin.Result.success(if (entradaRegistrada) entrada() else null)
        }
        coEvery { folios.listar("v1", any(), any()) } coAnswers {
            cabeceras += secondArg<Boolean>()
            avisos += thirdArg<Boolean>()
            respuesta()
        }
    }

    private fun nuevoVigia(anuncia: (String?) -> Boolean = anunciaPorDefecto) = VigiaDeFolios(
        folios, shifts, asistencia, ajustes, storage, { hora }, { timbres++ }, { ponerAlarma(it) }, anuncia,
        ComandaDeApoyo(folios, impresora, EmptyCoroutineContext) { monotonico },
        cola = mockk(), // sin `prepararA` ni se consulta (ver CobradoSinRedAvisaRoomTest)
        checadas = colaSinPendientes(mockk {
            coEvery { leer("v1", "st1") } answers { checadaGuardada?.let { CachedTimeEntryEntity("v1", "st1", "t1", it, null, hora) } }
            coEvery { guardar(any()) } answers { checadaGuardada = firstArg<CachedTimeEntryEntity>().status }
            coEvery { borrar("v1", "st1") } answers { checadaGuardada = null }
        }) { hora },
    )

    private var checadaGuardada: String? = null

    /** El vigía con el scope de la prueba; se cancela al final (memoria de la TPV, líneas 33-34). */
    private suspend fun kotlinx.coroutines.test.TestScope.conVigia(
        anuncia: (String?) -> Boolean = anunciaPorDefecto,
        bloque: suspend (VigiaDeFolios) -> Unit,
    ) {
        preparar()
        val job = SupervisorJob()
        val scope = CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler) + job)
        val vigia = nuevoVigia(anuncia)
        try {
            vigia.iniciar(scope)
            bloque(vigia)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `con una sesion guardada consulta sin que nadie llame a onLoginSuccess`() = runTest {
        conVigia { vigia ->
            coVerify(exactly = 1) { folios.listar("v1", any(), any()) }
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a")
            assertThat(vigia.estado.value.counts.porPagar).isEqualTo(1)
            assertThat(vigia.estado.value.sinConexion).isFalse()
        }
    }

    @Test
    fun `sin sesion no consulta`() = runTest {
        sesion = false
        conVigia { vigia ->
            advanceTimeBy(60_000)
            coVerify(exactly = 0) { folios.listar(any(), any(), any()) }
            assertThat(vigia.estado.value.porPagar).isEmpty()
        }
    }

    @Test
    fun `manda la cabecera solo con turno abierto y entrada registrada`() = runTest {
        checadaObligatoria = true

        conVigia { vigia ->
            assertThat(cabeceras.last()).isTrue()

            turnoAbierto = false
            vigia.sondearYa()
            assertThat(cabeceras.last()).isFalse()

            turnoAbierto = true
            entradaRegistrada = false
            vigia.sondearYa()
            assertThat(cabeceras.last()).isFalse()

            entradaRegistrada = true
            vigia.sondearYa()
            assertThat(cabeceras.last()).isTrue()
        }
    }

    @Test
    fun `con el sistema de turnos apagado o la checada no obligatoria manda la cabecera igual que Cobrar se habilita`() = runTest {
        // sin turno, pero el sistema de turnos apagado: «Cobrar» se habilita, así que la cabecera va
        sistemaDeTurnos = false
        turnoAbierto = false
        conVigia { vigia ->
            assertThat(cabeceras.last()).isTrue()
            // con turnos prendidos y sin turno: no
            sistemaDeTurnos = true
            vigia.sondearYa()
            assertThat(cabeceras.last()).isFalse()
        }
    }

    @Test
    fun `sin entrada registrada pero con la checada no obligatoria la cabecera va`() = runTest {
        checadaObligatoria = false
        entradaRegistrada = false
        conVigia {
            assertThat(cabeceras.last()).isTrue()
            // ni siquiera pregunta por la entrada si no es obligatoria
            coVerify(exactly = 0) { asistencia.findActiveEntryForStaff(any(), any()) }
        }
    }

    @Test
    fun `cerrar la caja en el repositorio sin volver al inicio quita la cabecera en la vuelta siguiente`() = runTest {
        conVigia { vigia ->
            assertThat(cabeceras.last()).isTrue()

            // la caja se cierra en el repositorio; ninguna pantalla se entera
            coEvery { shifts.getCurrentShift("v1") } returns AppResult.Success(shift(ShiftStatus.CLOSED))
            advanceTimeBy(30_001)

            assertThat(cabeceras.last()).isFalse()
            assertThat(vigia.estado.value.porPagar).isNotEmpty() // la lista sigue; solo deja de latir
        }
    }

    @Test
    fun `con showTile false espera 600 s`() = runTest {
        respuesta = { Result.success(pagina(showTile = false, poll = 600)) }
        conVigia { vigia ->
            assertThat(vigia.estado.value.showTile).isFalse()
            advanceTimeBy(599_000)
            coVerify(exactly = 1) { folios.listar("v1", any(), any()) }
            advanceTimeBy(2_000)
            coVerify(exactly = 2) { folios.listar("v1", any(), any()) }
        }
    }

    @Test
    fun `con el recuadro prendido espera 30 s`() = runTest {
        conVigia {
            advanceTimeBy(29_000)
            coVerify(exactly = 1) { folios.listar("v1", any(), any()) }
            advanceTimeBy(2_000)
            coVerify(exactly = 2) { folios.listar("v1", any(), any()) }
        }
    }

    @Test
    fun `sin red conserva la ultima lista y marca sinConexion`() = runTest {
        conVigia { vigia ->
            hora = 5_000_000L
            respuesta = { Result.failure(IOException("sin red")) }
            vigia.sondearYa()

            val e = vigia.estado.value
            assertThat(e.sinConexion).isTrue()
            assertThat(e.porPagar.map { it.orderId }).containsExactly("a")
            assertThat(e.showTile).isTrue()
            assertThat(e.actualizadoEnMs).isEqualTo(1_000_000L) // de cuándo es la lista, para «(de hace N min)»

            respuesta = { Result.success(pagina(porPagar = listOf(folio("b")))) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.sinConexion).isFalse()
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("b")
        }
    }

    @Test
    fun `cargarMas agrega la pagina siguiente sin repetir y guarda el cursor nuevo`() = runTest {
        respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c1"))) }
        conVigia { vigia ->
            val cursor = slot<String>()
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, capture(cursor)) } returns Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(folio("x"), folio("y")), siguientes = emptyMap()),
            )

            vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)

            assertThat(cursor.captured).isEqualTo("c1")
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x", "y").inOrder()
            assertThat(vigia.estado.value.nextCursors).isEmpty()
        }
    }

    @Test
    fun `al cerrar la sesion la lista se vacia`() = runTest {
        conVigia { vigia ->
            assertThat(vigia.estado.value.porPagar).isNotEmpty()
            sesion = false
            vigia.sondearYa()
            assertThat(vigia.estado.value.porPagar).isEmpty()
            assertThat(vigia.estado.value.showTile).isFalse()
        }
    }

    @Test
    fun `lo cargado con cargarMas sigue tras la vuelta y si cambia la pagina 1 se relee con su cursor nuevo`() = runTest {
        respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c1"))) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1") } returns Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(folio("y")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c2")),
            )
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)).isTrue()
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x", "y").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_ENTREGAR]).isEqualTo("c2")

            // otra vuelta con la MISMA página 1: las extras y su cursor siguen
            vigia.sondearYa()
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x", "y").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_ENTREGAR]).isEqualTo("c2")

            // la página 1 cambia (sale x, entra z): la página extra se relee desde el cursor nuevo; ya no regresa a la página 1
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c9") } returns Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(folio("w")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c3")),
            )
            respuesta = { Result.success(pagina(porEntregar = listOf(folio("z")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c9"))) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("z", "w").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_ENTREGAR]).isEqualTo("c3")
        }
    }

    @Test
    fun `un folio que pasa de una seccion a otra nunca aparece en las dos`() = runTest {
        respuesta = { Result.success(pagina(porPagar = listOf(folio("a")), siguientes = mapOf(SeccionDeFolios.POR_PAGAR to "c1"))) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(pagina(porPagar = listOf(folio("b"))))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            // b se cobró: ahora está en la página 1 de «por entregar»; la página 1 de «por pagar» no cambió
            respuesta = { Result.success(pagina(porPagar = listOf(folio("a")), porEntregar = listOf(folio("b")), siguientes = mapOf(SeccionDeFolios.POR_PAGAR to "c1"))) }
            vigia.sondearYa()

            val e = vigia.estado.value
            assertThat((e.porPagar + e.porEntregar).map { it.orderId }).containsExactly("a", "b")
        }
    }

    @Test
    fun `un 4xx deja la lista pero la marca desactualizada y la siguiente buena lo quita`() = runTest {
        conVigia { vigia ->
            respuesta = { Result.failure(com.jaac.avoqado_tpv.core.data.network.BackendHttpException(403, "sin permiso")) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.desactualizado).isTrue()
            assertThat(vigia.estado.value.sinConexion).isFalse()
            assertThat(vigia.estado.value.porPagar).isNotEmpty()

            respuesta = { Result.success(pagina()) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.desactualizado).isFalse()
        }
    }

    @Test
    fun `si cargarMas falla lo dice y el siguiente intento lo limpia`() = runTest {
        respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c1"))) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1") } returns Result.failure(IOException("sin red"))
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)).isFalse()
            assertThat(vigia.estado.value.errorAlCargarMas).isTrue()
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x")

            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1") } returns Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(folio("y"))))
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)).isTrue()
            assertThat(vigia.estado.value.errorAlCargarMas).isFalse()
        }
    }

    @Test
    fun `un folio de las extras que se cobra sale en la relectura aunque la pagina 1 sea igual`() = runTest {
        // hay 2 por pagar en el servidor; la página 1 sólo trae a «a»
        respuesta = {
            Result.success(
                pagina(porPagar = listOf(folio("a")), siguientes = mapOf(SeccionDeFolios.POR_PAGAR to "c1"))
                    .copy(conteo = ConteoDeFolios(porPagar = 2, porEntregar = 0)),
            )
        }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(pagina(porPagar = listOf(folio("b"))))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b")

            // b se cobró: la página 1 es idéntica, pero ya sólo hay 1 por pagar (y 1 por entregar, fuera de la página).
            // La relectura de la página extra ya no lo trae (y no hay más).
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(pagina(porPagar = emptyList()))
            respuesta = {
                Result.success(
                    pagina(porPagar = listOf(folio("a")), siguientes = mapOf(SeccionDeFolios.POR_PAGAR to "c1"))
                        .copy(conteo = ConteoDeFolios(porPagar = 1, porEntregar = 1)),
                )
            }
            vigia.sondearYa()

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a")
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isNull() // la página 2 ya está leída y no hay más
            assertThat(vigia.estado.value.counts.porPagar).isEqualTo(1)
        }
    }

    @Test
    fun `cargarMas con pagina vacia y sin cursor no vuelve a pedir la pagina 2`() = runTest {
        respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c1"))) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1") } returns Result.success(pagina(porPagar = emptyList(), porEntregar = emptyList()))
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)).isTrue()
            assertThat(vigia.estado.value.nextCursors).isEmpty()

            vigia.sondearYa() // misma página 1: sigue sin cursor
            assertThat(vigia.estado.value.nextCursors).isEmpty()
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // R79 #6: en cada sondeo se RELEEN las páginas extra que la cajera cargó (las lecciones del panel: R82 #4, R85 #3, Dc1-m1)
    // ═══════════════════════════════════════════════════════════════════════════

    private fun conCursor(porPagar: List<Folio>, cursor: String?, conteo: Int = porPagar.size) =
        pagina(porPagar = porPagar, siguientes = cursor?.let { mapOf(SeccionDeFolios.POR_PAGAR to it) } ?: emptyMap())
            .copy(conteo = ConteoDeFolios(porPagar = conteo, porEntregar = 0))

    @Test
    fun `R79 cada sondeo relee las paginas extra que se cargaron y ninguna mas`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 3)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            // otra caja abonó a «b» (está en la página 2): la página 1 no cambia, pero la relectura lo trae
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns
                Result.success(conCursor(listOf(folio("b", falta = "4.00")), "c2"))
            vigia.sondearYa()

            coVerify(exactly = 2) { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } // la que cargó + la relectura
            coVerify(exactly = 0) { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } // nunca más de lo que cargó
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b").inOrder()
            assertThat(vigia.estado.value.porPagar.last().falta).isEqualTo(BigDecimal("4.00"))
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isEqualTo("c2")
        }
    }

    @Test
    fun `R79 una relectura lenta y un sondeo nuevo - se aplica, no se descarta, y nunca corren dos`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 2)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            val compuertas = listOf(kotlinx.coroutines.CompletableDeferred<Unit>(), kotlinx.coroutines.CompletableDeferred<Unit>())
            var relecturas = 0
            var enVuelo = 0
            var maximo = 0
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } coAnswers {
                val n = relecturas++
                enVuelo++; maximo = maxOf(maximo, enVuelo)
                compuertas[n].await()
                enVuelo--
                Result.success(conCursor(listOf(folio("b", falta = if (n == 0) "7.00" else "3.00")), null))
            }

            vigia.sondearYa() // arranca la relectura 1 y se queda esperando
            respuesta = { Result.success(conCursor(listOf(folio("a"), folio("c")), "c1", conteo = 3)) }
            vigia.sondearYa() // sondeo con la relectura en vuelo: la página 1 sí se aplica…
            vigia.sondearYa() // …y dos sondeos dejan UNA relectura pendiente, no dos
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "c", "b").inOrder()
            assertThat(relecturas).isEqualTo(1)

            compuertas[0].complete(Unit) // la lenta termina: se aplica (no se descarta) y arranca la pendiente
            assertThat(vigia.estado.value.porPagar.last().falta).isEqualTo(BigDecimal("7.00"))
            assertThat(relecturas).isEqualTo(2)

            compuertas[1].complete(Unit)
            assertThat(vigia.estado.value.porPagar.last().falta).isEqualTo(BigDecimal("3.00"))
            assertThat(relecturas).isEqualTo(2)
            assertThat(maximo).isEqualTo(1)
        }
    }

    @Test
    fun `R79 la relectura se aplica pagina por pagina`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 3)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("d")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b", "d").inOrder()

            val compuerta = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns
                Result.success(conCursor(listOf(folio("b", falta = "4.00")), "c2"))
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } coAnswers {
                compuerta.await(); Result.success(conCursor(listOf(folio("d", falta = "6.00")), null))
            }
            vigia.sondearYa()

            // la página 2 ya llegó y se ve; la 3 sigue en camino
            val enCamino = vigia.estado.value.porPagar.associate { it.orderId to it.falta }
            assertThat(enCamino["b"]).isEqualTo(BigDecimal("4.00"))
            assertThat(enCamino["d"]).isEqualTo(BigDecimal("10.00"))

            compuerta.complete(Unit)
            assertThat(vigia.estado.value.porPagar.associate { it.orderId to it.falta }["d"]).isEqualTo(BigDecimal("6.00"))
        }
    }

    @Test
    fun `R79 un folio que cambio de pagina sale una sola vez`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 4)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b"), folio("c")), "c2"))
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("d")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            // las páginas se recorrieron: «b» subió a la página 1 y «c» aparece en dos páginas extra
            respuesta = { Result.success(conCursor(listOf(folio("a"), folio("b")), "c1", conteo = 4)) }
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b"), folio("c")), "c2"))
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("c"), folio("d")), null))
            vigia.sondearYa()

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b", "c", "d").inOrder()
        }
    }

    @Test
    fun `R79 un sondeo sin cursor suelta todas las paginas extra`() = runTest {
        respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c1"))) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_ENTREGAR, "c1") } returns Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(folio("y").copy(estado = "ACCEPTED")), siguientes = mapOf(SeccionDeFolios.POR_ENTREGAR to "c2")),
            )
            vigia.cargarMas(SeccionDeFolios.POR_ENTREGAR)
            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x", "y")

            // otra caja entregó «y»: la página 1 (la misma) ya no trae cursor ⇒ no hay camino a las extras y se sueltan
            respuesta = { Result.success(pagina(porEntregar = listOf(folio("x")))) }
            vigia.sondearYa()

            assertThat(vigia.estado.value.porEntregar.map { it.orderId }).containsExactly("x")
            assertThat(vigia.estado.value.nextCursors).isEmpty()
            coVerify(exactly = 1) { folios.cargarMas(any(), any(), any()) } // sólo la que cargó la cajera
        }
    }

    @Test
    fun `R79 la relectura suelta las paginas que ya no alcanza`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 3)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("d")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            // se cobró lo de la página 3: la página 2 ya no tiene siguiente
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), null))
            respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 2)) }
            vigia.sondearYa()

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isNull()
            coVerify(exactly = 1) { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } // sólo la de la cajera
        }
    }

    @Test
    fun `R79 el conteo de cada seccion sale del servidor y no del largo de la lista`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 9)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns
                Result.success(conCursor(listOf(folio("a"), folio("b")), "c2", conteo = 2))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)
            vigia.sondearYa()

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b").inOrder()
            assertThat(vigia.estado.value.counts.porPagar).isEqualTo(9)
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // R92 (revisión de P5): M1, M3 y M4
    // ═══════════════════════════════════════════════════════════════════════════

    @Test
    fun `R92 M1 una relectura vieja no suelta la pagina que la cajera agrego mientras tanto`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 3)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            // La relectura de la página 2 sale antes de que existiera un folio más nuevo: contestará «no hay más».
            val compuerta = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } coAnswers {
                compuerta.await(); Result.success(conCursor(listOf(folio("b")), null))
            }
            vigia.sondearYa()
            // Mientras tanto la cajera toca «Cargar más» y llega la página 3 (con más detrás).
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("d")), "c3"))
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_PAGAR)).isTrue()

            compuerta.complete(Unit)

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b", "d").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isEqualTo("c3")
        }
    }

    @Test
    fun `R92 M3 al salir de la pantalla se sueltan las paginas extra y ya no se releen`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 2)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            vigia.soltarExtras(vigia.abrirLista())
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a")
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isEqualTo("c1")
            assertThat(vigia.estado.value.counts.porPagar).isEqualTo(2) // el recuadro sigue con el número del servidor

            vigia.sondearYa() // la página 1 sigue para el recuadro, pero ya no se relee nada
            coVerify(exactly = 1) { folios.cargarMas(any(), any(), any()) }
            coVerify(exactly = 2) { folios.listar("v1", any(), any()) }
        }
    }

    @Test
    fun `R92 M4 una relectura que falla sin red deja las paginas extra como estaban`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 3)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.failure(IOException("sin red"))
            vigia.sondearYa()

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isEqualTo("c2")
            assertThat(vigia.estado.value.errorAlCargarMas).isFalse() // la relectura no es un «Cargar más» de la cajera
        }
    }

    @Test
    fun `R92 M4 Cargar mas durante una relectura no pierde ni repite nada`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 4)) }
        conVigia { vigia ->
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), "c2"))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            val compuerta = kotlinx.coroutines.CompletableDeferred<Unit>()
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } coAnswers {
                compuerta.await(); Result.success(conCursor(listOf(folio("b"), folio("d")), "c2")) // «d» se recorrió a la página 2
            }
            vigia.sondearYa()
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c2") } returns Result.success(conCursor(listOf(folio("d"), folio("e")), "c3"))
            assertThat(vigia.cargarMas(SeccionDeFolios.POR_PAGAR)).isTrue()
            compuerta.complete(Unit)

            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b", "d", "e").inOrder()
            assertThat(vigia.estado.value.nextCursors[SeccionDeFolios.POR_PAGAR]).isEqualTo("c3")
        }
    }

    @Test
    fun `R97 la lista vieja que se cierra despues de abrir otra no suelta lo que cargo la nueva`() = runTest {
        respuesta = { Result.success(conCursor(listOf(folio("a")), "c1", conteo = 2)) }
        conVigia { vigia ->
            val vieja = vigia.abrirLista()
            val nueva = vigia.abrirLista() // la pantalla nueva nace antes de que la vieja se limpie
            coEvery { folios.cargarMas("v1", SeccionDeFolios.POR_PAGAR, "c1") } returns Result.success(conCursor(listOf(folio("b")), null))
            vigia.cargarMas(SeccionDeFolios.POR_PAGAR)

            vigia.soltarExtras(vieja)
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a", "b").inOrder()

            vigia.soltarExtras(nueva)
            assertThat(vigia.estado.value.porPagar.map { it.orderId }).containsExactly("a")
        }
    }

    // ═══════════════════════════════════════════════════════════════════════════
    // D661 (Task 12): pagados con tarjeta en línea en «No, entran solos». La terminal suena mientras haya uno por abrir, abrirlo lo
    // cobra el SERVIDOR (nunca el lector de esta terminal) y la comanda sale de una lectura fresca, aquí en el vigía.
    // ═══════════════════════════════════════════════════════════════════════════

    private fun tarjeta(id: String, cobrando: Boolean = false) =
        TarjetaPorAbrir(id, "W$id", "Ana", BigDecimal("250.50"), Instant.parse("2026-11-20T18:00:00Z"), cobrando)

    private val latte = FolioProducto("Latte", 1, null, emptyList())

    /** Un pedido cobrado en línea con su comanda pendiente, como lo trae «Por entregar» o la lectura de UN pedido. */
    private fun cobrado(id: String, estado: String = "ACCEPTED", productos: List<FolioProducto> = listOf(latte)) =
        folio(id, falta = "0.00").copy(estado = estado, estadoDePago = "PAID", necesitaImprimir = true, productos = productos)

    private fun conImpresora() {
        every { impresora.isPrinterAvailable() } returns true
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(Unit)
    }

    @Test
    fun `suena cada 4 s mientras haya pagados por abrir`() = runTest {
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            advanceTimeBy(4_001)
            assertThat(timbres).isEqualTo(1)
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(3)

            // Otra caja lo está cobrando: ya no suena aquí.
            respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1", cobrando = true)))) }
            vigia.sondearYa()
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(3)

            // Llega otro: vuelve a sonar cada 4 s.
            respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1", cobrando = true), tarjeta("t2")))) }
            vigia.sondearYa()
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(5)

            // Ya se abrieron: deja de sonar.
            respuesta = { Result.success(pagina(porPagar = emptyList())) }
            vigia.sondearYa()
            advanceTimeBy(12_000)
            assertThat(timbres).isEqualTo(5)
        }
    }

    @Test
    fun `una copia vieja no suena`() = runTest {
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            advanceTimeBy(4_001)
            assertThat(timbres).isEqualTo(1)

            // Sin red: la lista se queda (la pantalla la enseña) pero ya no suena: pudo abrirse en otra caja.
            respuesta = { Result.failure(IOException("sin red")) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.tarjetasPorAbrir.map { it.orderId }).containsExactly("t1")
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(1)

            // Vuelve la red: una lectura en vivo, suena.
            respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
            vigia.sondearYa()
            advanceTimeBy(4_000)
            assertThat(timbres).isEqualTo(2)

            // Un 4xx es respuesta, pero la lista ya no es fiable: no suena.
            respuesta = { Result.failure(BackendHttpException(403, "sin permiso")) }
            vigia.sondearYa()
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(2)

            // Una lectura que se queda colgada (o la terminal que se durmió): la copia envejece más de 90 s y deja de sonar.
            respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
            vigia.sondearYa()
            advanceTimeBy(4_000)
            assertThat(timbres).isEqualTo(3)
            val colgada = CompletableDeferred<Result<PaginaDeFolios>>()
            respuesta = { colgada.await() }
            vigia.sondearYa()
            hora += 91_000
            advanceTimeBy(8_000)
            assertThat(timbres).isEqualTo(3)
        }
    }

    @Test
    fun `un folio pagado en caja no suena`() = runTest {
        // Un folio de la tienda pagado EN CAJA está en «Por entregar», nunca en «tarjetasPorAbrir»: no suena.
        respuesta = { Result.success(pagina(porPagar = listOf(folio("p")), porEntregar = listOf(cobrado("e")))) }
        conVigia {
            advanceTimeBy(60_001)
            assertThat(timbres).isEqualTo(0)
        }
    }

    @Test
    fun `el recuadro sigue visible y el sondeo rapido mientras haya tarjetas por abrir aunque la tienda cambie de modo o se apague`() = runTest {
        // La tienda se apagó (o pasó a «Sí, alguien del personal lo acepta»): el SERVIDOR ya no pide el recuadro ni el sondeo rápido,
        // pero queda un pagado en línea por abrir: el recuadro sigue y la terminal sigue preguntando cada 30 s.
        respuesta = { Result.success(pagina(showTile = false, poll = 600, porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            assertThat(recuadroPorPagar(vigia.estado.value, canOperate = true, motivoSinEntrada = null, motivoSinTurno = null, ahoraMs = hora))
                .isNotNull()
            advanceTimeBy(29_000)
            coVerify(exactly = 1) { folios.listar("v1", any(), any()) }
            advanceTimeBy(2_000)
            coVerify(exactly = 2) { folios.listar("v1", any(), any()) }

            // Ya se abrió: vuelven el recuadro apagado y la espera larga.
            respuesta = { Result.success(pagina(showTile = false, poll = 600, porPagar = emptyList())) }
            vigia.sondearYa()
            assertThat(recuadroPorPagar(vigia.estado.value, canOperate = true, motivoSinEntrada = null, motivoSinTurno = null, ahoraMs = hora))
                .isNull()
            advanceTimeBy(599_000)
            coVerify(exactly = 3) { folios.listar("v1", any(), any()) }
            advanceTimeBy(2_000)
            coVerify(exactly = 4) { folios.listar("v1", any(), any()) }
        }
    }

    @Test
    fun `Ruling 45 la cabecera de aviso de tarjetas sale solo en el sondeo del vigia y solo con la app al frente`() = runTest {
        conVigia { vigia ->
            assertThat(avisos.last()).isTrue()

            // La app se fue al fondo: sigue leyendo, pero ya no dice que puede avisar.
            primerPlano = false
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            assertThat(cabeceras.last()).isTrue() // el latido de «Por pagar» no cambia

            primerPlano = true
            vigia.sondearYa()
            assertThat(avisos.last()).isTrue()
            // (Paginar nunca la manda: «Cargar más» no tiene esa cabecera; lo prueba FoliosRepositoryTest.)
        }
    }

    // El cuerpo va en una función de nombre corto: con el nombre completo, la clase que Kotlin genera para la corrutina de `runTest`
    // pasa de 255 bytes y el compilador no la puede escribir («error while writing …$1.class»).
    @Test
    fun `un pedido de tarjeta cobrado con needsPrint imprime su comanda de apoyo una vez desde una lectura fresca del pedido completo, aunque se haya perdido la respuesta de abrir, tras reconectar o reiniciar, con paginacion o despues del cierre del dia`() =
        comandaUnaVezDeUnaLecturaFresca()

    private fun comandaUnaVezDeUnaLecturaFresca() = runTest {
        conImpresora()
        // «x»: el cierre del día ya lo pasó a COMPLETED (o quedó fuera de la página 1): no está en «Por entregar»; se lee por su camino.
        // «y»: está en la página 1 de «Por entregar»: sus renglones salen de esa fila de la MISMA lectura.
        val impresas = mutableSetOf<String>()
        fun lectura() = pagina(
            porPagar = emptyList(),
            porEntregar = listOf(cobrado("y").copy(necesitaImprimir = "y" !in impresas)),
            comandas = listOf(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("y", "Wy")).filter { it.orderId !in impresas },
        )
        coEvery { folios.leerPedido("v1", "x") } answers {
            Result.success(cobrado("x", estado = "COMPLETED").copy(necesitaImprimir = "x" !in impresas))
        }
        coEvery { folios.reclamarImpresion("v1", any()) } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", any()) } coAnswers {
            impresas += secondArg<String>()
            Result.success(true)
        }

        // 1) Se perdió la respuesta de «abrir» y la terminal se quedó sin red: no se lee ni se imprime nada. La app se reinicia.
        respuesta = { Result.failure(IOException("sin red")) }
        conVigia {
            advanceTimeBy(31_000)
            coVerify(exactly = 0) { folios.leerPedido(any(), any()) }
            verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        }

        // 2) La app nueva (sin nada en memoria) ya tiene red: la lectura fresca trae lo que falta y cada comanda sale una vez.
        respuesta = { Result.success(lectura()) }
        conVigia { vigia ->
            verify(exactly = 1) { impresora.printKitchenTicket("Wx", any(), any(), any(), any(), any(), true, any(), any()) }
            verify(exactly = 1) { impresora.printKitchenTicket("Wy", any(), any(), any(), any(), any(), true, any(), any()) }
            coVerify(exactly = 1) { folios.leerPedido("v1", "x") }
            coVerify(exactly = 0) { folios.leerPedido("v1", "y") }
            assertThat(impresas).containsExactly("x", "y")

            // 3) Las lecturas siguientes ya no las piden: ninguna sale dos veces.
            vigia.sondearYa()
            advanceTimeBy(61_000)
            verify(exactly = 2) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { folios.leerPedido("v1", "x") }
        }
    }

    @Test
    fun `sin impresora no se lee ningun pedido para su comanda`() = runTest {
        // Un modelo sin impresora (relaxed: isPrinterAvailable = false) no lee nada para imprimir.
        coEvery { folios.leerPedido(any(), any()) } returns Result.success(cobrado("x"))
        coEvery { folios.reclamarImpresion(any(), any()) } returns Result.success(ReclamoDeComanda(true))
        respuesta = { Result.success(pagina(porPagar = emptyList(), comandas = listOf(ComandaPorImprimir("x", "Wx")))) }
        conVigia {
            advanceTimeBy(61_000)
            coVerify(exactly = 0) { folios.leerPedido(any(), any()) }
            coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
        }
    }

    @Test
    fun `una comanda atorada no lanza otras detras - un papel a la vez y las demas salen cuando la impresora se suelta`() = runTest {
        conImpresora()
        val impresas = mutableSetOf<String>()
        respuesta = {
            Result.success(
                pagina(
                    porPagar = emptyList(),
                    porEntregar = listOf(cobrado("x"), cobrado("y"), cobrado("z")),
                    comandas = listOf(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("y", "Wy"), ComandaPorImprimir("z", "Wz"))
                        .filter { it.orderId !in impresas },
                ),
            )
        }
        // La comanda de «x» no termina hasta que la impresora se suelta; lo ya impreso el SERVIDOR ya no lo concede.
        val suelta = CompletableDeferred<Unit>()
        coEvery { folios.reclamarImpresion("v1", any()) } coAnswers {
            val id = secondArg<String>()
            if (id == "x") suelta.await()
            Result.success(ReclamoDeComanda(id !in impresas))
        }
        coEvery { folios.confirmarImpresion("v1", any()) } coAnswers {
            impresas += secondArg<String>()
            Result.success(true)
        }
        conVigia {
            // Un minuto (y dos sondeos) después sigue UN solo papel en curso: ni «y» ni «z» se reclamaron detrás de él.
            advanceTimeBy(61_000)
            coVerify(exactly = 1) { folios.reclamarImpresion("v1", "x") }
            coVerify(exactly = 0) { folios.reclamarImpresion("v1", "y") }
            coVerify(exactly = 0) { folios.reclamarImpresion("v1", "z") }

            // La impresora se suelta: «x» sale y la vuelta sigue con «y» y «z», una vez cada una.
            suelta.complete(Unit)
            advanceTimeBy(1_000)
            assertThat(impresas).containsExactly("x", "y", "z")
            verify(exactly = 3) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun `una lista que llega mientras se imprime no se pierde`() = runTest {
        conImpresora()
        var comandas = listOf(ComandaPorImprimir("x", "Wx"))
        val impresas = mutableSetOf<String>()
        respuesta = {
            Result.success(
                pagina(
                    porPagar = emptyList(),
                    porEntregar = listOf(cobrado("x"), cobrado("z")),
                    comandas = comandas.filter { it.orderId !in impresas },
                ),
            )
        }
        // El papel de «x» tarda 25 s (otra caja lo tenía); la segunda vez contesta al momento.
        var primera = true
        coEvery { folios.reclamarImpresion("v1", "x") } coAnswers {
            if (primera) {
                primera = false
                delay(25_000)
            }
            Result.success(ReclamoDeComanda(false))
        }
        coEvery { folios.reclamarImpresion("v1", "z") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "z") } coAnswers {
            impresas += "z"
            Result.success(true)
        }
        conVigia { vigia ->
            // A los 5 s, con la vuelta de «x» viva, llega una lectura que ya trae «z».
            advanceTimeBy(5_000)
            comandas = listOf(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("z", "Wz"))
            vigia.sondearYa()
            verify(exactly = 0) { impresora.printKitchenTicket("Wz", any(), any(), any(), any(), any(), any(), any(), any()) }

            // Un papel a la vez: mientras «x» siga, «z» espera…
            advanceTimeBy(16_000)
            verify(exactly = 0) { impresora.printKitchenTicket("Wz", any(), any(), any(), any(), any(), any(), any(), any()) }
            // …y sale en cuanto «x» suelta la impresora, de la lista que llegó mientras tanto (antes del siguiente sondeo, a los 35 s).
            advanceTimeBy(5_000)
            verify(exactly = 1) { impresora.printKitchenTicket("Wz", any(), any(), any(), any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun `un pedido cuya lectura falla o llega sin renglones descansa 3 min`() = runTest {
        conImpresora()
        respuesta = {
            Result.success(pagina(porPagar = emptyList(), comandas = listOf(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("w", "Ww"))))
        }
        coEvery { folios.leerPedido("v1", "x") } returns Result.failure(IOException("sin red"))
        coEvery { folios.leerPedido("v1", "w") } returns Result.success(cobrado("w", productos = emptyList()))
        conVigia {
            coVerify(exactly = 1) { folios.leerPedido("v1", "x") }
            coVerify(exactly = 1) { folios.leerPedido("v1", "w") }

            // Durante 3 min no se vuelven a leer en cada sondeo (cada 30 s).
            hora += 150_000
            advanceTimeBy(150_000)
            coVerify(exactly = 1) { folios.leerPedido("v1", "x") }
            coVerify(exactly = 1) { folios.leerPedido("v1", "w") }

            hora += 60_000
            advanceTimeBy(60_000)
            coVerify(exactly = 2) { folios.leerPedido("v1", "x") }
            coVerify(exactly = 2) { folios.leerPedido("v1", "w") }
            verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun `Ruling 50 una comanda cuyo reclamo ya tiene 75 s al soltarse la impresora no sale y el siguiente sondeo la reclama otra vez - una mas joven sale como hoy`() = runTest {
        conImpresora()
        // La impresora queda libre `espera` ms después del reclamo y, ya libre, pregunta si todavía toca (como el PrinterManager real).
        var espera = 80_000L
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            monotonico += espera
            if (arg<(() -> Boolean)?>(8)?.invoke() == false) Result.failure(ComandaNoEmpezada()) else Result.success(Unit)
        }
        val impresas = mutableSetOf<String>()
        var comandas = listOf(ComandaPorImprimir("v", "Wv"))
        respuesta = {
            Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("v"), cobrado("j")), comandas = comandas.filter { it.orderId !in impresas }),
            )
        }
        coEvery { folios.reclamarImpresion("v1", any()) } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", any()) } coAnswers {
            impresas += secondArg<String>()
            Result.success(true)
        }
        conVigia { vigia ->
            // Esperó 80 s a la impresora: no sale, no se confirma y no descansa.
            coVerify(exactly = 1) { folios.reclamarImpresion("v1", "v") }
            coVerify(exactly = 0) { folios.confirmarImpresion(any(), any()) }

            // El siguiente sondeo la reclama otra vez y, con la impresora libre, sale una vez.
            espera = 0
            vigia.sondearYa()
            coVerify(exactly = 2) { folios.reclamarImpresion("v1", "v") }
            coVerify(exactly = 1) { folios.confirmarImpresion("v1", "v") }

            // Una que esperó menos de 75 s sale como hoy, al primer intento.
            espera = 74_999
            comandas = listOf(ComandaPorImprimir("j", "Wj"))
            vigia.sondearYa()
            coVerify(exactly = 1) { folios.reclamarImpresion("v1", "j") }
            coVerify(exactly = 1) { folios.confirmarImpresion("v1", "j") }
        }
    }

    @Test
    fun `una vuelta de comandas que se cancela a media lectura no deja el pedido sin intentarse hasta reiniciar`() = runTest {
        conImpresora()
        preparar()
        var reclamos = 0
        coEvery { folios.reclamarImpresion("v1", "x") } coAnswers {
            reclamos++
            Result.success(ReclamoDeComanda(true))
        }
        coEvery { folios.confirmarImpresion("v1", any()) } returns Result.success(true)
        respuesta = { Result.success(pagina(porPagar = emptyList(), comandas = listOf(ComandaPorImprimir("x", "Wx")))) }
        val vigia = nuevoVigia()
        // 1) La actividad se va justo cuando la vuelta ya leyó el pedido: su alcance se cancela ahí mismo.
        val primero = SupervisorJob()
        coEvery { folios.leerPedido("v1", "x") } answers {
            primero.cancel()
            Result.success(cobrado("x"))
        }
        vigia.iniciar(CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler) + primero))
        val antes = reclamos

        // 2) La actividad vuelve: el pedido se intenta otra vez (nada lo deja marcado «en curso» hasta reiniciar la app).
        coEvery { folios.leerPedido("v1", "x") } returns Result.success(cobrado("x"))
        val segundo = SupervisorJob()
        val otra = CoroutineScope(coroutineContext + UnconfinedTestDispatcher(testScheduler) + segundo)
        try {
            vigia.iniciar(otra)
            assertThat(reclamos).isGreaterThan(antes)
        } finally {
            otra.cancel()
        }
    }

    @Test
    fun `con comandas por imprimir el sondeo no espera mas de 30 s aunque la tienda este apagada`() = runTest {
        conImpresora()
        coEvery { folios.leerPedido(any(), any()) } returns Result.failure(IOException("sin red"))
        respuesta = {
            Result.success(pagina(showTile = false, poll = 600, porPagar = emptyList(), comandas = listOf(ComandaPorImprimir("x", "Wx"))))
        }
        conVigia {
            advanceTimeBy(31_000)
            coVerify(exactly = 2) { folios.listar("v1", any(), any()) }
        }
    }

    @Test
    fun `Ruling 67 sin turno sigue sonando, se anuncia como caja que avisa y el estado lo dice`() = runTest {
        turnoAbierto = false
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            assertThat(vigia.estado.value.sinTurno).isTrue()
            assertThat(cabeceras.last()).isFalse() // sin turno no cobra aquí…
            assertThat(avisos.last()).isTrue() // …pero se anuncia como caja que avisa
            advanceTimeBy(4_001)
            assertThat(timbres).isEqualTo(1)

            turnoAbierto = true
            vigia.sondearYa()
            assertThat(vigia.estado.value.sinTurno).isFalse()
        }
    }

    @Test
    fun `Ruling 69 una terminal sin impresora que abrio el pedido avisa que su comanda no salio hasta que sale en otra`() = runTest {
        // Sin impresora (relaxed: isPrinterAvailable = false), como una Nexgo N62.
        var comandas = emptyList<ComandaPorImprimir>()
        respuesta = { Result.success(pagina(porPagar = emptyList(), comandas = comandas)) }
        conVigia { vigia ->
            // Uno que abrió otra caja no se avisa aquí.
            comandas = listOf(ComandaPorImprimir("y", "T-0041"))
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()

            // Esta caja abre «x»: su comanda no puede salir aquí y se avisa (sin leer el pedido).
            vigia.abiertoAqui("x", "T-0042")
            comandas = listOf(ComandaPorImprimir("y", "T-0041"), ComandaPorImprimir("x", "T-0042"))
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "T-0042"))
            coVerify(exactly = 0) { folios.leerPedido(any(), any()) }

            // Otra terminal la imprimió: el SERVIDOR ya no la pide y el aviso se va.
            comandas = listOf(ComandaPorImprimir("y", "T-0041"))
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
        }
    }

    @Test
    fun `Ruling 69 si el papel falla aqui tambien avisa y un solo Entendido quita la banda entera para siempre`() = runTest {
        conImpresora()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.failure(Exception("Error al imprimir comanda (código: 2)"))
        coEvery { folios.reclamarImpresion("v1", any()) } returns Result.success(ReclamoDeComanda(true))
        var comandas = emptyList<ComandaPorImprimir>()
        respuesta = {
            Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x"), cobrado("y")), comandas = comandas))
        }
        conVigia { vigia ->
            vigia.abiertoAqui("x", "Wx")
            vigia.abiertoAqui("y", "Wy")
            comandas = listOf(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("y", "Wy"))
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "Wx"), ComandaPorImprimir("y", "Wy"))

            // La cajera ya avisó a cocina: «Entendido» quita las que vio y no vuelven aunque el papel vuelva a fallar.
            vigia.descartarComandasSinSalir(listOf("x", "y"))
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
            hora += 181_000
            advanceTimeBy(181_000)
            verify(atLeast = 3) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
        }
    }

    /**
     * Ruling 108 (Codex r2). Mientras vive el reclamo de ESTA terminal, el SERVIDOR omite el pedido de `comandasPorImprimir` aunque su
     * papel no haya salido (sin papel). El aviso no se va por eso: sigue hasta que el papel se confirme, el pedido se cierre o la cajera
     * toque «Entendido». Vencido el reclamo (90 s), si el pedido no regresó a la lista es que salió en otra o se cerró.
     */
    @Test
    fun `Ruling 108 sin papel el aviso sigue mientras vive el reclamo de esta terminal`() = runTest {
        conImpresora()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.failure(Exception("La impresora no tiene papel"))
        coEvery { folios.reclamarImpresion("v1", any()) } returns Result.success(ReclamoDeComanda(true))
        var comandas = emptyList<ComandaPorImprimir>()
        var demora = 0L
        respuesta = {
            hora += demora
            Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x")), comandas = comandas))
        }
        conVigia { vigia ->
            vigia.abiertoAqui("x", "Wx")
            comandas = listOf(ComandaPorImprimir("x", "Wx"))
            vigia.sondearYa()
            coVerify(exactly = 1) { folios.reclamarImpresion("v1", "x") }
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "Wx"))

            // El reclamo de esta terminal sigue vivo: el SERVIDOR ya no lista el pedido, pero su papel no salió.
            comandas = emptyList()
            hora += 30_000
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "Wx"))
            hora += 59_000 // 89 s
            demora = 2_000 // el SERVIDOR armó la lista con el reclamo vivo y llegó aquí a los 91 s (N86, 23-dic)
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "Wx"))
            demora = 0

            // Vencido el reclamo, el pedido no regresó: salió en otra terminal o se cerró. El aviso se va.
            hora += 2_000 // 91 s
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
        }
    }

    @Test
    fun `Ruling 68 el vigia pregunta si puede anunciarse con la pantalla que la cajera tiene enfrente`() = runTest {
        conVigia { vigia ->
            vigia.rutaALaVista = NavRoute.Payment.route
            primerPlano = false // lo que conteste la regla es lo que viaja en la cabecera
            vigia.sondearYa()
            assertThat(rutas.last()).isEqualTo(NavRoute.Payment.route)
            assertThat(avisos.last()).isFalse()

            vigia.rutaALaVista = NavRoute.Home.route
            primerPlano = true
            vigia.sondearYa()
            assertThat(rutas.last()).isEqualTo(NavRoute.Home.route)
            assertThat(avisos.last()).isTrue()
        }
    }

    @Test
    fun `Ruling 68 la cabecera va en el recibo y no con una venta en curso, con la app bloqueada, en mantenimiento ni en kiosco`() = runTest {
        val cobro = PaymentStateHolder()
        val bloqueada = MutableStateFlow(false)
        val mantenimiento = MutableStateFlow(false)
        val bloqueo = mockk<LockScreenManager> { every { isLocked } returns bloqueada }
        val enMantenimiento = mockk<MaintenanceManager> { every { isInMaintenance } returns mantenimiento }
        conVigia(anuncia = cajaQueAvisa({ true }, cobro, bloqueo, enMantenimiento)) { vigia ->
            // El recibo de un cobro con tarjeta (venta terminada): la cajera ve el aviso, la caja se anuncia.
            vigia.rutaALaVista = NavRoute.Payment.route
            vigia.sondearYa()
            assertThat(avisos.last()).isTrue()

            // Una venta en curso en esa pantalla (método, propina, leyendo tarjeta…): no.
            cobro.setChargeAttemptActive(true)
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            cobro.setChargeAttemptActive(false)
            cobro.marcarDevolucionEnCurso() // una devolución hablando con el procesador, igual
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            cobro.terminarDevolucionEnCurso()

            // El bloqueo de la app (sólo se quita a distancia) y el mantenimiento tapan todo: no.
            vigia.rutaALaVista = NavRoute.Home.route
            bloqueada.value = true
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            bloqueada.value = false
            mantenimiento.value = true
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            mantenimiento.value = false

            // El kiosco (legacy) y las pantallas antes de la sesión: no.
            vigia.rutaALaVista = NavRoute.KioskMenu.route
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()
            vigia.rutaALaVista = NavRoute.Login.route
            vigia.sondearYa()
            assertThat(avisos.last()).isFalse()

            vigia.rutaALaVista = NavRoute.Home.route
            vigia.sondearYa()
            assertThat(avisos.last()).isTrue()
            assertThat(cabeceras.last()).isTrue() // el latido de «Por pagar» no depende de esto
        }
    }

    @Test
    fun `Ruling 67 sin entrada registrada con la checada obligatoria sigue sonando, se anuncia y el estado lo dice`() = runTest {
        checadaObligatoria = true
        entradaRegistrada = false
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            assertThat(vigia.estado.value.sinEntrada).isTrue()
            assertThat(vigia.estado.value.sinTurno).isFalse()
            assertThat(cabeceras.last()).isFalse() // sin entrada no cobra aquí…
            assertThat(avisos.last()).isTrue() // …pero se anuncia como caja que avisa
            advanceTimeBy(4_001)
            assertThat(timbres).isEqualTo(1)

            entradaRegistrada = true
            vigia.sondearYa()
            assertThat(vigia.estado.value.sinEntrada).isFalse()
        }
    }

    /** hz:4c6cc82a:D17 — si no se puede preguntar la entrada, vale la última que confirmó este aparato: la misma que enseña Inicio. */
    @Test
    fun `un 500 o sin red al preguntar la entrada — vale la guardada, y si acaba de salir en el checador ya no`() = runTest {
        checadaObligatoria = true
        entradaRegistrada = true
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            assertThat(vigia.estado.value.sinEntrada).isFalse()
            for (falla in listOf(ApiException.HttpError(500, "tronó"), ApiException.NetworkError(IOException("sin red")))) {
                coEvery { asistencia.findActiveEntryForStaff("v1", "st1") } returns kotlin.Result.failure(falla)
                checadaGuardada = "CLOCKED_IN"
                vigia.sondearYa()
                assertThat(vigia.estado.value.sinEntrada).isFalse()

                checadaGuardada = null // el checador registró su salida y la borró
                vigia.sondearYa()
                assertThat(vigia.estado.value.sinEntrada).isTrue()
            }
        }
    }

    /** hz:784afc7f:D1 — en descanso sigue sin cobrar aquí, pero la banda no le pide la entrada que ya registró; sin red, igual. */
    @Test
    fun `en descanso la banda pide terminarlo, también si el SERVIDOR ya no contesta, y al terminarlo se quita`() = runTest {
        checadaObligatoria = true
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        var asiste: kotlin.Result<TimeEntry?> = kotlin.Result.success(entrada(TimeEntryStatus.ON_BREAK))
        conVigia { vigia ->
            coEvery { asistencia.findActiveEntryForStaff("v1", "st1") } answers { asiste } // aquí dentro: conVigia pone el suyo al empezar
            fun banda() = avisoDePagadosEnLinea(vigia.estado.value, hora, aLaVista = true)!!.texto
            for (respuestaDeAsistencia in listOf(asiste, kotlin.Result.failure(ApiException.HttpError(503, "Servicio no disponible")))) {
                asiste = respuestaDeAsistencia
                vigia.sondearYa()
                assertThat(vigia.estado.value.sinEntrada).isTrue()
                assertThat(cabeceras.last()).isFalse()
                assertThat(banda()).isEqualTo("Termina tu descanso para abrir el pedido pagado")
            }
            asiste = kotlin.Result.success(entrada())
            vigia.sondearYa()
            assertThat(vigia.estado.value.sinEntrada || vigia.estado.value.enDescanso).isFalse()
            assertThat(cabeceras.last()).isTrue()
        }
    }

    /** hz:784afc7f:D1 — Ana en descanso y entra Beto: la banda calla hasta leer lo de Beto, también si la lectura de Ana iba a medias. */
    @Test
    fun `al entrar otra persona la banda nunca le dice el descanso de la anterior`() = runTest {
        checadaObligatoria = true
        var persona = "st1"
        val lecturaDeAna = CompletableDeferred<Unit>()
        val lecturaDeBeto = CompletableDeferred<Unit>()
        var compuerta: CompletableDeferred<Unit>? = null
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            every { storage.getStaffId() } answers { persona }
            coEvery { asistencia.findActiveEntryForStaff("v1", "st1") } returns kotlin.Result.success(entrada(TimeEntryStatus.ON_BREAK))
            coEvery { asistencia.findActiveEntryForStaff("v1", "st2") } returns kotlin.Result.success(null)
            coEvery { folios.listar("v1", any(), any()) } coAnswers { compuerta?.await(); respuesta() }
            fun banda() = avisoDePagadosEnLinea(vigia.estado.value, hora, aLaVista = true)?.texto
            vigia.sondearYa()
            assertThat(banda()).isEqualTo("Termina tu descanso para abrir el pedido pagado")

            compuerta = lecturaDeAna
            vigia.sondearYa() // la lectura con lo de Ana se queda en el aire
            compuerta = lecturaDeBeto
            persona = "st2"
            vigia.entroAlguien()
            assertThat(banda()).isNull()
            lecturaDeAna.complete(Unit) // llega tarde: no se publica
            assertThat(banda()).isNull()
            val buena = respuesta
            respuesta = { Result.failure(IOException("sin red")) } // y se cae el internet antes de leer lo de Beto
            lecturaDeBeto.complete(Unit)
            assertThat(banda()).isNull()
            assertThat(vigia.estado.value.tarjetasPorAbrir.map { it.orderId }).containsExactly("t1") // el pedido pagado se sigue viendo
            respuesta = buena
            vigia.sondearYa()
            assertThat(banda()).isEqualTo("Registra tu entrada para abrir el pedido pagado")
        }
    }

    /** hz:4c6cc82a:D17 — lo que contesta el SERVIDOR aquí también se guarda: si salió en otra terminal, un 503 después no revive su entrada. */
    @Test
    fun `el SERVIDOR dice que ya salió y luego no contesta — sigue sin entrada, y al revés`() = runTest {
        checadaObligatoria = true
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        var contesta = true
        checadaGuardada = "CLOCKED_IN" // la entrada que guardó Inicio
        entradaRegistrada = true
        conVigia { vigia ->
            coEvery { asistencia.findActiveEntryForStaff("v1", "st1") } answers { // aquí dentro: conVigia pone el suyo al empezar
                if (contesta) kotlin.Result.success(if (entradaRegistrada) entrada() else null)
                else kotlin.Result.failure(ApiException.HttpError(503, "Servicio no disponible"))
            }
            for (tieneEntrada in listOf(false, true)) {
                entradaRegistrada = tieneEntrada
                contesta = true
                vigia.sondearYa()
                contesta = false
                vigia.sondearYa()
                assertThat(vigia.estado.value.sinEntrada).isEqualTo(!tieneEntrada)
            }
        }
    }

    /**
     * Ronda 4 (Minor): sin turno y sin entrada, el recuadro del Inicio pide primero la entrada («Registra tu entrada») y la banda
     * pedía el turno: dos instrucciones distintas en la misma pantalla. El vigía mira la entrada también sin turno, y la banda sigue
     * el orden del Inicio. El latido de «Por pagar» no cambia: sin turno o sin entrada, no cobra aquí.
     */
    @Test
    fun `ronda 4 sin turno ni entrada el estado dice las dos y la banda pide primero la entrada, como el Inicio`() = runTest {
        checadaObligatoria = true
        turnoAbierto = false
        entradaRegistrada = false
        respuesta = { Result.success(pagina(porPagar = emptyList(), tarjetas = listOf(tarjeta("t1")))) }
        conVigia { vigia ->
            assertThat(vigia.estado.value.sinTurno).isTrue()
            assertThat(vigia.estado.value.sinEntrada).isTrue()
            assertThat(avisoDePagadosEnLinea(vigia.estado.value, hora, aLaVista = true)!!.texto)
                .isEqualTo("Registra tu entrada para abrir el pedido pagado")
            assertThat(cabeceras.last()).isFalse()
            assertThat(avisos.last()).isTrue() // sigue sonando y anunciándose (Ruling 67)

            // Ya con la entrada, falta el turno: lo pide.
            entradaRegistrada = true
            vigia.sondearYa()
            assertThat(vigia.estado.value.sinEntrada).isFalse()
            assertThat(avisoDePagadosEnLinea(vigia.estado.value, hora, aLaVista = true)!!.texto)
                .isEqualTo("Abre la caja para abrir el pedido pagado")
            assertThat(cabeceras.last()).isFalse()
        }
    }

    // region — «Se prepara al llegar» (pedir sin caja prendida)

    private fun guardado(id: String) = Guardado(
        guardadoId = id, folio = "W$id", nombre = null, total = BigDecimal("84.00"), productos = emptyList(),
        valeHasta = null, abrimos = null, creadoEn = null, desenlace = null,
    )

    private fun conGuardados(guardados: List<Guardado>, conteo: Int = guardados.size, siguiente: String? = null) =
        pagina(showTile = false, poll = 600, porPagar = emptyList()).copy(
            conteo = ConteoDeFolios(0, 0, alLlegar = conteo), alLlegar = guardados, siguienteAlLlegar = siguiente,
        )

    @Test
    fun guardadosNoSuenan() = runTest {
        respuesta = { Result.success(conGuardados(listOf(guardado("1"), guardado("2"), guardado("3")))) }
        conVigia { vigia ->
            advanceTimeBy(20_000)
            assertThat(vigia.estado.value.alLlegar).hasSize(3)
            assertThat(timbres).isEqualTo(0)
        }
    }

    @Test
    fun estadoTraeLosGuardados() = runTest {
        respuesta = { Result.success(conGuardados(listOf(guardado("1")), conteo = 5, siguiente = "c9")) }
        conVigia { vigia ->
            val e = vigia.estado.value
            assertThat(e.alLlegar.map { it.guardadoId }).containsExactly("1")
            assertThat(e.siguienteAlLlegar).isEqualTo("c9")
            assertThat(e.counts.alLlegar).isEqualTo(5)
            // Con guardados y sin `showTile`, la marca del recuadro queda prendida para un arranque sin red.
            assertThat(marcas.last()).isTrue()

            // «Cargar más» de la sección: sin repetir un `guardadoId` (manda la página 1) y con el cursor nuevo.
            coEvery { folios.cargarMasAlLlegar("v1", "c9", null) } returns Result.success(conGuardados(listOf(guardado("1"), guardado("2"))))
            assertThat(vigia.cargarMasAlLlegar()).isTrue()
            assertThat(vigia.estado.value.alLlegar.map { it.guardadoId }).containsExactly("1", "2").inOrder()
            assertThat(vigia.estado.value.siguienteAlLlegar).isNull()

            // La vuelta siguiente conserva lo cargado mientras la página 1 tenga cursor; sin cursor, se suelta.
            vigia.sondearYa()
            assertThat(vigia.estado.value.alLlegar.map { it.guardadoId }).containsExactly("1", "2").inOrder()
            respuesta = { Result.success(conGuardados(listOf(guardado("1")))) }
            vigia.sondearYa()
            assertThat(vigia.estado.value.alLlegar.map { it.guardadoId }).containsExactly("1")

            // Sin tienda, sin guardados y sin pagados en línea: la marca se apaga.
            respuesta = { Result.success(pagina(showTile = false, poll = 600, porPagar = emptyList())) }
            vigia.sondearYa()
            assertThat(marcas.last()).isFalse()
        }
    }

    /** hz:be9ff982:D1: un guardado y varios pagados con el MISMO folio: cada uno es su renglón, también en «Cargar más». */
    @Test
    fun cargarMasNoTapaDosRenglonesConElMismoFolio() = runTest {
        fun pagado(orderId: String) = guardado("1").copy(guardadoId = null, orderId = orderId, pagado = true)
        respuesta = { Result.success(conGuardados(listOf(guardado("1"), pagado("o1")), conteo = 3, siguiente = "c9")) }
        conVigia { vigia ->
            coEvery { folios.cargarMasAlLlegar("v1", "c9", null) } returns Result.success(conGuardados(listOf(pagado("o1"), pagado("o2"))))
            assertThat(vigia.cargarMasAlLlegar()).isTrue()
            assertThat(vigia.estado.value.alLlegar.map { it.clave }).containsExactly("g:1", "p:o1", "p:o2").inOrder()
        }
    }

    @Test
    fun marcaDelRecuadroSeEscribeSoloAlCambiar() = runTest {
        // M4: dos lecturas buenas con el mismo valor escriben una sola vez.
        respuesta = { Result.success(conGuardados(listOf(guardado("1")))) }
        conVigia { vigia ->
            vigia.sondearYa()
            assertThat(marcas).containsExactly(true)
            respuesta = { Result.success(pagina(showTile = false, poll = 600, porPagar = emptyList())) }
            vigia.sondearYa()
            vigia.sondearYa()
            assertThat(marcas).containsExactly(true, false).inOrder()
        }
    }

    @Test
    fun inicioSinRedConMarcaEnseñaElRecuadro() = runTest {
        respuesta = { Result.failure(IOException("sin red")) }
        recuadroVisto = true
        conVigia { vigia ->
            val e = vigia.estado.value
            assertThat(e.actualizadoEnMs).isNull()
            assertThat(e.sinConexion).isTrue()
            // Como lo llama WelcomeScreen: el estado del vigía tal cual.
            val r = recuadroPorPagar(e, canOperate = true, motivoSinEntrada = null, motivoSinTurno = null)
            assertThat(r).isNotNull()
            assertThat(r!!.subtitulo).isEqualTo("Sin conexión")
        }
        // Un negocio sin tienda en línea (sin marca) no ve nada nuevo.
        recuadroVisto = false
        conVigia { vigia ->
            assertThat(recuadroPorPagar(vigia.estado.value, canOperate = true, motivoSinEntrada = null, motivoSinTurno = null)).isNull()
        }
    }

    // endregion

    // region — hz:a5bfc2b4:D1: un pedido para la salida de su clase cobrado en esta caja; su papel lo saca el vigía a su hora

    private val deSalida = ComandaDeFolio("s", "Ws", "Ana", "la nota de cuando se cobró", listOf(latte), esDeSalida = true)

    /** Lo que pasa al cobrar en esta terminal, con el vigía y la comanda de verdad (sólo el SERVIDOR y la impresora son falsos). */
    private fun kotlinx.coroutines.test.TestScope.trasCobrar(vigia: VigiaDeFolios) =
        DespuesDeCobrarFolio(folios, ComandaDeApoyo(folios, impresora, EmptyCoroutineContext) { monotonico }, storage, vigia)
            .also { it.alcance = CoroutineScope(UnconfinedTestDispatcher(testScheduler)) }

    @Test
    fun cobrarUnoDeSalidaNoSacaPapelHastaSuHora() = runTest {
        conImpresora()
        var esSuHora = false
        var impresa = false
        respuesta = {
            Result.success(pagina(porPagar = emptyList(), comandas = if (esSuHora && !impresa) listOf(ComandaPorImprimir("s", "Ws")) else emptyList()))
        }
        coEvery { folios.aceptar("v1", "s", any()) } returns Result.success(Unit)
        coEvery { folios.leerPedido("v1", "s") } returns Result.success(cobrado("s").copy(nota = "la nota de su hora"))
        coEvery { folios.reclamarImpresion("v1", "s") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "s") } answers { impresa = true; Result.success(true) }
        conVigia { vigia ->
            val sondeos = cabeceras.size

            trasCobrar(vigia).alConfirmarse(deSalida)

            // Se aceptó y se le preguntó al SERVIDOR en ese momento; todavía espera su hora: ni reclamo ni papel.
            coVerify(exactly = 1) { folios.aceptar("v1", "s", any()) }
            assertThat(cabeceras).hasSize(sondeos + 1)
            coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
            verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

            // Llega su hora: sale UN papel, con lo que dice el pedido en ese momento y no con lo que decía al cobrarlo.
            esSuHora = true
            advanceTimeBy(61_000)
            verify(exactly = 1) { impresora.printKitchenTicket("Ws", any(), any(), any(), any(), "la nota de su hora", true, any(), any()) }
            verify(exactly = 1) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
        }
    }

    /** Lo que avisa la banda tras cobrar uno de salida en esta terminal y llegar su hora, según la impresora y el reclamo. */
    private suspend fun kotlinx.coroutines.test.TestScope.sinSalirTrasSuHora(
        papel: Result<Unit>,
        reclamo: Result<ReclamoDeComanda> = Result.success(ReclamoDeComanda(true)),
    ): List<ComandaPorImprimir> {
        conImpresora()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns papel
        var esSuHora = false
        var impresa = false
        respuesta = {
            Result.success(pagina(porPagar = emptyList(), comandas = if (esSuHora && !impresa) listOf(ComandaPorImprimir("s", "Ws")) else emptyList()))
        }
        coEvery { folios.aceptar("v1", "s", any()) } returns Result.success(Unit)
        coEvery { folios.leerPedido("v1", "s") } returns Result.success(cobrado("s"))
        coEvery { folios.reclamarImpresion("v1", "s") } returns reclamo
        coEvery { folios.confirmarImpresion("v1", "s") } answers { impresa = true; Result.success(true) }
        var avisadas = emptyList<ComandaPorImprimir>()
        conVigia { vigia ->
            trasCobrar(vigia).alConfirmarse(deSalida)
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
            esSuHora = true
            advanceTimeBy(31_000)
            coVerify(exactly = 1) { folios.reclamarImpresion("v1", "s") }
            avisadas = vigia.estado.value.comandasSinSalir
        }
        return avisadas
    }

    @Test
    fun siElPapelDeSalidaFallaASuHoraLaBarraSeEntera() = runTest {
        assertThat(sinSalirTrasSuHora(Result.failure(IOException("sin papel")))).containsExactly(ComandaPorImprimir("s", "Ws"))
    }

    @Test
    fun siElPapelDeSalidaSaleNoSeAvisaNada() = runTest {
        assertThat(sinSalirTrasSuHora(Result.success(Unit))).isEmpty()
    }

    @Test
    fun siElPapelDeSalidaLoSacaOtraCajaNoSeAvisaNada() = runTest {
        assertThat(sinSalirTrasSuHora(Result.success(Unit), Result.success(ReclamoDeComanda(false)))).isEmpty()
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    /** Con la sesión de alguien sin permiso para imprimir (recepción), el SERVIDOR no presta la comanda. */
    private val sinPermiso = Result.failure<ReclamoDeComanda>(BackendHttpException(statusCode = 403, message = "x"))

    @Test
    fun siQuienTieneLaSesionNoPuedeImprimirLaBarraSeEntera() = runTest {
        assertThat(sinSalirTrasSuHora(Result.success(Unit), sinPermiso)).containsExactly(ComandaPorImprimir("s", "Ws"))
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun siNoHayRedParaReclamarElPapelDeSalidaNoSeAvisaNada() = runTest {
        assertThat(sinSalirTrasSuHora(Result.success(Unit), Result.failure(IOException("sin red")))).isEmpty()
        verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    /** Nadie apartó la comanda: aquí no descansa (el servicio de la salida no se queda despierto por ella) ni se espera un reclamo. */
    @Test
    fun conLaSesionDeQuienNoPuedeImprimirSoloSeAvisa() = runTest {
        conImpresora()
        coEvery { folios.reclamarImpresion("v1", "x") } returns sinPermiso
        var comandas = emptyList<ComandaPorImprimir>()
        respuesta = { Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x")), comandas = comandas)) }
        conVigia { vigia ->
            vigia.abiertoAqui("x", "Wx")
            comandas = listOf(ComandaPorImprimir("x", "Wx"))
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("x", "Wx"))
            assertThat(vigia.hayPapelPendiente).isFalse()

            // La sacó otra terminal: el aviso se va con esa lectura, no 90 s después.
            comandas = emptyList()
            vigia.sondearYa()
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
        }
    }

    @Test
    fun cuandoEntraQuienSiPuedeImprimirSaleEnLaSiguienteLecturaUnaVez() = runTest {
        conImpresora()
        var reclamo = sinPermiso
        var comandas = emptyList<ComandaPorImprimir>()
        coEvery { folios.reclamarImpresion("v1", "x") } answers { reclamo }
        coEvery { folios.confirmarImpresion("v1", "x") } answers { comandas = emptyList(); Result.success(true) }
        respuesta = { Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x")), comandas = comandas)) }
        conVigia { vigia ->
            vigia.abiertoAqui("x", "Wx")
            comandas = listOf(ComandaPorImprimir("x", "Wx"))
            vigia.sondearYa()
            verify(exactly = 0) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

            reclamo = Result.success(ReclamoDeComanda(true)) // entró la cajera
            vigia.sondearYa()
            verify(exactly = 1) { impresora.printKitchenTicket("Wx", any(), any(), any(), any(), any(), any(), any(), any()) }

            advanceTimeBy(61_000)
            verify(exactly = 1) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
            assertThat(vigia.estado.value.comandasSinSalir).isEmpty()
        }
    }

    /** «Pedidos por pagar» de verdad con este vigía. [conPin]: quien tiene la sesión no puede, y pone su PIN un gerente. */
    private fun pantalla(vigia: VigiaDeFolios, conPin: Boolean = false) = PorPagarViewModel(
        vigia, folios,
        permisos = mockk { coEvery { hasPermission(any()) } returns !conPin },
        storage = mockk(relaxed = true) { every { getVenueId() } returns "v1" },
        cola = mockk(), cobroEnCurso = PaymentStateHolder(), libreta = mockk(),
        saldo = mockk { every { pendientes() } returns emptyList() },
        despuesDeCobrar = mockk(),
        autorizacionDeGerente = mockk { coEvery { paraPermiso(any(), any(), any(), any(), any(), any()) } returns Autorizacion.ConPin("tok") },
    )

    /**
     * Lo que avisa la banda tras adelantar AQUÍ, con «Preparar ya», uno que cobró otra caja: la pantalla, el vigía y la comanda son los de
     * verdad (sólo el SERVIDOR y la impresora son falsos). [conPin]: recepción lo adelanta con el PIN de un gerente, y con su sesión el
     * SERVIDOR no presta la comanda.
     */
    private suspend fun kotlinx.coroutines.test.TestScope.sinSalirTrasPrepararYa(papel: Result<Unit>, conPin: Boolean = false): List<ComandaPorImprimir> {
        conImpresora()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns papel
        val clase = Instant.parse("2026-11-07T15:00:00Z")
        val esperando = cobrado("s").copy(esDeSalida = true, salida = Salida(clase, "Yoga", sale = clase.minusSeconds(900)), necesitaImprimir = false)
        respuesta = { Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(esperando))) }
        coEvery { folios.prepararYa("v1", "s", if (conPin) "tok" else null) } answers {
            respuesta = {
                Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("s")), comandas = listOf(ComandaPorImprimir("s", "Ws"))))
            }
            Result.success(Unit)
        }
        coEvery { folios.reclamarImpresion("v1", "s") } returns if (conPin) sinPermiso else Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "s") } returns Result.success(true)
        var avisadas = emptyList<ComandaPorImprimir>()
        conVigia { vigia ->
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                pantalla(vigia, conPin).prepararYa(esperando)
                coVerify(exactly = 1) { folios.reclamarImpresion("v1", "s") }
                avisadas = vigia.estado.value.comandasSinSalir
            } finally {
                soltarMain()
            }
        }
        return avisadas
    }

    @Test
    fun siElPapelDeUnoAdelantadoAquiFallaLaBarraSeEntera() = runTest {
        assertThat(sinSalirTrasPrepararYa(Result.failure(IOException("sin papel")))).containsExactly(ComandaPorImprimir("s", "Ws"))
    }

    @Test
    fun siQuienLoAdelantaConElPinDeUnGerenteNoPuedeImprimirLaBarraSeEntera() = runTest {
        assertThat(sinSalirTrasPrepararYa(Result.success(Unit), conPin = true)).containsExactly(ComandaPorImprimir("s", "Ws"))
    }

    @Test
    fun siElPapelDeUnoAdelantadoAquiSaleNoSeAvisaNada() = runTest {
        assertThat(sinSalirTrasPrepararYa(Result.success(Unit))).isEmpty()
        verify(exactly = 1) { impresora.printKitchenTicket("Ws", any(), any(), any(), any(), any(), true, any(), any()) }
    }

    @Test
    fun `P1 de salida con la impresora detenida 100 s y otra caja sale un solo papel`() = runTest {
        // Al cobrarlo ya era su hora: el SERVIDOR lo pide en cuanto se acepta.
        var aceptado = false
        var impresa = false
        coEvery { folios.aceptar("v1", "s", any()) } answers { aceptado = true; Result.success(Unit) }
        respuesta = {
            Result.success(pagina(porPagar = emptyList(), comandas = if (aceptado && !impresa) listOf(ComandaPorImprimir("s", "Ws")) else emptyList()))
        }
        coEvery { folios.leerPedido("v1", "s") } returns Result.success(cobrado("s"))
        // Como el SERVIDOR de verdad: un reclamo dura 90 s, y lo concede si nadie la imprimió y no hay otro vivo.
        var reclamadaEn: Long? = null
        coEvery { folios.reclamarImpresion("v1", "s") } answers {
            val libre = !impresa && reclamadaEn.let { it == null || monotonico - it >= VigiaDeFolios.RECLAMO_DEL_SERVIDOR_MS }
            if (libre) reclamadaEn = monotonico
            Result.success(ReclamoDeComanda(libre))
        }
        coEvery { folios.confirmarImpresion("v1", "s") } answers { impresa = true; Result.success(true) }
        val papeles = mutableListOf<String>()
        val impresoraDeLaOtra = mockk<PrinterManager>()
        every { impresoraDeLaOtra.isPrinterAvailable() } returns true
        every { impresoraDeLaOtra.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            papeles += "la otra caja"
            Result.success(Unit)
        }
        val otraCaja = ComandaDeApoyo(folios, impresoraDeLaOtra, EmptyCoroutineContext) { monotonico }
        every { impresora.isPrinterAvailable() } returns true
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
            // Ganó el reclamo y la impresora la detuvo 100 s: su reclamo venció y la otra caja, con la suya libre, la sacó.
            monotonico += 100_000
            runBlocking { otraCaja.intentar("v1", deSalida, ComandaDeApoyo.EDAD_MAXIMA_DEL_RECLAMO_MS) }
            if (arg<(() -> Boolean)?>(8)?.invoke() == false) {
                Result.failure(ComandaNoEmpezada())
            } else {
                papeles += "esta caja"
                Result.success(Unit)
            }
        }
        conVigia { vigia ->
            trasCobrar(vigia).alConfirmarse(deSalida)
            advanceTimeBy(61_000)

            assertThat(papeles).containsExactly("la otra caja")
        }
    }

    // endregion

    // region — hz:a5bfc2b4:D1: a la hora de la próxima salida la terminal despierta sola (con la pantalla apagada el vigía no corre)

    /** Las 8:45 del SERVIDOR: a esa hora se prepara lo que espera. La alarma suena 45 s después, cuando ya lo soltó. */
    private val ocho45 = Instant.parse("2026-12-24T14:45:00Z")

    /** Una lectura con algo esperando su salida; según el SERVIDOR faltan [faltanMs] para las 8:45. */
    private fun esperando(faltanMs: Long, sale: Instant? = ocho45, comandas: List<ComandaPorImprimir> = emptyList()) =
        Result.success(pagina(porPagar = emptyList(), serverTime = ocho45.minusMillis(faltanMs), comandas = comandas, proximaSalida = sale))

    @Test
    fun laAlarmaSuena45SegundosDespuesDeLaProximaSalida() = runTest {
        conImpresora()
        respuesta = { esperando(faltanMs = 2_700_000) }
        conVigia {
            assertThat(alarmas).containsExactly(2_745_000L)

            respuesta = { esperando(faltanMs = 2_670_000) }
            advanceTimeBy(30_001)
            assertThat(alarmas.last()).isEqualTo(2_715_000L)

            // Pagan otro, de una clase que termina antes: ahora la próxima es a las 8:15.
            respuesta = { esperando(faltanMs = 2_640_000, sale = ocho45.minusSeconds(1_800)) }
            advanceTimeBy(30_000)
            assertThat(alarmas.last()).isEqualTo(885_000L)
        }
    }

    @Test
    fun unaLecturaEntreLaHoraYLaAlarmaLaDejaParaElMismoMomento() = runTest {
        conImpresora()
        respuesta = { esperando(faltanMs = 10_000) }
        conVigia { vigia ->
            // El SERVIDOR lo suelta en los segundos 10 y 40: si una lectura de antes la quitara, el papel saldría tarde.
            for ((pasados, faltan) in listOf(0L to 45_000L, 5_000L to 40_000L, 44_999L to 1L)) {
                respuesta = { esperando(faltanMs = -pasados) }
                vigia.sondearYa()
                assertWithMessage("$pasados ms después de las 8:45, todavía sin soltarse").that(alarmas.last()).isEqualTo(faltan)
            }
        }
    }

    @Test
    fun conLaHoraYElMargenYaPasadosNiLaPoneNiLaQuita() = runTest {
        conImpresora()
        respuesta = { esperando(faltanMs = 900_000) }
        conVigia { vigia ->
            for (pasados in listOf(45_000L, 45_001L, 3_600_000L)) {
                respuesta = { esperando(faltanMs = -pasados) }
                vigia.sondearYa()
            }
            assertThat(cabeceras).hasSize(4)
            // Ponerla sonaría en cada vuelta y la pantalla nunca se apagaría.
            assertThat(alarmas).containsExactly(945_000L)
        }
    }

    @Test
    fun yaSueltoSaleElPapelYLaAlarmaPasaALaSiguienteClaseOSeQuita() = runTest {
        conImpresora()
        coEvery { folios.leerPedido("v1", "x") } returns Result.success(cobrado("x"))
        coEvery { folios.reclamarImpresion("v1", "x") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "x") } returns Result.success(true)
        respuesta = { esperando(faltanMs = -5_000) } // abren la app a las 8:45:05: nadie la había puesto
        conVigia { vigia ->
            assertThat(alarmas).containsExactly(40_000L)

            // Suena a las 8:45:45, ya lo soltaron, y la siguiente clase sale a las 9:45.
            respuesta = {
                esperando(faltanMs = -45_000, sale = ocho45.plusSeconds(3_600), comandas = listOf(ComandaPorImprimir("x", "Wx")))
            }
            vigia.sondearYa()
            verify(exactly = 1) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
            assertThat(alarmas.last()).isEqualTo(3_600_000L)

            respuesta = { esperando(faltanMs = -45_000, sale = null) }
            vigia.sondearYa()
            assertThat(alarmas.last()).isNull()
        }
    }

    @Test
    fun sinNadaQueSacarAquiNoQuedaAlarma() = runTest {
        conVigia { vigia ->
            fun trasUnaPuesta(caso: String, cambia: () -> Unit) {
                sesion = true
                conImpresora()
                respuesta = { esperando(faltanMs = 900_000) }
                vigia.sondearYa()
                assertWithMessage("antes de: $caso").that(alarmas.last()).isEqualTo(945_000L)
                cambia()
                vigia.sondearYa()
                assertWithMessage(caso).that(alarmas.last()).isNull()
            }
            trasUnaPuesta("nada espera") { respuesta = { esperando(faltanMs = 900_000, sale = null) } }
            trasUnaPuesta("esta terminal no tiene impresora") { every { impresora.isPrinterAvailable() } returns false }
            trasUnaPuesta("no tiene impresora, con la hora y el margen ya pasados") {
                respuesta = { esperando(faltanMs = -45_000) }
                every { impresora.isPrinterAvailable() } returns false
            }
            trasUnaPuesta("sin sesión") { sesion = false }
        }
    }

    @Test
    fun conSuRelojVeinteMinutosAdelantadoCuentaConLaHoraDelServidor() = runTest {
        conImpresora()
        hora = ocho45.toEpochMilli() + 5 * 60_000 // aquí son las 8:50; en el SERVIDOR, las 8:30
        respuesta = { esperando(faltanMs = 15 * 60_000) }
        conVigia { assertThat(alarmas).containsExactly(945_000L) }
    }

    @Test
    fun sinLaHoraDelServidorCuentaConLaDeLaTerminal() = runTest {
        conImpresora()
        hora = ocho45.toEpochMilli() - 60_000
        respuesta = { Result.success(pagina(porPagar = emptyList(), serverTime = null, proximaSalida = ocho45)) }
        conVigia { assertThat(alarmas).containsExactly(105_000L) }
    }

    @Test
    fun conUnaLecturaFallidaSeQuedaLaAlarmaQueEstaba() = runTest {
        conImpresora()
        respuesta = { esperando(faltanMs = 900_000) }
        conVigia { vigia ->
            for (error in listOf(IOException("sin red"), BackendHttpException(503, "caído"), BackendHttpException(403, "sin permiso"))) {
                respuesta = { Result.failure(error) }
                vigia.sondearYa()
            }
            assertThat(cabeceras).hasSize(4)
            assertThat(alarmas).containsExactly(945_000L)
        }
    }

    @Test
    fun siLaAlarmaTruenaLaVueltaTerminaIgualYElPapelSale() = runTest {
        conImpresora()
        ponerAlarma = { alarmas += it; error("el sistema no quiso") }
        respuesta = { esperando(faltanMs = 900_000, comandas = listOf(ComandaPorImprimir("x", "Wx"))) }
        coEvery { folios.leerPedido("v1", "x") } returns Result.success(cobrado("x"))
        coEvery { folios.reclamarImpresion("v1", "x") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "x") } returns Result.success(true)
        conVigia { vigia ->
            assertThat(alarmas).containsExactly(945_000L)
            verify(exactly = 1) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

            sesion = false
            vigia.sondearYa()
            assertThat(alarmas).containsExactly(945_000L, null).inOrder()
            assertThat(vigia.estado.value.showTile).isFalse()
            advanceTimeBy(10_001) // sin sesión vuelve a mirar cada 10 s
            assertThat(alarmas).hasSize(3)
        }
    }

    @Test
    fun corriendoSoloMientrasViveLaActividad() = runTest {
        assertThat(nuevoVigia().corriendo).isFalse() // el proceso revivió sin la app: nadie lo arrancó
        lateinit var elDeLaApp: VigiaDeFolios
        conVigia { vigia ->
            elDeLaApp = vigia
            assertThat(vigia.corriendo).isTrue()
        }
        assertThat(elDeLaApp.corriendo).isFalse() // la actividad se fue
    }

    @Test
    fun hayPapelPendienteMientrasDescansaElQueFallo() = runTest {
        conImpresora()
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.failure(Exception("La impresora no tiene papel"))
        coEvery { folios.reclamarImpresion("v1", "x") } returns Result.success(ReclamoDeComanda(true))
        var comandas = emptyList<ComandaPorImprimir>()
        respuesta = { Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x")), comandas = comandas)) }
        conVigia { vigia ->
            assertThat(vigia.hayPapelPendiente).isFalse()
            comandas = listOf(ComandaPorImprimir("x", "Wx"))
            vigia.sondearYa()
            assertThat(vigia.hayPapelPendiente).isTrue()

            // La saca otra terminal: el SERVIDOR ya no la lista y aquí nadie vuelve a preguntar por ella. Su descanso se acaba solo.
            comandas = emptyList()
            hora += 179_999
            vigia.sondearYa()
            assertThat(vigia.hayPapelPendiente).isTrue()
            hora += 1
            assertThat(vigia.hayPapelPendiente).isFalse()
        }
    }

    @Test
    fun conLaImpresoraArregladaSaleTrasSuDescansoYYaNoHayPapelPendiente() = runTest {
        conImpresora()
        var papel = Result.failure<Unit>(Exception("La impresora no tiene papel"))
        var impresa = false
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers { papel }
        coEvery { folios.reclamarImpresion("v1", "x") } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", "x") } answers { impresa = true; Result.success(true) }
        respuesta = {
            val comandas = if (impresa) emptyList() else listOf(ComandaPorImprimir("x", "Wx"))
            Result.success(pagina(porPagar = emptyList(), porEntregar = listOf(cobrado("x")), comandas = comandas))
        }
        conVigia { vigia ->
            papel = Result.success(Unit) // le pusieron papel

            // Falló hace menos de 3 minutos: las vueltas de cada 30 s no la intentan.
            hora += 170_000
            advanceTimeBy(170_000)
            assertThat(impresa).isFalse()
            assertThat(vigia.hayPapelPendiente).isTrue()

            // Cumplidos, sale en la vuelta que sigue.
            hora += 30_000
            advanceTimeBy(30_000)
            verify(exactly = 2) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
            assertThat(impresa).isTrue()
            assertThat(vigia.hayPapelPendiente).isFalse()
        }
    }

    @Test
    fun elQueEsperaSuHoraSeVeYNoSuenaNiSaleEnPapel() = runTest {
        conImpresora()
        val espera = folio("s", falta = "0.00")
            .copy(estado = "ACCEPTED", esDeSalida = true, salida = Salida(ocho45.plusSeconds(900), "Yoga", sale = ocho45))
        respuesta = {
            Result.success(
                pagina(porPagar = emptyList(), porEntregar = listOf(espera), serverTime = ocho45.minusSeconds(3_600), proximaSalida = ocho45),
            )
        }
        conVigia { vigia ->
            advanceTimeBy(61_000)
            assertThat(vigia.estado.value.porEntregar).containsExactly(espera)
            assertThat(timbres).isEqualTo(0)
            coVerify(exactly = 0) { folios.leerPedido(any(), any()) }
            coVerify(exactly = 0) { folios.reclamarImpresion(any(), any()) }
        }
    }

    // endregion

    // region — hz:a5bfc2b4:D1: la comanda de salida que no salió la dice toda terminal prendida, no sólo la que la cobró

    /** Pagado y esperando las 8:45. Con [sale] null se devolvió completo: sigue en la lista, pero ya no se prepara. */
    private fun espera(id: String, sale: Instant? = ocho45) =
        cobrado(id).copy(esDeSalida = true, salida = Salida(ocho45.plusSeconds(900), "Yoga", sale = sale), necesitaImprimir = false)

    /** Lo que contesta el SERVIDOR [ms] después de las 8:45: los que esperan o, ya [sueltos], el papel de los que nadie ha [sacados]. */
    private fun lista(
        ms: Long,
        ids: List<String> = listOf("s"),
        sacados: List<String> = emptyList(),
        sueltos: Boolean = ms >= 0,
    ): Result<PaginaDeFolios> {
        val pide = if (sueltos) ids - sacados.toSet() else emptyList()
        return Result.success(
            pagina(
                porPagar = emptyList(),
                porEntregar = ids.map { if (sueltos) cobrado(it).copy(esDeSalida = true, necesitaImprimir = it in pide) else espera(it) },
                serverTime = ocho45.plusMillis(ms),
                comandas = pide.map { ComandaPorImprimir(it, "W$it") },
            ),
        )
    }

    private val sinRed = Result.failure<PaginaDeFolios>(IOException("sin red"))
    private val sinPapel = Result.failure<Unit>(Exception("La impresora no tiene papel"))

    /** Esta terminal imprime y aparta lo que le pidan; [papel] es cómo le va a cada papel. */
    private fun conPapel(papel: Result<Unit>) {
        every { impresora.isPrinterAvailable() } returns true
        every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns papel
        coEvery { folios.reclamarImpresion("v1", any()) } returns Result.success(ReclamoDeComanda(true))
        coEvery { folios.confirmarImpresion("v1", any()) } returns Result.success(true)
    }

    private fun intentosDePapel(cuantos: Int) =
        verify(exactly = cuantos) { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) }

    /** De cuáles avisa la franja. */
    private fun VigiaDeFolios.franja() = estado.value.comandasSinSalir.map { it.orderId }

    /** Pregunta [ms] después de las 8:45 del SERVIDOR, con el reloj de la terminal corrido [desfase], y dice de cuáles avisa la franja. */
    private fun VigiaDeFolios.pregunta(ms: Long, contesta: Result<PaginaDeFolios> = lista(ms), desfase: Long = 0): List<String> {
        val antes = cabeceras.size
        hora = ocho45.toEpochMilli() + ms + desfase
        respuesta = { contesta }
        sondearYa()
        if (sesion) assertThat(cabeceras).hasSize(antes + 1)
        return franja()
    }

    @Test
    fun elPapelDeSalidaQueFallaAquiSeAvisaYaAunqueLoCobraraOtra() = runTest {
        conPapel(sinPapel)
        conVigia { vigia ->
            assertThat(vigia.pregunta(-60_000)).isEmpty()
            assertThat(vigia.pregunta(0)).containsExactly("s")
            // Con el reclamo de esta terminal vivo (90 s) el SERVIDOR deja de pedirlo, y el papel sigue sin salir.
            assertThat(vigia.pregunta(89_999, lista(89_999, sacados = listOf("s")))).containsExactly("s")
            assertThat(vigia.pregunta(90_000, lista(90_000, sacados = listOf("s")))).isEmpty()
        }
    }

    @Test
    fun siAlSacarElPapelDeSalidaTruenaTambienSeAvisaYa() = runTest {
        conPapel(sinPapel)
        coEvery { folios.reclamarImpresion("v1", "s") } throws IllegalStateException("tronó")
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            assertThat(vigia.pregunta(0)).containsExactly("s")
        }
    }

    @Test
    fun deLoQueNoEsDeSalidaSoloAvisaLaQueLoAbrio() = runTest {
        conPapel(sinPapel)
        conVigia { vigia ->
            for (ms in listOf(0L, 150_000L, 400_000L)) {
                val normal = pagina(
                    porPagar = emptyList(), porEntregar = listOf(cobrado("s")), serverTime = ocho45.plusMillis(ms),
                    comandas = listOf(ComandaPorImprimir("s", "Ws")),
                )
                assertWithMessage("$ms ms").that(vigia.pregunta(ms, Result.success(normal))).isEmpty()
            }
            intentosDePapel(2)
            for (ms in listOf(600_000L, 645_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
        }
    }

    @Test
    fun entendidoEsParaSiempreEnEsaTerminal() = runTest {
        conPapel(sinPapel)
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            assertThat(vigia.pregunta(0)).containsExactly("s")
            vigia.descartarComandasSinSalir(vigia.franja())
            assertThat(vigia.franja()).isEmpty()

            assertThat(vigia.pregunta(180_000)).isEmpty() // a los 3 min lo vuelve a intentar, y vuelve a fallar
            intentosDePapel(2)
            assertThat(vigia.pregunta(210_000)).isEmpty()
            assertThat(vigia.pregunta(240_000, sinRed)).isEmpty()
        }
    }

    @Test
    fun entendidoSinRedNoRegresaCuandoElServidorVuelveYLoSueltaTarde() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0, sinRed)
            assertThat(vigia.pregunta(150_000, sinRed)).containsExactly("s")
            vigia.descartarComandasSinSalir(vigia.franja())
            assertThat(vigia.pregunta(180_000, sinRed)).isEmpty()
            // El caído era el SERVIDOR: al volver todavía lo trae esperando, y después lo suelta.
            assertThat(vigia.pregunta(210_000, lista(210_000, sueltos = false))).isEmpty()
            for (ms in listOf(220_000L, 270_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
            for (ms in listOf(280_000L, 330_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
        }
    }

    @Test
    fun elCobradoAquiSeAvisaYaYSuEntendidoTampocoRegresa() = runTest {
        conVigia { vigia ->
            vigia.abiertoAqui("s", "Ws")
            vigia.pregunta(-60_000)
            assertThat(vigia.pregunta(0)).containsExactly("s")
            vigia.descartarComandasSinSalir(vigia.franja())
            for (ms in listOf(30_000L, 150_000L, 400_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
        }
    }

    /** La terminal que no puede sacarlo se espera: mientras tanto, otra lo está sacando. */
    private fun sinPoderSacarloAqui(prepara: () -> Unit) = runTest {
        prepara()
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            for (ms in listOf(0L, 45_000L, 120_000L, 149_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
            assertThat(vigia.pregunta(150_000)).containsExactly("s")
            assertThat(vigia.pregunta(180_000)).containsExactly("s")
            assertThat(vigia.pregunta(210_000, lista(210_000, sacados = listOf("s")))).isEmpty() // salió en otra: se quita sola
        }
    }

    @Test
    fun laQueNoTieneImpresoraLoDiceALosDosMinutosYMedio() = sinPoderSacarloAqui { }

    @Test
    fun laQueTieneUnaSesionSinPermisoLoDiceALosDosMinutosYMedio() = sinPoderSacarloAqui {
        conImpresora()
        coEvery { folios.reclamarImpresion("v1", "s") } returns sinPermiso
    }

    @Test
    fun siOtraLoSacoAntesNuncaSeAvisa() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(60_000)
            for (ms in listOf(90_000L, 150_000L, 400_000L)) {
                assertWithMessage("$ms ms").that(vigia.pregunta(ms, lista(ms, sacados = listOf("s")))).isEmpty()
            }
            for (ms in listOf(600_000L, 645_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
        }
    }

    @Test
    fun laDeJuntoNoAvisaMientrasUnaDormidaSacaOcho() = runTest {
        val ocho = (1..8).map { "p$it" }
        conVigia { vigia ->
            vigia.pregunta(-30_000, lista(-30_000, ocho))
            for (ms in 0L..300_000L step 5_000L) {
                val salieron = ((ms - 39_000) / 6_000).coerceIn(0L, 8L).toInt() // despierta a los 45 s y saca uno cada 6 s
                assertWithMessage("$ms ms").that(vigia.pregunta(ms, lista(ms, ocho, sacados = ocho.take(salieron)))).isEmpty()
            }
        }
    }

    /** Lo último que leyó lo trae esperando, y a su hora ya no puede leer nada. */
    private fun sinListaDesdeAntesDeSuHora(error: Exception) = runTest {
        conPapel(Result.success(Unit))
        val nada = Result.failure<PaginaDeFolios>(error)
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            for (ms in listOf(-30_000L, 0L, 120_000L, 149_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, nada)).isEmpty()
            assertThat(vigia.pregunta(150_000, nada)).containsExactly("s")
            assertThat(vigia.pregunta(180_000, nada)).containsExactly("s")
            assertThat(vigia.pregunta(200_000)).isEmpty() // vuelve, sale el papel aquí y se quita sola
            intentosDePapel(1)
        }
    }

    @Test
    fun sinInternetDesdeAntesDeSuHoraLoDiceALosDosMinutosYMedio() = sinListaDesdeAntesDeSuHora(IOException("sin red"))

    @Test
    fun conElServidorCaidoDesdeAntesDeSuHoraTambien() = sinListaDesdeAntesDeSuHora(BackendHttpException(503, "caído"))

    @Test
    fun conUn4xxDesdeAntesDeSuHoraTambien() = sinListaDesdeAntesDeSuHora(BackendHttpException(403, "sin permiso"))

    @Test
    fun siSeCaeLaRedConElPapelYaPedidoTambienSeDice() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(30_000)
            assertThat(vigia.pregunta(149_999, sinRed)).isEmpty()
            assertThat(vigia.pregunta(150_000, sinRed)).containsExactly("s")
            assertThat(vigia.pregunta(180_000, lista(180_000, sacados = listOf("s")))).isEmpty()
        }
    }

    /** Dormida desde antes de su hora: despierta 15 min después, con el papel todavía sin salir. */
    private val despierta = 900_000L

    @Test
    fun laQueDespiertaTardeSacaSuPapelSinEnseñarLaFranja() = runTest {
        conVigia { vigia ->
            conPapel(Result.success(Unit))
            val franjaAlImprimir = mutableListOf<List<String>>()
            every { impresora.printKitchenTicket(any(), any(), any(), any(), any(), any(), any(), any(), any()) } answers {
                franjaAlImprimir += vigia.franja()
                Result.success(Unit)
            }
            vigia.pregunta(-60_000)
            assertThat(vigia.pregunta(despierta, sinRed)).isEmpty() // su WiFi todavía no conecta
            assertThat(vigia.pregunta(despierta + 30_000)).isEmpty()
            assertThat(franjaAlImprimir).containsExactly(emptyList<String>())
        }
    }

    @Test
    fun laQueDespiertaTardeYNoPuedeSacarloLoDiceALos45Segundos() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            for (ms in listOf(0L, 30_000L, 44_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(despierta + ms)).isEmpty()
            assertThat(vigia.pregunta(despierta + 45_000)).containsExactly("s")
        }
    }

    @Test
    fun laQueDespiertaTardeSinInternetLoDiceALos45SegundosDeNoPoderLeer() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000, sinRed) // un corte que ya pasó no cuenta
            vigia.pregunta(-30_000)
            for (ms in listOf(0L, 30_000L, 44_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(despierta + ms, sinRed)).isEmpty()
            assertThat(vigia.pregunta(despierta + 45_000, sinRed)).containsExactly("s")
        }
    }

    @Test
    fun siNoLoVioEsperarCuentaDesdeQueLoVioPorImprimir() = runTest {
        conVigia { vigia ->
            for (ms in listOf(60_000L, 90_000L, 209_999L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms)).isEmpty()
            assertThat(vigia.pregunta(210_000, sinRed)).containsExactly("s")
        }
    }

    /** «Preparar ya» en otra caja, 50 min antes de su hora, y su papel no sale en ninguna. */
    private fun adelantadaEnOtraCaja(sinRedAlAvisar: Boolean = false, suelta: (Long) -> Result<PaginaDeFolios> = { lista(it, sueltos = true) }) = runTest {
        val seSuelta = -50 * 60_000L
        conVigia { vigia ->
            vigia.pregunta(seSuelta - 30_000)
            for (ms in listOf(0L, 60_000L, 149_999L)) {
                assertWithMessage("$ms ms").that(vigia.pregunta(seSuelta + ms, suelta(seSuelta + ms))).isEmpty()
            }
            val alos150 = seSuelta + 150_000
            assertThat(vigia.pregunta(alos150, if (sinRedAlAvisar) sinRed else suelta(alos150))).containsExactly("s")
            // «Entendido» sigue siendo para siempre, también cuando llega su hora de antes.
            vigia.descartarComandasSinSalir(vigia.franja())
            for (ms in listOf(seSuelta + 180_000, 0L, 150_000L)) {
                assertWithMessage("$ms ms").that(vigia.pregunta(ms, suelta(ms))).isEmpty()
            }
        }
    }

    @Test
    fun laQueSeAdelantoEnOtraCajaCuentaDesdeQueSeSolto() = adelantadaEnOtraCaja()

    @Test
    fun laQueSeAdelantoEnOtraCajaTambienCuentaDesdeAhiSinRed() = adelantadaEnOtraCaja(sinRedAlAvisar = true)

    /** Con más de una página «Por entregar» su fila ya no viene, pero esta terminal la vio esperando. */
    @Test
    fun laQueSeAdelantoYNoVieneEnLaPrimeraPaginaTambien() = adelantadaEnOtraCaja(suelta = ::sinSuFila)

    private fun conElRelojCorrido(desfase: Long, conRed: Boolean) = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000, desfase = desfase)
            vigia.pregunta(0, if (conRed) lista(0) else sinRed, desfase)
            assertThat(vigia.pregunta(149_999, if (conRed) lista(149_999) else sinRed, desfase)).isEmpty()
            assertThat(vigia.pregunta(150_000, if (conRed) lista(150_000) else sinRed, desfase)).containsExactly("s")
        }
    }

    @Test
    fun conSuRelojVeinteMinutosAdelantadoAvisaALaHoraDelServidor() = conElRelojCorrido(20 * 60_000L, conRed = true)

    @Test
    fun conSuRelojVeinteMinutosAtrasadoAvisaALaHoraDelServidor() = conElRelojCorrido(-20 * 60_000L, conRed = true)

    @Test
    fun conSuRelojAdelantadoYSinRedAvisaALaHoraDelServidor() = conElRelojCorrido(20 * 60_000L, conRed = false)

    @Test
    fun conSuRelojAtrasadoYSinRedAvisaALaHoraDelServidor() = conElRelojCorrido(-20 * 60_000L, conRed = false)

    /** Alguien la marcó «Listo»: el SERVIDOR sigue pidiendo su papel. */
    private fun yaLista(ms: Long) = lista(ms).map { p -> p.copy(porEntregar = p.porEntregar.map { it.copy(estado = "READY") }) }

    @Test
    fun laQueYaEstaListaNoSeAvisa() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            for (ms in listOf(60_000L, 150_000L, 400_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, yaLista(ms))).isEmpty()
            assertThat(vigia.pregunta(450_000, sinRed)).isEmpty()
        }
    }

    @Test
    fun alMarcarlaListaLaFranjaSeQuita() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            assertThat(vigia.pregunta(150_000)).containsExactly("s")
            assertThat(vigia.pregunta(180_000, yaLista(180_000))).isEmpty()
            assertThat(vigia.pregunta(400_000, yaLista(400_000))).isEmpty()
        }
    }

    @Test
    fun laQueSeCobroAquiYYaEstaListaTampocoSeAvisaNiSiSuPapelFalla() = runTest {
        conPapel(sinPapel)
        conVigia { vigia ->
            vigia.abiertoAqui("s", "Ws")
            vigia.pregunta(-60_000)
            assertThat(vigia.pregunta(0)).containsExactly("s")
            assertThat(vigia.pregunta(30_000, yaLista(30_000))).isEmpty()
            assertThat(vigia.pregunta(180_000, yaLista(180_000))).isEmpty() // a los 3 min lo vuelve a intentar, y vuelve a fallar
            intentosDePapel(2)
        }
    }

    /** Lo demás sigue igual: un pagado en línea que se abrió aquí y no es de salida se avisa aunque ya esté «Listo». */
    @Test
    fun laListaQueNoEsDeSalidaSeAvisaComoHoy() = runTest {
        conVigia { vigia ->
            vigia.abiertoAqui("s", "Ws")
            val normal = pagina(
                porPagar = emptyList(), porEntregar = listOf(cobrado("s", estado = "READY")), serverTime = ocho45,
                comandas = listOf(ComandaPorImprimir("s", "Ws")),
            )
            assertThat(vigia.pregunta(0, Result.success(normal))).containsExactly("s")
        }
    }

    @Test
    fun laDevueltaCompletaQueEsperaNuncaSeAvisa() = runTest {
        fun devuelta(ms: Long) = Result.success(
            pagina(porPagar = emptyList(), porEntregar = listOf(espera("s", sale = null)), serverTime = ocho45.plusMillis(ms)),
        )
        conVigia { vigia ->
            vigia.pregunta(-60_000) // la vio antes de que la devolvieran
            for (ms in listOf(-30_000L, 150_000L, 400_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, devuelta(ms))).isEmpty()
            for (ms in listOf(600_000L, 645_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
        }
    }

    @Test
    fun alCerrarSesionSeOlvidaTodoTambienElEntendido() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000, lista(-60_000, listOf("s", "t")))
            vigia.pregunta(0, sinRed)
            assertThat(vigia.pregunta(150_000, sinRed)).containsExactly("s", "t")
            vigia.descartarComandasSinSalir(listOf("t"))
            sesion = false
            assertThat(vigia.pregunta(160_000)).isEmpty()

            sesion = true
            for (ms in listOf(170_000L, 215_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
            // Con red se vuelve a contar desde que los ve.
            assertThat(vigia.pregunta(220_000, lista(220_000, listOf("s", "t")))).isEmpty()
            assertThat(vigia.pregunta(369_999, lista(369_999, listOf("s", "t")))).isEmpty()
            assertThat(vigia.pregunta(370_000, lista(370_000, listOf("s", "t")))).containsExactly("s", "t")
        }
    }

    @Test
    fun alCambiarDeSucursalSeOlvidaTodo() = runTest {
        sistemaDeTurnos = false
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            every { storage.getVenueId() } returns "v2"
            every { storage.getRecuadroPorPagarVisto("v2") } returns false
            coEvery { folios.listar("v2", any(), any()) } coAnswers { cabeceras += true; respuesta() }
            for (ms in listOf(150_000L, 195_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
        }
    }

    @Test
    fun variasALaVezSonUnaFranjaYUnEntendido() = runTest {
        val tres = listOf("p1", "p2", "p3")
        conVigia { vigia ->
            vigia.pregunta(-60_000, lista(-60_000, tres))
            vigia.pregunta(0, lista(0, tres))
            vigia.pregunta(150_000, lista(150_000, tres))
            assertThat(avisoDeComandasSinSalir(vigia.estado.value.comandasSinSalir))
                .isEqualTo("Las comandas de los pedidos Wp1, Wp2 y Wp3 no salieron en esta terminal: avísale a cocina")
            vigia.descartarComandasSinSalir(vigia.franja())
            assertThat(vigia.pregunta(180_000, lista(180_000, tres))).isEmpty()
        }
    }

    @Test
    fun loQueSalioAquiNoSeAvisaAunqueSeCaigaLaRedEnseguida() = runTest {
        conPapel(Result.success(Unit))
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            intentosDePapel(1)
            assertThat(vigia.pregunta(150_000, sinRed)).isEmpty() // lo último leído todavía lo traía por imprimir
        }
    }

    /** Sale el papel y la red se cae justo entonces: [perdida] es lo que le pasa a la confirmación. */
    private fun saleUnaVezAunqueSePierdaLaConfirmacion(perdida: Result<Boolean>) = runTest {
        conPapel(Result.success(Unit))
        var contesta = perdida
        val listasAntesDeConfirmar = mutableListOf<Int>()
        coEvery { folios.confirmarImpresion("v1", "s") } answers { listasAntesDeConfirmar += cabeceras.size; contesta }
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            intentosDePapel(1)
            vigia.pregunta(30_000, sinRed)
            assertThat(listasAntesDeConfirmar).hasSize(2)

            // El SERVIDOR no se enteró: a los 90 s se vence el reclamo y la vuelve a pedir. Aquí ya salió.
            assertThat(vigia.pregunta(90_000)).isEmpty()
            coVerify(exactly = 2) { folios.reclamarImpresion("v1", "s") }
            intentosDePapel(1)

            // Con respuesta: se confirma antes de leer la lista, y ya no se insiste.
            contesta = Result.success(true)
            val listas = cabeceras.size
            val confirmaciones = listasAntesDeConfirmar.size
            vigia.pregunta(120_000, lista(120_000, sacados = listOf("s")))
            assertThat(listasAntesDeConfirmar.drop(confirmaciones)).containsExactly(listas)
            vigia.pregunta(150_000, lista(150_000, sacados = listOf("s")))
            assertThat(listasAntesDeConfirmar).hasSize(confirmaciones + 1)
            intentosDePapel(1)
        }
    }

    @Test
    fun siSeCaeLaRedAlConfirmarSaleUnSoloPapel() = saleUnaVezAunqueSePierdaLaConfirmacion(Result.failure(IOException("sin red")))

    @Test
    fun siElServidorTruenaAlConfirmarSaleUnSoloPapel() =
        saleUnaVezAunqueSePierdaLaConfirmacion(Result.failure(BackendHttpException(statusCode = 503, message = "HTTP 503")))

    @Test
    fun siLoApartaOtraQueTampocoPuedeSeEscondeYRegresaSinVolverAContar() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            assertThat(vigia.pregunta(150_000)).containsExactly("s")
            assertThat(vigia.pregunta(180_000, lista(180_000, sacados = listOf("s")))).isEmpty()
            assertThat(vigia.pregunta(240_000)).containsExactly("s")
        }
    }

    private fun sinSuFila(ms: Long) = Result.success(
        pagina(porPagar = emptyList(), serverTime = ocho45.plusMillis(ms), comandas = listOf(ComandaPorImprimir("s", "Ws"))),
    )

    /** Con más de una página «Por entregar» su fila no viene: el pedido se lee por su camino, y ahí dice que es de salida. */
    @Test
    fun elDeSalidaQueNoVieneEnLaPrimeraPaginaTambienSeAvisa() = runTest {
        conPapel(sinPapel)
        coEvery { folios.leerPedido("v1", "s") } returns Result.success(cobrado("s").copy(esDeSalida = true))
        conVigia { vigia ->
            assertThat(vigia.pregunta(0, sinSuFila(0))).containsExactly("s")
            vigia.descartarComandasSinSalir(vigia.franja())
            for (ms in listOf(180_000L, 400_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinSuFila(ms))).isEmpty()
        }
    }

    @Test
    fun elQueNoVieneEnLaPrimeraPaginaYYaEstaListoNoSeAvisa() = runTest {
        conPapel(sinPapel)
        coEvery { folios.leerPedido("v1", "s") } returns Result.success(cobrado("s", estado = "READY").copy(esDeSalida = true))
        conVigia { vigia ->
            assertThat(vigia.pregunta(0, sinSuFila(0))).isEmpty()
            intentosDePapel(1)
        }
    }

    @Test
    fun soloRecuerdaLosUltimosDoscientos() = runTest {
        conVigia { vigia ->
            vigia.pregunta(-60_000)
            vigia.pregunta(0)
            assertThat(vigia.pregunta(150_000)).containsExactly("s")
            vigia.descartarComandasSinSalir(vigia.franja())
            for (otros in listOf("a", "b")) vigia.pregunta(160_000, lista(160_000, (1..100).map { "$otros$it" }, sueltos = false))
            assertThat(vigia.pregunta(170_000)).isEmpty() // ya no se acuerda: cuenta desde aquí
            assertThat(vigia.pregunta(320_000)).containsExactly("s")
        }
    }

    // endregion

    // region — hz:be9ff982:D1 (N86, 24-dic): «Ya llegó» de uno que la clienta ya pagó, y la red se corta antes de que salga su comanda

    /** Lo que contesta el SERVIDOR [ms] después de las 8:45: los [ids] ya llegaron, y de [pide] nadie ha sacado el papel. */
    private fun llegaron(ms: Long, ids: List<String>, pide: List<String> = ids) = Result.success(
        pagina(
            porPagar = emptyList(), porEntregar = ids.map { cobrado(it).copy(necesitaImprimir = it in pide) }, serverTime = ocho45.plusMillis(ms),
            comandas = pide.map { ComandaPorImprimir(it, "W$it") },
        ),
    )

    /** «Pedidos por pagar» de verdad, con impresora y a las 8:45. En [prueba], `yaLlego(id, lista)` lo toca, y [lista] es la que se lee enseguida. */
    private fun conYaLlego(prueba: suspend (VigiaDeFolios, yaLlego: suspend (String, Result<PaginaDeFolios>) -> Unit) -> Unit) = runTest {
        conPapel(Result.success(Unit))
        conVigia { vigia ->
            vigia.pregunta(0, llegaron(0, emptyList()))
            Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
            try {
                val vm = pantalla(vigia)
                prueba(vigia) { id, lista ->
                    coEvery { folios.yaLlegoPagado("v1", id, null) } answers {
                        respuesta = { lista }
                        ResultadoYaLlego.Entregar(id, "W$id", enCero = false)
                    }
                    vm.yaLlego(guardado(id).copy(guardadoId = null, orderId = id, pagado = true))
                    coVerify(exactly = 1) { folios.yaLlegoPagado("v1", id, null) }
                }
            } finally {
                soltarMain()
            }
        }
    }

    @Test
    fun siLaRedSeCortaTrasYaLlegoSeAvisaPasadaLaEspera() = conYaLlego { vigia, yaLlego ->
        yaLlego("s", sinRed)
        assertThat(vigia.pregunta(44_999, sinRed)).isEmpty()
        assertThat(vigia.pregunta(45_000, sinRed)).containsExactly("s")
        assertThat(vigia.pregunta(90_000, sinRed)).containsExactly("s")
        assertThat(vigia.estado.value.comandasSinSalir).containsExactly(ComandaPorImprimir("s", "Ws"))
        intentosDePapel(0)
    }

    @Test
    fun siNoHuboRedParaReclamarloTambienSeAvisa() = conYaLlego { vigia, yaLlego ->
        coEvery { folios.reclamarImpresion("v1", "s") } returns Result.failure(IOException("sin red"))
        yaLlego("s", llegaron(0, listOf("s")))
        // La espera corre desde que no se puede leer la lista, no desde «Ya llegó».
        assertThat(vigia.pregunta(1_000, sinRed)).isEmpty()
        assertThat(vigia.pregunta(45_999, sinRed)).isEmpty()
        assertThat(vigia.pregunta(46_000, sinRed)).containsExactly("s")
        intentosDePapel(0)
    }

    @Test
    fun alVolverLaRedSaleUnaVezYElAvisoSeQuita() = conYaLlego { vigia, yaLlego ->
        yaLlego("s", sinRed)
        assertThat(vigia.pregunta(45_000, sinRed)).containsExactly("s")
        vigia.pregunta(60_000, llegaron(60_000, listOf("s")))
        assertThat(vigia.pregunta(90_000, llegaron(90_000, listOf("s"), pide = emptyList()))).isEmpty()
        for (ms in listOf(100_000L, 200_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
        intentosDePapel(1)
    }

    @Test
    fun conEntendidoElDeYaLlegoNoRegresa() = conYaLlego { vigia, yaLlego ->
        yaLlego("s", sinRed)
        assertThat(vigia.pregunta(45_000, sinRed)).containsExactly("s")
        vigia.descartarComandasSinSalir(vigia.franja())
        for (ms in listOf(60_000L, 400_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).isEmpty()
    }

    /** Ninguna lista lo dijo todavía: que el primero ya salió sólo lo sabe esta terminal. */
    @Test
    fun enElCorteNoSeAvisaDelQueYaSalioAqui() = conYaLlego { vigia, yaLlego ->
        yaLlego("s", llegaron(0, listOf("s")))
        intentosDePapel(1)
        yaLlego("t", sinRed)
        for (ms in listOf(45_000L, 7_200_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).containsExactly("t")
    }

    @Test
    fun enElCorteNoSeAvisaDelQueLaListaYaNoPide() = conYaLlego { vigia, yaLlego ->
        coEvery { folios.reclamarImpresion("v1", "s") } returns Result.success(ReclamoDeComanda(false)) // la está sacando otra
        yaLlego("s", llegaron(0, listOf("s")))
        assertThat(vigia.pregunta(30_000, llegaron(30_000, listOf("s"), pide = emptyList()))).isEmpty()
        yaLlego("t", sinRed)
        for (ms in listOf(75_000L, 7_200_000L)) assertWithMessage("$ms ms").that(vigia.pregunta(ms, sinRed)).containsExactly("t")
        intentosDePapel(0)
    }

    @Test
    fun siLaRedVuelveAntesDeLaEsperaEseYaNoSeAvisa() = conYaLlego { vigia, yaLlego ->
        yaLlego("s", sinRed)
        assertThat(vigia.pregunta(30_000, llegaron(30_000, listOf("s")))).isEmpty()
        intentosDePapel(1)
        yaLlego("t", sinRed)
        assertThat(vigia.pregunta(74_999, sinRed)).isEmpty()
        assertThat(vigia.pregunta(75_000, sinRed)).containsExactly("t")
    }

    @Test
    fun laListaQueSePidioAntesDeQueLlegaraNoLoDaPorSalido() = conYaLlego { vigia, yaLlego ->
        val vieja = CompletableDeferred<Result<PaginaDeFolios>>()
        respuesta = { vieja.await() }
        vigia.sondearYa()
        hora += 1_000
        yaLlego("s", sinRed)
        vieja.complete(llegaron(0, emptyList()))
        assertThat(vigia.pregunta(45_999, sinRed)).isEmpty()
        assertThat(vigia.pregunta(46_000, sinRed)).containsExactly("s")
    }

    /** De «t» no se sabe si entró: la pantalla ya pidió tocarlo otra vez. */
    @Test
    fun conLaRespuestaPerdidaNoSeAvisa() = conYaLlego { vigia, yaLlego ->
        val perdida = CompletableDeferred<ResultadoYaLlego>()
        coEvery { folios.yaLlegoPagado("v1", "t", null) } coAnswers { perdida.await() }
        pantalla(vigia).yaLlego(guardado("t").copy(guardadoId = null, orderId = "t", pagado = true))
        yaLlego("s", sinRed)
        perdida.complete(ResultadoYaLlego.SinRespuesta)
        assertThat(vigia.pregunta(45_000, sinRed)).containsExactly("s")
    }

    // endregion
}
