package com.jaac.avoqado_tpv.features.timeclock.data

import com.jaac.avoqado_tpv.core.data.local.dao.CachedTimeEntryDao
import com.jaac.avoqado_tpv.features.timeclock.data.local.ChecadasPendientesDao
import io.mockk.coEvery
import io.mockk.mockk

/** La fila de verdad sin nada por subir: lo que contesta de la asistencia sale del SERVIDOR o de [recuerdo]. */
internal fun colaSinPendientes(recuerdo: CachedTimeEntryDao, ahora: () -> Long): ColaDeChecadas {
    val nada = mockk<ChecadasPendientesDao>(relaxed = true) {
        coEvery { pendientesDe(any()) } returns emptyList()
        coEvery { avisoDe(any(), any()) } returns null
        coEvery { porLlave(any()) } returns null
    }
    return ColaDeChecadas(nada, mockk(), mockk(), recuerdo, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)).apply { reloj = ahora }
}
