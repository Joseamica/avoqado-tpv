package com.jaac.avoqado_campo.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.assertAll
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performClick
import com.jaac.avoqado_campo.checada.ChecadaContenido
import com.jaac.avoqado_campo.checada.Comida
import com.jaac.avoqado_campo.checada.EstadoComida
import com.jaac.avoqado_campo.checada.EstadoChecada
import com.jaac.avoqado_campo.checada.RefEntrada
import com.jaac.avoqado_campo.copia.SimEnCopia
import com.jaac.avoqado_campo.custodia.AccionesDeMisSims
import com.jaac.avoqado_campo.custodia.EstadoFila
import com.jaac.avoqado_campo.custodia.EstadoMisSims
import com.jaac.avoqado_campo.custodia.FilaSim
import com.jaac.avoqado_campo.custodia.MisSimsContenido
import com.jaac.avoqado_campo.identidad.EstadoDelCelular
import com.jaac.avoqado_campo.ui.tema.TemaCampo
import com.jaac.avoqado_campo.venta.AccionesDeVenta
import com.jaac.avoqado_campo.venta.CHECA_TU_ENTRADA
import com.jaac.avoqado_campo.venta.EstadoVenta
import com.jaac.avoqado_campo.venta.VentaContenido
import com.jaac.avoqado_campo.version.NO_SE_PUDO_COMPROBAR
import com.jaac.avoqado_campo.version.PasoDeActualizacion
import com.jaac.avoqado_campo.version.VersionNueva
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * El aviso de la versión nueva en el Inicio y, con una obligatoria pendiente, qué queda en gris y qué sigue (D-2); y lo que el
 * Inicio del mockup dice: el turno, las SIMs en custodia, el contador de pendientes y el ancho en la tableta.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h1280dp")
class InicioScreenTest {
    @get:Rule val compose = createComposeRule()

    private val base = DatosDeInicio("Ana", 2, necesitaPin = false, esperanSucursal = emptyList(), turnoAbierto = false, gps = null)
    private val v031 = VersionNueva(4, "0.3.1", "https://x/campo.apk", "ab".repeat(32), 10, obligatoria = false, notas = null)
    private val actualiza = "Actualiza para seguir vendiendo. Lo que ya hiciste sigue subiendo"
    private var toques = mutableListOf<String>()

    private fun inicio(d: DatosDeInicio) = compose.setContent {
        TemaCampo {
            InicioScreen(
                d,
                AccionesDeInicio(
                    vender = { toques += "vender" }, sims = { toques += "sims" }, checar = { toques += "checar" },
                    pendientes = { toques += "pendientes" }, ayuda = { toques += "ayuda" }, entrar = {}, actualizar = { toques += "actualizar" },
                    ventas = { toques += "ventas" }, iniciarComida = { toques += "iniciar" }, terminarComida = { toques += "terminar" },
                ),
            )
        }
    }

    @Test fun `con version nueva normal muestra «Hay una version nueva (0_3_1)» y «Actualizar», y Vender sigue`() {
        inicio(base.copy(version = v031))
        compose.onNodeWithText("Hay una versión nueva (0.3.1)").assertExists()
        compose.onNodeWithText("Actualizar").assertIsEnabled().performClick()
        compose.onNodeWithText("Vender SIM").assertIsEnabled()
        compose.onNodeWithText(actualiza).assertDoesNotExist()
        assertEquals(listOf("actualizar"), toques)
    }

    @Test fun `sin version nueva no hay aviso`() {
        inicio(base)
        compose.onNodeWithText("Actualizar").assertDoesNotExist()
        compose.onNodeWithText("Vender SIM").assertIsEnabled()
    }

    @Test fun `obligatoria - Vender en gris con «Actualiza para seguir», y Mis pendientes, Ayuda, Checar y Mis SIMs activos`() {
        inicio(base.copy(version = v031.copy(obligatoria = true), obligatoria = true))
        compose.onNodeWithText("Vender SIM").assertIsNotEnabled()
        compose.onNodeWithText(actualiza).assertExists()
        compose.onNodeWithText("Actualizar").assertIsEnabled()
        compose.onNodeWithText("Ventas pendientes por subir").assertIsEnabled()
        compose.onNodeWithText("Ayuda").assertIsEnabled()
        compose.onNodeWithText("Checar entrada").assertIsEnabled()
        compose.onNodeWithText("Mis SIMs").assertIsEnabled()
    }

