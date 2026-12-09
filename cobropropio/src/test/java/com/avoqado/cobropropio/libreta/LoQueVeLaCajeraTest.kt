package com.avoqado.cobropropio.libreta

import com.avoqado.cobropropio.dominio.Ambiente
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.Origen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import com.avoqado.cobropropio.libreta.EstadoDelIntento as E
import com.avoqado.cobropropio.libreta.EstadoDelReverso as R
import com.avoqado.cobropropio.libreta.TextoDeLaCajera as T

class LoQueVeLaCajeraTest {
    private fun fila(
        estado: E, reverso: R = R.NINGUNO, reversoSalio: Boolean = false,
        registro: EstadoDelRegistro? = null, evidencia: EvidenciaDelServidor? = null,
    ) = IntentoEntity(
        attemptId = "a", operacion = Operacion.VENTA, venueId = "v", importeCentavos = 100, vinculado = true, posId = "p",
        serieBlumon = "s", ambiente = Ambiente.SANDBOX, versionSdk = "1", origen = Origen.VINCULADO_AL_POS,
        estado = estado, reverso = reverso, reversoSalio = reversoSalio, registro = registro, servidorEvidencia = evidencia,
    )

    private fun ve(f: IntentoEntity, vivo: Boolean, t: T, efectivo: Boolean, otra: Boolean, obliga: Boolean) {
        assertEquals(LoQueVe(t, efectivo, otra), textoDeLaCajera(f, vivo))
        assertEquals(obliga, obligaAlCierre(f))
    }

    @Test fun anotado() = ve(fila(E.ANOTADO), true, T.LEYENDO, false, false, true)
    @Test fun noSalio() = ve(fila(E.NO_SALIO), false, T.NO_SE_COBRO, true, true, false)
    @Test fun rechazado() = ve(fila(E.RECHAZADO), false, T.RECHAZADO, true, true, false)
    @Test fun enviadoPendiente() = ve(fila(E.ENVIADO, R.PENDIENTE), true, T.AUTORIZANDO, false, false, true)
    @Test fun aprobadoRegistroPendiente() =
        ve(fila(E.APROBADO, registro = EstadoDelRegistro.PENDIENTE), true, T.COBRADO, false, true, true)
    @Test fun aprobadoRegistrado() =
        ve(fila(E.APROBADO, registro = EstadoDelRegistro.REGISTRADO), true, T.COBRADO, false, true, false)
    @Test fun aprobadoHeredada() = ve(fila(E.APROBADO), true, T.COBRADO, false, true, false)
    @Test fun enviadoNinguno() = ve(fila(E.ENVIADO, R.NINGUNO), true, T.AUTORIZANDO, false, false, true)
    @Test fun enviadoReclamadoSinSalir() = ve(fila(E.ENVIADO, R.RECLAMADO), true, T.AUTORIZANDO, false, false, true)
    @Test fun enviadoViejosComoReclamado() {
        for (r in listOf(R.COMPROMETIDO, R.NO_CONCLUYENTE)) for (salio in listOf(false, true)) {
            assertEquals(textoDeLaCajera(fila(E.ENVIADO, R.RECLAMADO, salio), true), textoDeLaCajera(fila(E.ENVIADO, r, salio), true))
            assertEquals(obligaAlCierre(fila(E.ENVIADO, R.RECLAMADO, salio)), obligaAlCierre(fila(E.ENVIADO, r, salio)))
        }
    }
    @Test fun enviadoReclamadoYSalido() = ve(fila(E.ENVIADO, R.RECLAMADO, true), true, T.NO_SE_COBRO, true, false, false)
    @Test fun noSeCobro() = ve(fila(E.NO_SE_COBRO), false, T.NO_SE_COBRO, true, true, false)
    @Test fun noSeConReversoSalido() = ve(fila(E.NO_SE, reversoSalio = true), false, T.NO_SE_COBRO, true, true, false)
    @Test fun noSeSinReverso() = ve(fila(E.NO_SE), false, T.NO_SE_PUDO_TERMINAR, false, true, false)

    @Test fun evidenciaDelServidorManda() {
        // Revisión final D3 (Task 2 M2): también con el reverso salido, donde la evidencia le gana a un «No se cobró».
        for (e in E.values()) for (vivo in listOf(true, false)) for (reg in listOf(null, EstadoDelRegistro.PENDIENTE, EstadoDelRegistro.REGISTRADO))
            for (salio in listOf(false, true)) {
                val f = fila(e, R.RECLAMADO, salio, registro = reg, evidencia = EvidenciaDelServidor.APROBADO)
                ve(f, vivo, T.COBRADO, false, !vivo, reg != EstadoDelRegistro.REGISTRADO)
            }
    }

    @Test fun enviadoHuerfanaAntesDeRecuperar() {
        // Revisión final D3 (Task 2 M3): con cualquier reverso, también la más común (`ENVIADO` + `PENDIENTE`).
        for (r in R.values()) for (salio in listOf(false, true)) {
            val f = fila(E.ENVIADO, r, salio)
            ve(f, false, T.NO_SE_PUDO_TERMINAR, false, true, !salio)
        }
    }

    @Test fun `nunca dice NO_SE_COBRO sin reverso salido`() {
        for (e in E.values()) if (e != E.NO_SE_COBRO && e != E.NO_SALIO) // D3 (Task 2 M1): CANCELADA también entra
            for (r in R.values()) for (vivo in listOf(true, false))
                assertNotEquals("$e $r vivo=$vivo", T.NO_SE_COBRO, textoDeLaCajera(fila(e, r), vivo).texto)
    }
}
