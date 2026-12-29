package com.jaac.avoqado_tpv.features.tables.presentation

import com.jaac.avoqado_tpv.soltarMain
import com.google.common.truth.Truth.assertThat
import com.jaac.avoqado_tpv.core.util.DeviceInfoManager
import com.jaac.avoqado_tpv.features.permissions.data.repository.PermissionsRepository
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncIntentTypes
import com.jaac.avoqado_tpv.features.tables.data.sync.SyncOutbox
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * `QuarantineSheet` — cuarentena visible (Plan C, Task 9). Literal del plan
 * (`labelFor`, el ciclo load/dismiss) más la cobertura que pide el enunciado
 * explícito de la tarea:
 *
 * - un intent `REJECTED` aparece en cuarentena
 * - un intent `RETRY` NUNCA aparece (se queda `PENDING`) — la prueba de
 *   contrato completa vive en `SyncOutboxTest.un_intent_RETRY_se_queda_PENDING_y_no_se_pierde`
 *   (instrumented, Room real: ahí es donde `RETRY` físicamente no se
 *   persiste como fila rechazada); aquí se cubre el límite de ESTE
 *   ViewModel — su ÚNICA fuente de datos es [SyncOutbox.rejectedIntents],
 *   así que si el outbox no expone un RETRY, este ViewModel no tiene forma
 *   de mostrarlo por accidente.
 * - un tipo de intent desconocido se muestra (reportable), nunca se pierde
 *   en silencio ni truena
 * - la acción de recuperación ("Marcar resuelta" → [QuarantineViewModel.dismiss])
 *   hace lo correcto: llama al outbox con el id correcto, recarga después, y
 *   es un no-op seguro si se invoca antes de cualquier [QuarantineViewModel.load]
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuarantineViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val outbox = mockk<SyncOutbox>()
    private val deviceInfoManager = mockk<DeviceInfoManager>()
    private val permissionsRepository = mockk<PermissionsRepository>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        clearMocks(outbox, deviceInfoManager, permissionsRepository)
        // MANAGER+ por defecto en la mayoría de los tests existentes — solo
        // el bloque de gate de rol (más abajo) sobre-escribe esto a `false`.
        coEvery { permissionsRepository.hasPermission("payments:refund") } returns true
    }

    @After
    fun tearDown() {
        soltarMain()
    }

    private fun createViewModel(): QuarantineViewModel = QuarantineViewModel(
        outbox = outbox,
        deviceInfoManager = deviceInfoManager,
        permissionsRepository = permissionsRepository,
        secureStorage = io.mockk.mockk(relaxed = true),
    )

    private fun rejected(
        type: String,
        id: String = "intent-1",
        errorCode: String? = "TABLE_OWNED_BY_OTHER",
        message: String? = null,
    ) = SyncOutbox.RejectedIntent(id = id, type = type, errorCode = errorCode, message = message, createdAt = 1_000L)

    // region — labelFor: literal del plan

    @Test
    fun cada_tipo_de_intent_tiene_etiqueta_en_espanol() {
        // Un mesero no puede accionar sobre "ADD_ITEMS".
        assertThat(labelFor("OPEN_TABLE")).isEqualTo("Abrir mesa")
        assertThat(labelFor("ADD_ITEMS")).isEqualTo("Enviar ronda")
        assertThat(labelFor("PAY_CASH")).isEqualTo("Cobro en efectivo")
        assertThat(labelFor("CLEAR_TABLE")).isEqualTo("Liberar mesa")
        // hz:9a3fa1e1:D4: se llaman igual que el botón que el mesero tocó en la cuenta.
        assertThat(labelFor("SPLIT_ORDER")).isEqualTo("Separar cuenta")
        assertThat(labelFor("MERGE_ORDERS")).isEqualTo("Juntar cuentas")
        assertThat(labelFor("MOVE_ORDER")).isEqualTo("Mover a otra mesa")
        assertThat(labelFor("ASSIGN_ORDER")).isEqualTo("Cambiar mesero")
    }

    @Test
    fun todo_tipo_conocido_tiene_etiqueta() {
        // Un tipo nuevo del server sin etiqueta sale como texto crudo en pantalla.
        SyncIntentTypes.ALL.forEach { tipo ->
            assertThat(labelFor(tipo)).isNotEqualTo(tipo)
        }
    }

    @Test
    fun un_tipo_de_intent_no_reconocido_se_muestra_en_vez_de_perderse() {
        // El server puede agregar un 15o tipo mañana — labelFor NUNCA debe
        // tronar ni regresar texto vacío; el tipo crudo queda visible para
        // que sea reportable, en vez de esconderse detrás de un genérico.
        val label = labelFor("UN_TIPO_QUE_TODAVIA_NO_EXISTE")
        assertThat(label).isNotEmpty()
        assertThat(label).contains("UN_TIPO_QUE_TODAVIA_NO_EXISTE")
    }

    // endregion

    // region — resolutionHintFor: nunca el errorCode crudo, siempre algo accionable

    @Test
    fun cada_errorCode_REJECTED_conocido_tiene_guia_en_espanol_no_el_codigo_crudo() {
        val knownRejectedCodes = listOf(
            "TABLE_OWNED_BY_OTHER",
            "STALE_DEVICE_SEQUENCE",
            "ACTOR_MISMATCH",
            "PERMISSION_DENIED",
            "ORDER_NOT_FOUND",
            "ITEMS_NOT_RESOLVED",
            "INVALID_PAYLOAD",
            "FEATURE_LOCKED",
            "OUTCOME_UNKNOWN",
            "UNKNOWN_INTENT_TYPE",
        )
        knownRejectedCodes.forEach { code ->
            val hint = resolutionHintFor(code, SyncIntentTypes.OPEN_TABLE)
            assertThat(hint).isNotEqualTo(code)
            assertThat(hint).isNotEmpty()
        }
    }

    @Test
    fun sin_errorCode_un_PAY_CASH_rechazado_avisa_que_el_efectivo_sigue_en_caja() {
        // El dinero YA está en la mano del mesero — la guía tiene que decirlo
        // explícito, nunca un genérico que suene a que el efectivo se perdió.
        val hint = resolutionHintFor(errorCode = null, type = SyncIntentTypes.PAY_CASH)
        assertThat(hint).contains("efectivo")
        assertThat(hint).contains("caja")
    }

    @Test
    fun sin_errorCode_una_accion_que_no_es_PAY_CASH_da_guia_generica() {
        val hint = resolutionHintFor(errorCode = null, type = SyncIntentTypes.ADD_ITEMS)
        assertThat(hint).isNotEmpty()
        assertThat(hint).doesNotContain("efectivo")
    }

    /** hz:14c40593:D5: «Revísala y repítela a mano» invitaba a separar otra vez una cuenta ya cobrada. */
    @Test
    fun D5_separar_rechazado_dice_donde_quedo_lo_que_se_agrego_y_se_cobro() {
        listOf(null, "ORDER_CANCEL_BLOCKED_BY_TERMINAL_CHARGE", "ITEMS_NOT_RESOLVED").forEach { codigo ->
            assertThat(resolutionHintFor(codigo, SyncIntentTypes.SPLIT_ORDER)).isEqualTo("Lo que agregaste y cobraste se quedó en la cuenta original.")
        }
        assertThat(resolutionHintFor("OUTCOME_UNKNOWN", SyncIntentTypes.SPLIT_ORDER)).contains("no confirmó")
        assertThat(resolutionHintFor("ITEMS_NOT_RESOLVED", SyncIntentTypes.SPLIT_BY_SEAT)).contains("Revisa las dos cuentas")
    }

    @Test
    fun D6_una_ronda_rechazada_dice_que_hay_que_volver_a_capturarla() {
        listOf(null, "ORDER_NOT_FOUND", "BUSINESS_RULE").forEach { codigo ->
            assertThat(resolutionHintFor(codigo, SyncIntentTypes.ADD_ITEMS)).contains("vuelve a capturarlos")
        }
        assertThat(resolutionHintFor("ORDER_NOT_FOUND", SyncIntentTypes.CLEAR_TABLE)).contains("ya se cerró")
    }

    @Test
    fun nab0e38e_un_Liberar_mesa_rechazado_por_saldo_dice_que_la_mesa_se_libera_sola_si_ya_se_cobro() {
        val hint = resolutionHintFor(errorCode = "BUSINESS_RULE", type = SyncIntentTypes.CLEAR_TABLE)
        assertThat(hint).contains("se libera sola")
        assertThat(hint).contains("márcala como resuelta")
        // TABLE_OWNED_BY_OTHER conserva su propia guía.
        assertThat(resolutionHintFor("TABLE_OWNED_BY_OTHER", SyncIntentTypes.CLEAR_TABLE)).contains("Otro mesero")
    }

    @Test
    fun D49_la_guia_del_Liberar_mesa_rechazado_dice_que_sola_solo_si_no_tiene_otra_cuenta_abierta() {
        val hint = resolutionHintFor(errorCode = "BUSINESS_RULE", type = SyncIntentTypes.CLEAR_TABLE)
        assertThat(hint).contains("no tiene otra cuenta abierta")
        // Codex r1 #7: sin mandar a cobrar «lo que falta»: la mesa pudo quedar con la cuenta del siguiente cliente.
        assertThat(hint).doesNotContain("cobra")
    }

    /** hz:ece191fe:D1: el SERVIDOR empieza once motivos con la clave de la acción, y la leía el mesero. */
    @Test
    fun el_motivo_sale_sin_la_clave_interna_de_la_accion() {
        assertThat(describirMotivo(SyncIntentTypes.PAY_CASH, "PAY_CASH: el turno o la terminal no pertenecen a este negocio"))
            .isEqualTo("El turno o la terminal no pertenecen a este negocio")
        assertThat(describirMotivo(SyncIntentTypes.PAY_CASH, "El cobro ya no cabe: faltan $20")).isEqualTo("El cobro ya no cabe: faltan $20")
    }

    @Test
    fun D49_el_motivo_en_ingles_del_Liberar_mesa_con_saldo_sale_en_espanol_y_lo_demas_pasa_igual() {
        assertThat(describirMotivo(SyncIntentTypes.CLEAR_TABLE, "Cannot clear table with unpaid order ORD-1042"))
            .isEqualTo("La mesa sigue ocupada: la cuenta ORD-1042 todavía debe.")
        assertThat(describirMotivo(SyncIntentTypes.CLEAR_TABLE, "Cannot clear table with unpaid order"))
            .isEqualTo("La mesa sigue ocupada: la cuenta todavía debe.")
        // Otro tipo, u otro texto: tal cual.
        assertThat(describirMotivo(SyncIntentTypes.ADD_ITEMS, "Cannot clear table with unpaid order ORD-1"))
            .isEqualTo("Cannot clear table with unpaid order ORD-1")
        assertThat(describirMotivo(SyncIntentTypes.CLEAR_TABLE, "Otro motivo")).isEqualTo("Otro motivo")
        assertThat(describirMotivo(SyncIntentTypes.CLEAR_TABLE, null)).isNull()
    }

    @Test
    fun D4_la_ronda_rechazada_no_sale_en_ingles_ni_con_ids() {
        assertThat(describirMotivo(SyncIntentTypes.ADD_ITEMS, "Cannot add items to a paid order")).isEqualTo("Esta cuenta ya está cobrada.")
        assertThat(describirMotivo(SyncIntentTypes.ADD_ITEMS, "Products not found or do not belong to this venue: cmx9xpv0b027iwa4gqkzt3e6a"))
            .isEqualTo("Un producto de esta ronda ya no está en el menú.")
    }

    /** hz:14c40593:D5: el texto del SERVIDOR manda a «Fusionar cuentas», que en la terminal se llama «Juntar cuentas». */
    @Test
    fun D5_deshacer_rechazado_porque_la_cuenta_cambio_manda_a_Juntar_cuentas() {
        val delServidor = "La cuenta cambió después de separar. Para unirlas usa «Fusionar cuentas»: se quedan los importes de ahora."
        assertThat(describirMotivo(SyncIntentTypes.MERGE_ORDERS, delServidor))
            .isEqualTo("La cuenta cambió después de separar. Para unirlas usa «Juntar cuentas»: se quedan los importes de ahora.")
        assertThat(describirMotivo(SyncIntentTypes.MERGE_ORDERS, "La cuenta origen ya está cerrada")).isEqualTo("La cuenta origen ya está cerrada")
    }

    @Test
    fun d2_el_rechazo_por_ambito_dice_en_llano_solo_lo_que_se_sabe() {
        assertThat(describirMotivo(SyncIntentTypes.APPLY_DISCOUNT, "Solo descuentos de orden aplican a la cuenta completa"))
            .isEqualTo("El descuento no estaba en la cuenta cuando la terminal intentó sincronizarlo. Revisa la cuenta antes de darlo otra vez.")
        // Otro motivo del mismo tipo: tal cual.
        assertThat(describirMotivo(SyncIntentTypes.APPLY_DISCOUNT, "Descuento vencido")).isEqualTo("Descuento vencido")
    }

    // endregion

    // region — load/dismiss: literal del plan + no-op seguro

    @Test
    fun un_rechazo_no_desaparece_hasta_que_el_mesero_lo_descarta() = runTest {
        coEvery { outbox.rejectedIntents(any()) } returns listOf(rejected("ADD_ITEMS"))
        coEvery { outbox.dismissRejected(any(), any()) } returns true
        val viewModel = createViewModel()

        viewModel.load("venue-a")
        assertThat(viewModel.state.value.items).hasSize(1)

        viewModel.dismiss("intent-1")
        coVerify { outbox.dismissRejected("venue-a", "intent-1") }
    }

    @Test
    fun un_rechazo_cargado_se_traduce_a_etiqueta_y_guia_nunca_al_codigo_crudo() = runTest {
        coEvery { outbox.rejectedIntents(any()) } returns listOf(
            rejected(type = "PAY_CASH", id = "intent-2", errorCode = "OUTCOME_UNKNOWN", message = "server timeout"),
        )
        val viewModel = createViewModel()

        viewModel.load("venue-a")

        val item = viewModel.state.value.items.single()
        assertThat(item.label).isEqualTo("Cobro en efectivo")
        assertThat(item.resolutionHint).isNotEqualTo("OUTCOME_UNKNOWN")
        assertThat(item.resolutionHint).isNotEmpty()
        // El mensaje crudo del server SÍ se conserva (contexto adicional),
        // pero nunca reemplaza la guía accionable — ambos coexisten.
        assertThat(item.message).isEqualTo("server timeout")
    }

    @Test
    fun un_intent_RETRY_nunca_aparece_porque_el_outbox_no_lo_expone_como_rechazo() = runTest {
        // RETRY (VERSION_CONFLICT, hoy el único) NUNCA se persiste como
        // REJECTED (ver SyncOutbox.applyAck) — su única fuente de datos
        // (rejectedIntents) por diseño jamás lo devuelve. Simula el caso
        // real: solo hay un intent en RETRY pendiente, cero rechazos.
        coEvery { outbox.rejectedIntents(any()) } returns emptyList()
        val viewModel = createViewModel()

        viewModel.load("venue-a")

        assertThat(viewModel.state.value.items).isEmpty()
    }

    @Test
    fun dismiss_antes_de_cualquier_load_es_no_op_seguro() = runTest {
        // Defiende contra un tap fantasma de la UI (p.ej. recomposición rara)
        // antes de que la pantalla termine de cargar — nunca debe llamar al
        // outbox con un venueId adivinado o vacío.
        val viewModel = createViewModel()

        viewModel.dismiss("intent-1")

        coVerify(exactly = 0) { outbox.dismissRejected(any(), any()) }
    }

    @Test
    fun dismiss_recarga_la_lista_para_que_el_item_descartado_desaparezca() = runTest {
        // Primera carga: 1 rechazo. Tras dismiss, el mock ya no lo devuelve
        // (como pasaría de verdad tras el DELETE) — dismiss() debe recargar,
        // no confiar en un borrado optimista local.
        coEvery { outbox.rejectedIntents("venue-a") } returns listOf(rejected("ADD_ITEMS"))
        coEvery { outbox.dismissRejected(any(), any()) } returns true
        val viewModel = createViewModel()
        viewModel.load("venue-a")
        assertThat(viewModel.state.value.items).hasSize(1)

        coEvery { outbox.rejectedIntents("venue-a") } returns emptyList()
        viewModel.dismiss("intent-1")

        assertThat(viewModel.state.value.items).isEmpty()
        coVerify(exactly = 2) { outbox.rejectedIntents("venue-a") } // carga inicial + recarga tras dismiss
    }

    @Test
    fun load_sin_argumento_resuelve_el_venue_de_esta_terminal() = runTest {
        every { deviceInfoManager.getVenueId() } returns "venue-terminal"
        coEvery { outbox.rejectedIntents("venue-terminal") } returns listOf(rejected("OPEN_TABLE"))
        val viewModel = createViewModel()

        viewModel.load()

        assertThat(viewModel.state.value.items).hasSize(1)
        coVerify { outbox.rejectedIntents("venue-terminal") }
    }

    @Test
    fun load_sin_argumento_sin_venue_configurado_no_llama_al_outbox() = runTest {
        every { deviceInfoManager.getVenueId() } returns null
        val viewModel = createViewModel()

        viewModel.load()

        coVerify(exactly = 0) { outbox.rejectedIntents(any()) }
        assertThat(viewModel.state.value.items).isEmpty()
    }

    // endregion

    // region — gate de rol de dismiss (paridad Android, Hallazgo #3 2026-08-06):
    // resolver un rechazo puede ser dinero (PAY_CASH), así que solo
    // MANAGER+ (`payments:refund`) puede descartarlo — mismo permiso que
    // gatea reembolsos.

    @Test
    fun canResolve_refleja_el_permiso_payments_refund_del_backend() = runTest {
        coEvery { permissionsRepository.hasPermission("payments:refund") } returns true
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.canResolve).isTrue()
    }

    @Test
    fun sin_permiso_payments_refund_canResolve_es_falso() = runTest {
        coEvery { permissionsRepository.hasPermission("payments:refund") } returns false
        val viewModel = createViewModel()

        assertThat(viewModel.state.value.canResolve).isFalse()
    }

    @Test
    fun un_WAITER_sin_permiso_no_puede_descartar_un_rechazo() = runTest {
        // Dinero-adyacente: PAY_CASH rechazado significa "el efectivo sigue
        // en caja" — un mesero no debe poder hacerlo desaparecer sin que un
        // gerente lo revise primero.
        coEvery { permissionsRepository.hasPermission("payments:refund") } returns false
        coEvery { outbox.rejectedIntents(any()) } returns listOf(rejected("PAY_CASH"))
        val viewModel = createViewModel()
        viewModel.load("venue-a")
        assertThat(viewModel.state.value.items).hasSize(1)

        viewModel.dismiss("intent-1")

        coVerify(exactly = 0) { outbox.dismissRejected(any(), any()) }
        // El item SIGUE visible — nunca desaparece sin autorización.
        assertThat(viewModel.state.value.items).hasSize(1)
    }

    @Test
    fun un_MANAGER_con_permiso_SI_puede_descartar_un_rechazo() = runTest {
        coEvery { permissionsRepository.hasPermission("payments:refund") } returns true
        coEvery { outbox.rejectedIntents(any()) } returns listOf(rejected("PAY_CASH"))
        coEvery { outbox.dismissRejected(any(), any()) } returns true
        val viewModel = createViewModel()
        viewModel.load("venue-a")

        viewModel.dismiss("intent-1")

        coVerify(exactly = 1) { outbox.dismissRejected("venue-a", "intent-1") }
    }

    // endregion
}