    @Test fun `obligatoria cuya version no paso la revision - avisa al supervisor, sin boton, y Vender sigue en gris`() {
        inicio(base.copy(version = null, obligatoria = true))
        compose.onNodeWithText("No se pudo comprobar la versión nueva. Avisa a tu supervisor").assertExists()
        compose.onNodeWithText("Actualizar").assertDoesNotExist()
        compose.onNodeWithText("Vender SIM").assertIsNotEnabled()
    }

    @Test fun `bajando - el boton dice «Bajando…» y no se puede tocar`() {
        inicio(base.copy(version = v031, paso = PasoDeActualizacion.Bajando))
        compose.onNodeWithText("Bajando…").assertIsNotEnabled()
    }

    @Test fun `falta el permiso - dice como activarlo`() {
        inicio(base.copy(version = v031, paso = PasoDeActualizacion.FaltaPermiso))
        compose.onNodeWithText("Para actualizar, activa «Permitir de esta fuente» y regresa").assertExists()
        compose.onNodeWithText("Actualizar").assertIsEnabled()
    }

    @Test fun `un fallo de la instalacion se ve con su texto`() {
        inicio(base.copy(version = v031, paso = PasoDeActualizacion.Fallo("No se instaló: INSTALL_FAILED_ABORTED")))
        compose.onNodeWithText("No se instaló: INSTALL_FAILED_ABORTED").assertExists()
        compose.onNodeWithText("Actualizar").assertIsEnabled()
    }

    // Como el mockup, Checar ofrece sólo la acción que toca: con entrada abierta, la salida (activa aunque haya obligatoria).
    @Test fun `obligatoria con turno abierto - en Checar, «Marcar salida» activo y no se ofrece otra entrada`() {
        compose.setContent {
            TemaCampo { ChecadaContenido(EstadoChecada(entrada = RefEntrada.PorLlave("k")), true, {}, {}, {}, {}, obligatoria = true) }
        }
        compose.onNodeWithText("Marcar entrada").assertDoesNotExist()
        compose.onNodeWithText("Marcar salida").assertIsEnabled()
        compose.onNodeWithText(actualiza).assertExists()
        compose.onNodeWithContentDescription("Regresar").assertIsEnabled()
    }

    @Test fun `obligatoria sin turno abierto - en Checar, «Marcar entrada» en gris`() {
        compose.setContent { TemaCampo { ChecadaContenido(EstadoChecada(), true, {}, {}, {}, {}, obligatoria = true) } }
        compose.onNodeWithText("Marcar entrada").assertIsNotEnabled()
        compose.onNodeWithText(actualiza).assertExists()
    }

    @Test fun `sin obligatoria, Marcar entrada sigue activo`() {
        compose.setContent { TemaCampo { ChecadaContenido(EstadoChecada(), true, {}, {}, {}, {}) } }
        compose.onNodeWithText("Marcar entrada").assertIsEnabled()
        compose.onNodeWithText(actualiza).assertDoesNotExist()
    }

    @Test fun `obligatoria - en Mis SIMs, Aceptar, Rechazar y Aceptar todas en gris, Actualizar y Regresar siguen`() {
        fun fila(serie: String) = FilaSim(SimEnCopia(serie, "PROMOTER_PENDING", 1, "Prepago", "150.00", null, null, null, null, emptyList(), null), EstadoFila.POR_DECIDIR)
        compose.setContent {
            TemaCampo {
                MisSimsContenido(
                    EstadoMisSims(porAceptar = listOf(fila("8952020012345678901F"), fila("8952020012345678902F")), sinCopia = false),
                    AccionesDeMisSims({}, {}, {}, { _, _ -> }, {}, {}), obligatoria = true,
                )
            }
        }
        compose.onAllNodesWithText("Aceptar").assertAll(isNotEnabled())
        compose.onAllNodesWithText("Rechazar").assertAll(isNotEnabled())
        compose.onNodeWithText("Aceptar todas").assertIsNotEnabled()
        compose.onNodeWithText(actualiza).assertExists()
        compose.onNodeWithText("Actualizar").assertIsEnabled()
        compose.onNodeWithContentDescription("Regresar").assertIsEnabled()
    }

