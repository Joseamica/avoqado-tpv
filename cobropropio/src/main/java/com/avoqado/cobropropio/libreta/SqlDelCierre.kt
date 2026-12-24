package com.avoqado.cobropropio.libreta

/**
 * Task 11 (§8.5): el WHERE sobre `intentos` que dice si un folio obliga a esperar antes del cierre de Caja. Es el gemelo exacto
 * de [obligaAlCierre] (`GemelosDelCierreTest` compara los dos en todas las combinaciones): la Caja de la app lo lee en SQL y la
 * cajera en Kotlin. C2: con la evidencia del SERVIDOR, obliga sólo mientras el registro no esté `REGISTRADO`.
 */
public const val SQL_MOTOR_OBLIGA: String = """(CASE WHEN servidorEvidencia = 'APROBADO' THEN registro IS NOT 'REGISTRADO'
    ELSE (estado = 'APROBADO' AND registro IS 'PENDIENTE') OR estado = 'ANOTADO' OR (estado = 'ENVIADO' AND reversoSalio = 0) END)"""

/**
 * Hito 3 (D-2): la venta de `intentos` que aparta SU CUENTA (no se vuelve a cobrar en esta terminal, ni con tarjeta ni en efectivo): anotada, en
 * el banco, o aprobada —por el banco o por el SERVIDOR— y sin registrar. Todo `ENVIADO` cuenta, también con su reverso ya fuera: su desenlace
 * no ha llegado. Un `NO_SE` no la aparta: una duda se avisa y no traba (founder, 25-sep y 2-nov).
 */
public const val SQL_MOTOR_CERCA_LA_CUENTA: String = "(operacion = 'VENTA' AND ($SQL_MOTOR_OBLIGA OR estado = 'ENVIADO'))"
