package com.jaac.avoqado_tpv.core.presentation.screens

import com.jaac.avoqado_tpv.core.presentation.navigation.NavRoute
import com.jaac.avoqado_tpv.features.giftcards.data.SolicitudDeSaldo
import com.jaac.avoqado_tpv.features.onlineorders.domain.ComandaPorImprimir
import com.jaac.avoqado_tpv.features.onlineorders.domain.ConteoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.EstadoDeFolios
import com.jaac.avoqado_tpv.features.onlineorders.domain.TarjetaPorAbrir
import com.jaac.avoqado_tpv.features.timeclock.domain.model.TimeEntryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class RecuadroPorPagarTest {
    private fun estado(
        porPagar: Int = 3,
        porEntregar: Int = 1,
        sinConexion: Boolean = false,
        desactualizado: Boolean = false,
    ) = EstadoDeFolios(
        showTile = true,
        counts = ConteoDeFolios(porPagar = porPagar, porEntregar = porEntregar),
        sinConexion = sinConexion,
        desactualizado = desactualizado,
    )

    private fun recuadro(e: EstadoDeFolios, canOperate: Boolean = true, sinEntrada: String? = null, motivo: String? = "Abre la caja primero") =
        recuadroPorPagar(e, canOperate, sinEntrada, motivo)

    @Test fun `sin showTile no hay recuadro`() {
        assertNull(recuadro(EstadoDeFolios(showTile = false)))
    }

    @Test fun `con turno y entrada el numero va en la insignia y los por entregar debajo`() {
        val r = recuadro(estado())!!
        assertTrue(r.habilitado)
        assertEquals("3", r.badge)
        assertEquals("1 por entregar", r.subtitulo)
        assertFalse(r.subtituloEsAviso)
    }

    @Test fun `con 0 por pagar no hay insignia y se queda lo de por entregar`() {
        val r = recuadro(estado(porPagar = 0, porEntregar = 2))!!
        assertTrue(r.habilitado)
        assertNull(r.badge)
        assertEquals("2 por entregar", r.subtitulo)
    }

    @Test fun `sin nada por entregar no hay renglon de abajo`() {
        assertNull(recuadro(estado(porEntregar = 0))!!.subtitulo)
    }

    @Test fun `sin turno queda deshabilitado con Abre la caja primero`() {
        val r = recuadro(estado(), canOperate = false)!!
        assertFalse(r.habilitado)
        assertEquals("Abre la caja primero", r.badge)
        assertNull(r.subtitulo)
    }

    @Test fun `sin entrada registrada el motivo es registrar la entrada`() {
        val r = recuadro(estado(), sinEntrada = motivoDeAsistencia(null, laPide = true))!!
        assertFalse(r.habilitado)
        assertEquals("Registra tu entrada", r.badge)
    }

    @Test fun `hz 784afc7f D1 en descanso sigue apagado y el motivo es el descanso, no la entrada que ya registro`() {
        val r = recuadro(estado(), sinEntrada = motivoDeAsistencia(TimeEntryStatus.ON_BREAK, laPide = true))!!
        assertFalse(r.habilitado)
        assertEquals("Estás en descanso", r.badge)
        assertEquals("Registra tu entrada", motivoDeAsistencia(TimeEntryStatus.CLOCKED_OUT, laPide = true))
        assertNull(motivoDeAsistencia(TimeEntryStatus.CLOCKED_IN, laPide = true))
        // Todavía leyendo (red lenta): sigue apagado, pero no le pide una entrada que quizá ya tiene.
        assertEquals("Cargando…", motivoDeAsistencia(null, laPide = true, leyendo = true))
        assertEquals("Estás en descanso", motivoDeAsistencia(TimeEntryStatus.ON_BREAK, laPide = true, leyendo = true))
        assertNull(motivoDeAsistencia(TimeEntryStatus.CLOCKED_IN, laPide = true, leyendo = true))
        // Si el negocio no pide la entrada, nada se apaga: como antes, también en descanso.
        for (e in listOf(null, TimeEntryStatus.ON_BREAK, TimeEntryStatus.CLOCKED_OUT)) assertNull(motivoDeAsistencia(e, laPide = false))
    }

    @Test fun `sin conexion conserva el ultimo numero y avisa abajo en naranja`() {
        val r = recuadro(estado(sinConexion = true))!!
        assertTrue(r.habilitado)
        assertEquals("3", r.badge)
        assertEquals("Sin conexión", r.subtitulo)
        assertTrue(r.subtituloEsAviso)
    }

    @Test fun `desactualizado no muestra un numero viejo como si fuera nuevo`() {
        val r = recuadro(estado(desactualizado = true))!!
        assertNull(r.badge)
        assertEquals("Sin actualizar", r.subtitulo)
        assertTrue(r.subtituloEsAviso)
    }

    @Test fun `desactualizado y sin conexion dice Sin conexion y no enseña numero`() {
        val r = recuadro(estado(desactualizado = true, sinConexion = true))!!
        assertNull(r.badge)
        assertEquals("Sin conexión", r.subtitulo)
        assertTrue(r.subtituloEsAviso)
    }

    // region D12 — el cobro con saldo sin confirmar se ve aunque la terminal arranque sin red

    /** Una solicitud guardada como la guarda el repositorio: el cuerpo exacto del POST (con su monto) y el folio que ve la cajera. */
    private fun guardada(folio: String? = "W494E", monto: String = "20.00", orderId: String = "o1") = SolicitudDeSaldo(
        llave = "llave-$orderId",
        venueId = "v1",
        orderId = orderId,
        cuerpo = """{"idempotencyKey":"llave-$orderId","proof":{"kind":"CODE","code":"K7Q29DXM4R8HHB7TR"},"amount":$monto,"tip":0}""",
        creadaEn = 0L,
        folio = folio,
    )

    private val alDia = EstadoDeFolios(showTile = true, counts = ConteoDeFolios(1, 0), actualizadoEnMs = 1L)

    @Test fun `D12 arranque sin red con un saldo guardado - no hay recuadro pero si el aviso con folio y monto`() {
        val arranqueSinRed = EstadoDeFolios(sinConexion = true)
        assertNull(recuadro(arranqueSinRed))
        assertEquals(
            "Cobro con saldo sin confirmar en el folio W494E (\$20.00). No lo cobres otra vez: se comprueba en «Pedidos por pagar» " +
                "cuando haya conexión.",
            avisoDeSaldoSinConfirmar(arranqueSinRed, listOf(guardada())),
        )
    }

    @Test fun `D12 antes de la primera respuesta del servidor tambien avisa`() {
        assertEquals(
            "Cobro con saldo sin confirmar en el folio W494E (\$20.00). No lo cobres otra vez: se comprueba en «Pedidos por pagar» " +
                "cuando haya conexión.",
            avisoDeSaldoSinConfirmar(EstadoDeFolios(), listOf(guardada())),
        )
    }

    @Test fun `D12 con la red caida despues de tener lista tambien avisa`() {
        assertTrue(avisoDeSaldoSinConfirmar(alDia.copy(sinConexion = true), listOf(guardada())) != null)
    }

    @Test fun `D12 tras un 4xx la lista no es fiable y avisa`() {
        assertTrue(avisoDeSaldoSinConfirmar(alDia.copy(desactualizado = true), listOf(guardada())) != null)
    }

    @Test fun `D12 con la lista al dia no avisa - si el folio viene la marca esta en la lista y si ya no viene no se puede cobrar`() {
        assertNull(avisoDeSaldoSinConfirmar(alDia, listOf(guardada())))
    }

    @Test fun `D12r3 almacen ilegible con la lista al dia tambien avisa - la lista tampoco puede marcar nada`() {
        assertEquals(SALDO_GUARDADO_ILEGIBLE, avisoDeSaldoSinConfirmar(alDia, null))
    }

    @Test fun `D12 si el almacen no se pudo leer lo dice - nunca como si no hubiera nada`() {
        assertEquals(SALDO_GUARDADO_ILEGIBLE, avisoDeSaldoSinConfirmar(EstadoDeFolios(sinConexion = true), null))
        assertEquals(SALDO_GUARDADO_ILEGIBLE, avisoDeSaldoSinConfirmar(EstadoDeFolios(), null))
    }

    @Test fun `D12 sin cobro con saldo guardado no avisa`() {
        assertNull(avisoDeSaldoSinConfirmar(EstadoDeFolios(sinConexion = true), emptyList()))
    }

    @Test fun `D12 una guardada antes de este cambio (sin folio) avisa con el monto`() {
        assertEquals(
            "Cobro con saldo sin confirmar en un folio de la tienda (\$134.50). No lo cobres otra vez: se comprueba en «Pedidos por pagar» " +
                "cuando haya conexión.",
            avisoDeSaldoSinConfirmar(EstadoDeFolios(sinConexion = true), listOf(guardada(folio = null, monto = "134.50"))),
        )
    }

    // region D661 — pagados con tarjeta en línea por abrir (Ruling 19)

    private fun tarjeta(id: String, cobrando: Boolean = false) =
        TarjetaPorAbrir(id, "W$id", "Ana", BigDecimal("250.50"), null, cobrando)

    /** Una lista leída en vivo a las 1_000 (hora de este aparato). */
    private fun conTarjetas(vararg t: TarjetaPorAbrir, porPagar: Int = 0, porEntregar: Int = 0) =
        estado(porPagar = porPagar, porEntregar = porEntregar).copy(tarjetasPorAbrir = t.toList(), actualizadoEnMs = 1_000L)

    @Test fun `D661 con pagados en linea por abrir el recuadro los cuenta y lo dice abajo`() {
        val r = recuadroPorPagar(conTarjetas(tarjeta("t1"), porPagar = 2, porEntregar = 1), true, null, null, ahoraMs = 2_000L)!!
        assertTrue(r.habilitado)
        assertEquals("3", r.badge)
        assertEquals("1 pagado en línea", r.subtitulo)
        assertFalse(r.subtituloEsAviso)

        // Los que otra caja está cobrando no cuentan; dos que esperan sí.
        val dos = recuadroPorPagar(conTarjetas(tarjeta("t1"), tarjeta("t2"), tarjeta("t3", cobrando = true)), true, null, null, 2_000L)!!
        assertEquals("2", dos.badge)
        assertEquals("2 pagados en línea", dos.subtitulo)

        // La tienda se apagó (sin showTile) pero queda uno por abrir: el recuadro sigue.
        assertNotNull(recuadroPorPagar(conTarjetas(tarjeta("t1")).copy(showTile = false), true, null, null, 2_000L))
    }

    @Test fun `D661 sin red o con la copia vieja el recuadro no los cuenta`() {
        val sinRed = recuadroPorPagar(conTarjetas(tarjeta("t1"), porPagar = 2).copy(sinConexion = true), true, null, null, 2_000L)!!
        assertEquals("2", sinRed.badge)
        assertEquals("Sin conexión", sinRed.subtitulo)
        val vieja = recuadroPorPagar(conTarjetas(tarjeta("t1"), porPagar = 2), true, null, null, ahoraMs = 1_000L + 90_001L)!!
        assertEquals("2", vieja.badge)
        assertNull(vieja.subtitulo)
        // Sin showTile y sin uno en vivo: no hay recuadro.
        assertNull(recuadroPorPagar(conTarjetas(tarjeta("t1")).copy(showTile = false, sinConexion = true), true, null, null, 2_000L))
    }

    @Test fun `D661 el aviso de pagados en linea sale con una lectura en vivo y se esconde sin red, tras un 4xx o con la copia vieja`() {
        fun texto(e: EstadoDeFolios, ahora: Long) = avisoDePagadosEnLinea(e, ahora, aLaVista = true)?.texto
        assertEquals("Pedido pagado en línea · ábrelo para cobrar", texto(conTarjetas(tarjeta("t1")), 2_000L))
        assertEquals(
            "Pedido pagado en línea · ábrelo para cobrar (2 por abrir)",
            texto(conTarjetas(tarjeta("t1"), tarjeta("t2"), tarjeta("t3", cobrando = true)), 2_000L),
        )
        assertTrue(avisoDePagadosEnLinea(conTarjetas(tarjeta("t1")), 2_000L, aLaVista = true)!!.llevaAPorPagar)
        assertNull(texto(conTarjetas(tarjeta("t1")).copy(sinConexion = true), 2_000L))
        assertNull(texto(conTarjetas(tarjeta("t1")).copy(desactualizado = true), 2_000L))
        assertNull(texto(conTarjetas(tarjeta("t1")), 1_000L + 90_001L))
        assertNull(texto(conTarjetas(tarjeta("t1", cobrando = true)), 2_000L))
        assertNull(texto(conTarjetas(), 2_000L))
        assertNull(texto(EstadoDeFolios(tarjetasPorAbrir = listOf(tarjeta("t1"))), 2_000L)) // nunca leída
        // Donde no está a la vista, no hay banda.
        assertNull(avisoDePagadosEnLinea(conTarjetas(tarjeta("t1")), 2_000L, aLaVista = false))
    }

    @Test fun `Ruling 68 el aviso esta a la vista en toda pantalla de la cajera y en el recibo, no durante una venta`() {
        val deLaCajera = listOf(
            NavRoute.FastPaymentEntry.route, NavRoute.Home.route, NavRoute.Tables.route, NavRoute.Checkout.route,
            NavRoute.PorPagar.route, NavRoute.Payments.route, NavRoute.Settings.route, NavRoute.TableCheckout.route,
        )
        for (ruta in deLaCajera) assertTrue(ruta, avisoALaVista(ruta, ventaEnCurso = false, bloqueada = false, mantenimiento = false))
        // El cobro con tarjeta terminado (el recibo, el rechazo): a la vista. Con una venta en curso: no (el timbre sigue).
        for (ruta in listOf(NavRoute.Payment.route, NavRoute.AngelPayPayment.route)) {
            assertTrue(ruta, avisoALaVista(ruta, ventaEnCurso = false, bloqueada = false, mantenimiento = false))
            assertFalse(ruta, avisoALaVista(ruta, ventaEnCurso = true, bloqueada = false, mantenimiento = false))
        }
    }

    @Test fun `Ruling 106 en la confirmacion de una devolucion el aviso se esconde mientras la devolucion esta en curso`() {
        // En la Nexgo, AngelPay devuelve ahí: con la devolución hablando con el procesador, ni banda ni cabecera, como en un cobro.
        assertFalse(avisoALaVista(NavRoute.RefundConfirmation.route, ventaEnCurso = true, bloqueada = false, mantenimiento = false))
        // Terminada (o antes de confirmarla), como el recibo de un cobro: a la vista.
        assertTrue(avisoALaVista(NavRoute.RefundConfirmation.route, ventaEnCurso = false, bloqueada = false, mantenimiento = false))
    }

    @Test fun `Ruling 68 sin poder usar la terminal no hay aviso a la vista - bloqueo, mantenimiento, kiosco y antes de la sesion`() {
        assertFalse(avisoALaVista(NavRoute.Home.route, ventaEnCurso = false, bloqueada = true, mantenimiento = false))
        assertFalse(avisoALaVista(NavRoute.Home.route, ventaEnCurso = false, bloqueada = false, mantenimiento = true))
        val sinUso = listOf(
            NavRoute.Splash.route, NavRoute.Activation.route, NavRoute.Login.route, NavRoute.Timeclock.route,
            NavRoute.KioskWelcome.route, NavRoute.KioskMenu.route, NavRoute.KioskCart.route, NavRoute.KioskSuccess.route,
        )
        for (ruta in sinUso) assertFalse(ruta, avisoALaVista(ruta, ventaEnCurso = false, bloqueada = false, mantenimiento = false))
        assertFalse(avisoALaVista(null, ventaEnCurso = false, bloqueada = false, mantenimiento = false))
    }

    @Test fun `Ruling 67 sin turno el recuadro sigue apagado y dice Abre la caja para abrir el pedido pagado`() {
        val sinTurno = recuadroPorPagar(conTarjetas(tarjeta("t1")), false, null, "Abre la caja primero", 2_000L)!!
        assertFalse(sinTurno.habilitado)
        assertEquals("Abre la caja primero", sinTurno.badge)
        assertEquals("Abre la caja para abrir el pedido pagado", sinTurno.subtitulo)
        assertTrue(sinTurno.subtituloEsAviso)
        assertEquals(
            "Abre la caja para abrir los 2 pedidos pagados",
            recuadroPorPagar(conTarjetas(tarjeta("t1"), tarjeta("t2")), false, null, "Abre la caja primero", 2_000L)!!.subtitulo,
        )
    }

    @Test fun `Ruling 67 sin turno o sin entrada la banda dice por donde se entra y su Ver no abre Pedidos por pagar`() {
        val sinTurno = avisoDePagadosEnLinea(conTarjetas(tarjeta("t1")).copy(sinTurno = true), 2_000L, aLaVista = true)!!
        assertEquals("Abre la caja para abrir el pedido pagado", sinTurno.texto)
        assertFalse(sinTurno.llevaAPorPagar)
        val sinEntrada = avisoDePagadosEnLinea(conTarjetas(tarjeta("t1"), tarjeta("t2")).copy(sinEntrada = true), 2_000L, aLaVista = true)!!
        assertEquals("Registra tu entrada para abrir los 2 pedidos pagados", sinEntrada.texto)
        assertFalse(sinEntrada.llevaAPorPagar)
        // hz:784afc7f:D1: en descanso ya tiene entrada; se le pide lo que sí le falta.
        for ((n, texto) in listOf(1 to "Termina tu descanso para abrir el pedido pagado", 2 to "Termina tu descanso para abrir los 2 pedidos pagados")) {
            val tarjetas = Array(n) { tarjeta("t$it") }
            val enDescanso = avisoDePagadosEnLinea(conTarjetas(*tarjetas).copy(sinEntrada = true, enDescanso = true), 2_000L, aLaVista = true)!!
            assertEquals(texto, enDescanso.texto)
            assertFalse(enDescanso.llevaAPorPagar)
        }
    }

    @Test fun `ronda 4 sin entrada ni turno la banda pide primero la entrada, en el orden del recuadro del Inicio`() {
        val ninguna = conTarjetas(tarjeta("t1")).copy(sinTurno = true, sinEntrada = true)
        val banda = avisoDePagadosEnLinea(ninguna, 2_000L, aLaVista = true)!!
        assertEquals("Registra tu entrada para abrir el pedido pagado", banda.texto)
        assertFalse(banda.llevaAPorPagar)
        // El recuadro del Inicio, con lo mismo: lo primero que pide es la entrada.
        assertEquals("Registra tu entrada", recuadroPorPagar(ninguna, false, "Registra tu entrada", "Abre la caja primero", 2_000L)!!.badge)
        // Ya con la entrada, falta el turno: la banda lo pide, igual que el recuadro.
        val conEntrada = ninguna.copy(sinEntrada = false)
        assertEquals("Abre la caja para abrir el pedido pagado", avisoDePagadosEnLinea(conEntrada, 2_000L, aLaVista = true)!!.texto)
        assertEquals("Abre la caja para abrir el pedido pagado", recuadroPorPagar(conEntrada, false, null, "Abre la caja primero", 2_000L)!!.subtitulo)
    }

    @Test fun `Ruling 69 una sola banda para todas las comandas que no salieron aqui`() {
        assertNull(avisoDeComandasSinSalir(emptyList()))
        assertEquals(
            "La comanda del pedido T-0042 no salió en esta terminal: avísale a cocina",
            avisoDeComandasSinSalir(listOf(ComandaPorImprimir("x", "T-0042"))),
        )
        assertEquals(
            "Las comandas de los pedidos T-0042, T-0043 y T-0044 no salieron en esta terminal: avísale a cocina",
            avisoDeComandasSinSalir(listOf(ComandaPorImprimir("x", "T-0042"), ComandaPorImprimir("y", "T-0043"), ComandaPorImprimir("z", "T-0044"))),
        )
    }

    /** hz:a5bfc2b4:D1: la cajera tiene que saber qué avisarle a cocina, y en «Por entregar» nada las distingue. */
    @Test fun `D1 la franja dice cuales - hasta seis todas y de mas las primeras cinco`() {
        val folios = listOf("WDY2C", "W6QYG", "WFEGW", "W7K3P", "W494E", "WYB8X", "WAB12", "WCD34", "WEF56", "WGH78")
        val esperado = mapOf(
            1 to "La comanda del pedido WDY2C no salió",
            2 to "Las comandas de los pedidos WDY2C y W6QYG no salieron",
            3 to "Las comandas de los pedidos WDY2C, W6QYG y WFEGW no salieron",
            6 to "Las comandas de los pedidos WDY2C, W6QYG, WFEGW, W7K3P, W494E y WYB8X no salieron",
            7 to "Las comandas de los pedidos WDY2C, W6QYG, WFEGW, W7K3P, W494E y 2 más no salieron",
            10 to "Las comandas de los pedidos WDY2C, W6QYG, WFEGW, W7K3P, W494E y 5 más no salieron",
        )
        for ((cuantas, texto) in esperado) {
            assertEquals("$texto en esta terminal: avísale a cocina", avisoDeComandasSinSalir(folios.take(cuantas).map { ComandaPorImprimir(it, it) }))
        }
    }

    // endregion

    @Test fun `D12 varias se nombran todas`() {
        assertEquals(
            "Cobros con saldo sin confirmar en el folio W494E (\$20.00) y el folio WYB8X (\$35.00). No los cobres otra vez: se comprueban " +
                "en «Pedidos por pagar» cuando haya conexión.",
            avisoDeSaldoSinConfirmar(
                EstadoDeFolios(sinConexion = true),
                listOf(guardada(), guardada(folio = "WYB8X", monto = "35.00", orderId = "o2")),
            ),
        )
    }

    // endregion

    // «Pedir sin caja prendida»: los guardados («Se prepara al llegar») también sacan el recuadro, y nunca suenan.

    @Test fun recuadroApareceConGuardadosSinShowTile() {
        val r = recuadro(EstadoDeFolios(showTile = false, counts = ConteoDeFolios(alLlegar = 2)))
        assertNotNull(r)
        assertTrue(r!!.habilitado)
        assertNull(r.badge) // la insignia es el número por pagar: los guardados no se cobran todavía
        assertEquals("2 se preparan al llegar", r.subtitulo)
        assertFalse(r.subtituloEsAviso)
        assertEquals("1 se prepara al llegar", recuadro(EstadoDeFolios(counts = ConteoDeFolios(alLlegar = 1)))!!.subtitulo)
    }

    @Test fun recuadroSinNadaNoAparece() {
        assertNull(recuadro(EstadoDeFolios()))
        // Sin red y sin marca: un negocio sin tienda en línea no ve nada nuevo.
        assertNull(recuadro(EstadoDeFolios(sinConexion = true)))
    }

    @Test fun conPorEntregarYGuardadosDiceLosDosYLaInsigniaNoSumaGuardados() {
        // Decisión 4 (Codex r1 #10): el renglón dice los dos.
        val r = recuadro(estado(porPagar = 3, porEntregar = 1).let { it.copy(counts = it.counts.copy(alLlegar = 2)) })!!
        assertEquals("3", r.badge)
        assertEquals("1 por entregar · 2 se preparan al llegar", r.subtitulo)
    }

    @Test fun sinRedSinListaConMarcaSaleConSinConexion() {
        val r = recuadro(EstadoDeFolios(sinConexion = true, recuadroVistoAntes = true))!!
        assertTrue(r.habilitado)
        assertEquals("Sin conexión", r.subtitulo)
        assertTrue(r.subtituloEsAviso)
    }

    @Test fun subtituloDePorPagarPuedeLlevarHastaCuatroRenglones() {
        // Codex r2 #10: «1 por entregar · 2 se preparan al llegar» no cabe en un renglón de la PAX: el recuadro pide más de uno (hz:16b4e757:D5: hasta cuatro, la tarjeta crece).
        val r = recuadro(estado(porPagar = 3, porEntregar = 1).let { it.copy(counts = it.counts.copy(alLlegar = 2)) })!!
        assertEquals(4, r.renglonesDelSubtitulo)
    }

    // hz:a5bfc2b4:D1: los pagados que esperan la hora de su salida no son trabajo pendiente, pero el recuadro sigue mientras haya uno.
    private fun conEspera(porEntregar: Int, enEspera: Int, showTile: Boolean = true, alLlegar: Int = 0) = recuadro(
        EstadoDeFolios(showTile = showTile, counts = ConteoDeFolios(porPagar = 0, porEntregar = porEntregar, alLlegar = alLlegar, enEspera = enEspera)),
    )

    @Test fun `los que esperan su hora no cuentan como por entregar`() {
        assertEquals("2 por entregar", conEspera(porEntregar = 3, enEspera = 1)!!.subtitulo)
        assertEquals("1 se prepara al llegar", conEspera(porEntregar = 2, enEspera = 2, alLlegar = 1)!!.subtitulo)
        val soloEsperan = conEspera(porEntregar = 2, enEspera = 2)!!
        assertTrue(soloEsperan.habilitado)
        assertNull(soloEsperan.badge)
        assertNull(soloEsperan.subtitulo)
    }

    @Test fun `el recuadro sigue mientras haya uno esperando su hora`() {
        assertNotNull(conEspera(porEntregar = 1, enEspera = 1, showTile = false))
        assertNull(conEspera(porEntregar = 0, enEspera = 0, showTile = false))
    }
}