    @Test fun `obligatoria - tras guardar una venta, «Vender otra» en gris y Regresar sigue`() {
        compose.setContent {
            TemaCampo { VentaContenido(EstadoVenta(guardada = true), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}), obligatoria = true) }
        }
        compose.onNodeWithText("Vender otra").assertIsNotEnabled()
        compose.onNodeWithText(actualiza).assertExists()
        compose.onNodeWithText("Regresar").assertIsEnabled()
    }

    // Codex código r1 #1: Android puede restaurar la pantalla de Venta VACÍA (proceso muerto); con obligatoria no se empieza
    // otra venta desde ahí, pero la SIM que ya estaba elegida sí se termina.
    @Test fun `obligatoria - la pantalla de Venta vacia no deja escanear ni buscar una SIM nueva`() {
        compose.setContent {
            TemaCampo { VentaContenido(EstadoVenta(), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}), obligatoria = true) }
        }
        compose.onNodeWithText("Escanear la SIM").assertIsNotEnabled()
        compose.onNodeWithText("Buscar").assertIsNotEnabled()
        compose.onNodeWithText(actualiza).assertExists()
    }

    // D2 (full-testing del bloque 2): sin señal, «Vender» mostraba la banda dos veces (la de la navegación y otra suya). Ahora
    // la navegación la da una vez (LocalBanda) y la pantalla la pinta bajo su encabezado.
    @Test fun `sin senal, en Vender la banda sale una sola vez`() {
        compose.setContent {
            TemaCampo {
                CompositionLocalProvider(LocalBanda provides textoDeBanda(true, EstadoDelCelular.VINCULADO, false, 0)) {
                    VentaContenido(EstadoVenta(), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}))
                }
            }
        }
        compose.onAllNodesWithText("Sin señal · lo que hagas se guarda en el celular y se sube solo").assertCountEquals(1)
    }

    @Test fun `sin obligatoria, la pantalla de Venta vacia deja escanear`() {
        compose.setContent {
            TemaCampo { VentaContenido(EstadoVenta(), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}), obligatoria = false) }
        }
        compose.onNodeWithText("Escanear la SIM").assertIsEnabled()
    }

    @Test fun `obligatoria con una SIM ya elegida - se puede terminar (Registrar no depende de la obligatoria)`() {
        val sim = SimEnCopia("8952140000000000201", "PROMOTER_HELD", 1, "De caja", "0.00", null, null, null, null, emptyList(), null)
        compose.setContent {
            TemaCampo { VentaContenido(EstadoVenta(sim = sim), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}), obligatoria = true) }
        }
        compose.onNodeWithText("8952 1400 0000 0000 201").assertExists()
        compose.onNodeWithText("✓ Está en tu custodia y aceptada").assertExists()
        compose.onNodeWithText("Escanear la SIM").assertIsNotEnabled()
        compose.onNodeWithText("Registrar venta").assertExists()
    }

    // Hallado en el SAMSUNG (full-testing del bloque 3): el superadmin retiró la obligatoria mala y el aviso «No se pudo
    // comprobar…» del último intento seguía, aunque ya no había nada pendiente.
    @Test fun `sin version nueva ni obligatoria, el fallo del ultimo intento ya no se muestra`() {
        inicio(base.copy(version = null, obligatoria = false, paso = PasoDeActualizacion.Fallo(NO_SE_PUDO_COMPROBAR)))
        compose.onAllNodesWithText(NO_SE_PUDO_COMPROBAR).assertCountEquals(0)
        compose.onNodeWithText("Vender SIM").assertIsEnabled()
    }

    // Codex D2 r3: con la entrada ya confirmada («Entrada guardada»), si el GPS deja de seguir, «Checar» lo tiene que decir.
    @Test fun `Checar avisa que el GPS no sigue aunque haya un aviso de entrada guardada`() {
        compose.setContent {
            TemaCampo {
                ChecadaContenido(
                    EstadoChecada(
                        entrada = RefEntrada.PorLlave("k"), aviso = "Entrada guardada · se sube sola",
                        gps = com.jaac.avoqado_campo.gps.ResultadoGps.NoSigue("la ubicación del teléfono está apagada"),
                    ),
                    true, {}, {}, {}, {},
                )
            }
        }
        compose.onNodeWithText("No estamos siguiendo tu ubicación: la ubicación del teléfono está apagada").assertExists()
    }

    @Test fun `Checar no repite el GPS si el aviso de la entrada ya lo dice`() {
        val motivo = "no diste permiso de ubicación"
        compose.setContent {
            TemaCampo {
                ChecadaContenido(
                    EstadoChecada(
                        entrada = RefEntrada.PorLlave("k"),
                        aviso = "La checada quedó guardada · no estamos siguiendo tu ubicación: $motivo",
                        gps = com.jaac.avoqado_campo.gps.ResultadoGps.NoSigue(motivo),
                    ),
                    true, {}, {}, {}, {},
                )
            }
        }
        compose.onAllNodesWithText("No estamos siguiendo tu ubicación: $motivo").assertCountEquals(0)
    }

    // Pasada de la familia (avisos del GPS en Checar): si cambia el motivo, se dice el de ahora, no el de la checada.
    @Test fun `Checar dice el motivo actual del GPS si cambio desde la checada`() {
        compose.setContent {
            TemaCampo {
                ChecadaContenido(
                    EstadoChecada(
                        entrada = RefEntrada.PorLlave("k"),
                        aviso = "La checada quedó guardada · no estamos siguiendo tu ubicación: no diste permiso de ubicación",
                        gps = com.jaac.avoqado_campo.gps.ResultadoGps.NoSigue("la ubicación del teléfono está apagada"),
                    ),
                    true, {}, {}, {}, {},
                )
            }
        }
        compose.onNodeWithText("No estamos siguiendo tu ubicación: la ubicación del teléfono está apagada").assertExists()
    }

    // ---- El Inicio del mockup (8-nov) ----

    private val a902 = ZonedDateTime.of(2026, 11, 11, 9, 2, 0, 0, ZoneId.of("America/Mexico_City")).toInstant().toEpochMilli()

    @Test fun `con turno abierto - chip «Turno abierto · entraste a las 9_02» y el mosaico dice «Checar salida»`() {
        inicio(base.copy(turnoAbierto = true, entradaAt = a902))
        compose.onNodeWithText("Turno abierto · entraste a las 9:02").assertExists()
        compose.onNodeWithText("Checar salida").assertIsEnabled().performClick()
        compose.onNodeWithText("Entraste 9:02").assertExists()
        assertEquals(listOf("checar"), toques)
    }

    @Test fun `sin turno - no hay chip de turno y el mosaico dice «Checar entrada»`() {
        inicio(base)
        compose.onAllNodesWithText("Turno abierto", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Checar entrada").assertIsEnabled()
    }

    // 0.6.0: sin entrada no se vende; el mosaico lo dice y lleva a «Checar entrada».
    @Test fun `sin entrada - el mosaico de Vender dice «Checa tu entrada para vender» y lleva a Checar`() {
        inicio(base)
        compose.onNodeWithText(CHECA_TU_ENTRADA).assertExists()
        compose.onNodeWithText("Vender SIM").assertIsEnabled().performClick()
        assertEquals(listOf("checar"), toques)
    }

    @Test fun `con entrada - Vender abre la venta`() {
        inicio(base.copy(turnoAbierto = true, puedeVender = true))
        compose.onAllNodesWithText(CHECA_TU_ENTRADA).assertCountEquals(0)
        compose.onNodeWithText("Vender SIM").performClick()
        assertEquals(listOf("vender"), toques)
    }

    // Codex r3 #1: la entrada sin red que el SERVIDOR rechazó sigue en el celular, pero no deja vender.
    // H-1 (full-testing del 26-nov): con la entrada rechazada, el Inicio no dice «Turno abierto» ni ofrece «Checar salida»:
    // dice el motivo y Checar y Vender llevan a «Ventas pendientes por subir», donde está «Quitar de mi celular».
    @Test fun `con la entrada rechazada - dice el motivo y Checar y Vender llevan a pendientes`() {
        inicio(base.copy(entradaRechazada = "La asistencia no está activa en esta sucursal"))
        compose.onNodeWithText("Tu entrada no se aceptó: La asistencia no está activa en esta sucursal").assertExists()
        compose.onAllNodesWithText("Turno abierto", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Checar salida").assertCountEquals(0)
        compose.onNodeWithText("Vender SIM").performClick()
        compose.onNodeWithText("Checar entrada").performClick()
        assertEquals(listOf("pendientes", "pendientes"), toques)
    }

    @Test fun `Mis ventas por mes - abre el mas reciente, los demas cerrados, y un toque abre otro`() {
        fun ms(mes: Int) = ZonedDateTime.of(2026, mes, 15, 12, 0, 0, 0, ZoneId.of("America/Mexico_City")).toInstant().toEpochMilli()
        fun vendida(serie: String, fecha: Long?) =
            FilaSim(SimEnCopia(serie, "SOLD", 1, "Prepago", null, null, null, null, null, emptyList(), null), EstadoFila.VENDIDA, fecha = fecha)
        compose.setContent {
            var alternados by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(emptySet<String>()) }
            TemaCampo {
                MisSimsContenido(
                    EstadoMisSims(vendidas = listOf(vendida("NOV1", ms(11)), vendida("OCT1", ms(10)), vendida("SIN1", null)), sinCopia = false),
                    AccionesDeMisSims({}, {}, {}, { _, _ -> }, {}, {}), ventas = true,
                    alternados = alternados, alternar = { k -> alternados = if (k in alternados) alternados - k else alternados + k },
                )
            }
        }
        compose.onNodeWithText("noviembre 2026 (1)").assertExists()
        compose.onNodeWithText("NOV1").assertExists()
        compose.onNodeWithText("OCT1").assertDoesNotExist()
        compose.onNodeWithText("SIN1").assertDoesNotExist()
        compose.onNodeWithText("octubre 2026 (1)").performClick()
        compose.onNodeWithText("OCT1").assertExists()
        compose.onNodeWithText("Sin fecha (1)").performClick()
        compose.onNodeWithText("SIN1").assertExists()
        compose.onNodeWithText("noviembre 2026 (1)").performClick()
        compose.onNodeWithText("NOV1").assertDoesNotExist()
    }

    @Test fun `Mis SIMs dice cuantas hay en custodia, y nada si todavia no hay copia`() {
        inicio(base.copy(enCustodia = 24))
        compose.onNodeWithText("24 en tu custodia").assertExists()
        compose.onNodeWithText("Mis SIMs").performClick()
        assertEquals(listOf("sims"), toques)
    }

    @Test fun `sin copia de Mis SIMs no inventa un numero`() {
        inicio(base.copy(enCustodia = null))
        compose.onAllNodesWithText("en tu custodia", substring = true).assertCountEquals(0)
    }

    @Test fun `Mis pendientes lleva su contador, y sin pendientes dice «Todo subido»`() {
        inicio(base.copy(pendientes = 3))
        compose.onNodeWithText("3").assertExists()
        compose.onNodeWithText("Ventas pendientes por subir").performClick()
        assertEquals(listOf("pendientes"), toques)
    }

    // Isaac (PlayTelecom, 20-nov): «Mis ventas» aparte, y avisa cuántas regresó el supervisor para corregir.
    @Test fun `Mis ventas abre sus ventas y dice cuantas hay por revisar`() {
        inicio(base.copy(porRevisar = 2))
        compose.onNodeWithText("2 por revisar").assertExists()
        compose.onNodeWithText("Mis ventas").performClick()
        assertEquals(listOf("ventas"), toques)
    }

    @Test fun `sin pendientes no hay contador`() {
        inicio(base.copy(pendientes = 0))
        compose.onNodeWithText("Todo subido").assertExists()
        compose.onAllNodesWithText("0").assertCountEquals(0)
    }

    @Test fun `el encabezado lleva las iniciales y Ayuda sigue a la mano`() {
        inicio(base.copy(nombre = "Ana Martínez", sucursal = "Walmart Coapa"))
        compose.onNodeWithText("AM").assertExists()
        compose.onNodeWithText("Hola, Ana Martínez · Walmart Coapa").assertExists()
        compose.onNodeWithText("Ayuda").performClick()
        assertEquals(listOf("ayuda"), toques)
    }

    @Test fun `en el celular angosto el contenido usa todo el ancho`() {
        inicio(base)
        compose.onNodeWithTag(ETIQUETA_CONTENIDO).assertWidthIsEqualTo(360.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun `en la tableta ancha el contenido no se estira mas de 560 dp`() {
        inicio(base)
        compose.onNodeWithTag(ETIQUETA_CONTENIDO).assertWidthIsEqualTo(ANCHO_MAXIMO)
    }

    // Hallado en el SAMSUNG (rediseño): «Regresar» de la confirmación quedó donde estaba «Registrar venta»; el segundo toque
    // de un doble toque se la saltaba y el promotor no veía «No la vuelvas a hacer». Los botones esperan un instante.
    @Test fun `la confirmacion de venta ignora el toque que llega junto con el de Registrar`() {
        var regresos = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            TemaCampo {
                VentaContenido(EstadoVenta(guardada = true), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, { regresos++ }))
            }
        }
        compose.onNodeWithText("Regresar").performClick()
        assertEquals(0, regresos)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Regresar").performClick()
        assertEquals(1, regresos)
    }

    // Codex rediseño #1: sin red, la cámara y el escáner (pantalla completa) también dicen «Sin señal».
    @Test fun `sin senal, la camara tambien lo dice`() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.CAMERA)
        compose.setContent {
            TemaCampo {
                androidx.compose.runtime.CompositionLocalProvider(LocalBanda provides SIN_SENAL) {
                    com.jaac.avoqado_campo.fotos.ConCamara("para probar", {}) { androidx.compose.material3.Text("vista de la cámara") }
                }
            }
        }
        compose.onNodeWithText("vista de la cámara").assertExists()
        compose.onNodeWithText(SIN_SENAL).assertExists()
    }

    // Codex rediseño r2: al ir y venir la señal, la cámara no se reinicia (perdería la linterna o la foto a medias).
    @Test fun `la camara no se reinicia cuando cambia la senal`() {
        org.robolectric.Shadows.shadowOf(org.robolectric.RuntimeEnvironment.getApplication()).grantPermissions(android.Manifest.permission.CAMERA)
        var banda by androidx.compose.runtime.mutableStateOf<String?>(null)
        compose.setContent {
            TemaCampo {
                CompositionLocalProvider(LocalBanda provides banda) {
                    com.jaac.avoqado_campo.fotos.ConCamara("para probar", {}) {
                        var toques by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
                        androidx.compose.material3.TextButton({ toques++ }) { androidx.compose.material3.Text("toques $toques") }
                    }
                }
            }
        }
        compose.onNodeWithText("toques 0").performClick()
        banda = SIN_SENAL
        compose.onNodeWithText(SIN_SENAL).assertExists()
        compose.onNodeWithText("toques 1").assertExists()
        banda = null
        compose.onAllNodesWithText(SIN_SENAL).assertCountEquals(0)
        compose.onNodeWithText("toques 1").assertExists()
    }

    // Codex rediseño #2: con permiso no se sabe si la ubicación está encendida: el chip no afirma «activada».
    @Test fun `Checar no afirma que la ubicacion esta activada con solo el permiso`() {
        compose.setContent { TemaCampo { ChecadaContenido(EstadoChecada(), true, {}, {}, {}, {}) } }
        compose.onAllNodesWithText("Ubicación activada", substring = true).assertCountEquals(0)
        compose.onNodeWithText("📍 Al checar se guarda tu ubicación").assertExists()
    }

    // Codex rediseño #4: la confirmación no inventa la hora de la venta (la guardada usa el reloj anclado al SERVIDOR).
    @Test fun `la confirmacion de venta no muestra una hora`() {
        val sim = SimEnCopia("8952140000000000201", "PROMOTER_HELD", 1, "De caja", "0.00", null, null, null, null, emptyList(), null)
        compose.setContent {
            TemaCampo { VentaContenido(EstadoVenta(guardada = true, sim = sim), AccionesDeVenta({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {})) }
        }
        // Sin precio elegido el detalle es sólo la SIM; con la hora sería «SIM …0201 · HH:MM».
        compose.onNodeWithText("SIM …0201").assertExists()
    }

    // ---------- 0.7.0 · la comida ----------

    private val a1405 = ZonedDateTime.of(2026, 11, 10, 14, 5, 0, 0, ZoneId.of("America/Mexico_City")).toInstant().toEpochMilli()
    private val conTurno = base.copy(turnoAbierto = true, puedeVender = true)

    @Test fun `sin el ajuste el Inicio no dice nada de la comida`() {
        inicio(conTurno)
        compose.onAllNodesWithText("comida", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onNodeWithText("Vender SIM").performClick()
        assertEquals(listOf("vender"), toques)
    }

    @Test fun `comida pendiente ofrece iniciarla, y Vender sigue`() {
        inicio(conTurno.copy(comida = EstadoComida(Comida.Pendiente)))
        compose.onNodeWithText("Comida: pendiente (máx. 45 min)").assertExists()
        compose.onNodeWithText("Iniciar comida").performClick()
        compose.onNodeWithText("Vender SIM").performClick()
        assertEquals(listOf("iniciar", "vender"), toques)
    }

    @Test fun `en comida corre el reloj, Vender en gris y se puede terminar o checar salida`() {
        inicio(conTurno.copy(comida = EstadoComida(Comida.EnCurso(a1405), a1405 + 754_000)))
        compose.onNodeWithText("EN COMIDA 12:34").assertExists()
        compose.onNodeWithText("de 45:00 · inició 14:05").assertExists()
        compose.onNodeWithText("Se cierra sola a las 14:50").assertExists()
        compose.onNodeWithText("No disponible durante la comida").assertExists()
        compose.onNodeWithText("Vender SIM").performClick()
        compose.onNodeWithText("Terminar comida").performClick()
        compose.onNodeWithText("Checar salida").performClick()
        assertEquals(listOf("terminar", "checar"), toques)
    }

    @Test fun `comida registrada dice sus horas y ya no ofrece otra`() {
        inicio(conTurno.copy(comida = EstadoComida(Comida.Registrada(a1405, a1405 + 42 * 60_000))))
        compose.onNodeWithText("Comida 14:05 – 14:47 (42 min)").assertExists()
        compose.onNodeWithText("Iniciar comida").assertDoesNotExist()
        compose.onNodeWithText("Vender SIM").performClick()
        assertEquals(listOf("vender"), toques)
    }

    @Test fun `con la entrada rechazada no se inicia, pero la que corre se termina`() {
        var d by androidx.compose.runtime.mutableStateOf(base.copy(entradaRechazada = "x", comida = EstadoComida(Comida.Pendiente)))
        compose.setContent { TemaCampo { InicioScreen(d, AccionesDeInicio({}, {}, {}, {}, {}, {}, terminarComida = { toques += "terminar" })) } }
        compose.onNodeWithText("Iniciar comida").assertDoesNotExist()
        d = d.copy(comida = EstadoComida(Comida.EnCurso(a1405), a1405))
        compose.onNodeWithText("Terminar comida").performClick()
        assertEquals(listOf("terminar"), toques)
    }
}
