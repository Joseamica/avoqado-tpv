package com.avoqado.cobropropio.libreta

/**
 * Task 11 (§8.5): el WHERE sobre `intentos` que dice si un folio obliga a esperar antes del cierre de Caja. Es el gemelo exacto
 * de [obligaAlCierre] (`GemelosDelCierreTest` compara los dos en todas las combinaciones): la Caja de la app lo lee en SQL y la
 * cajera en Kotlin. C2: con la evidencia del SERVIDOR, obliga sólo mientras el registro no esté `REGISTRADO`.
 */
public const val SQL_MOTOR_OBLIGA: String = """(CASE WHEN servidorEvidencia = 'APROBADO' THEN registro IS NOT 'REGISTRADO'
    ELSE (estado = 'APROBADO' AND registro IS 'PENDIENTE') OR estado = 'ANOTADO' OR (estado = 'ENVIADO' AND reversoSalio = 0) END)"""
