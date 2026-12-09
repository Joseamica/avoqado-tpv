package com.jaac.avoqado_tpv.features.payment.data.ledger

import com.jaac.avoqado_tpv.features.cobropropio.EvidenciaEnElFolio

/**
 * Sólo para pruebas: la recuperación SIN motor (toda la evidencia va a `payment_attempts`), como armaban las pruebas viejas antes
 * de que `LedgerServerRecovery` perdiera su valor por omisión. En la app no existe: ahí un armado sin [EvidenciaEnElFolio] no
 * compila. Las pruebas del motor pasan su [EvidenciaEnElFolio] con los cuatro argumentos.
 */
fun LedgerServerRecovery(dao: PaymentAttemptDao, ledger: PaymentAttemptLedger, api: TerminalAttemptApiService) =
    LedgerServerRecovery(dao, ledger, api, EvidenciaEnElFolio(ledger))
