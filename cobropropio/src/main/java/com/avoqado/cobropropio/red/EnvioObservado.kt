package com.avoqado.cobropropio.red

import androidx.annotation.VisibleForTesting

/**
 * Task 3 (C5): lo que el EMISOR midió de UNA llamada al terminar: los bytes de la petición que se escribieron y si el `flush`
 * final del cuerpo regresó (`cuerpoVaciado`, la misma evidencia que la `Respuesta` de esa llamada). Lo entrega el gancho
 * `alTerminarEnvio` de `EnvioUnico.post` (los bytes los cuenta su `Medidor`), una vez por llamada, también con cero bytes y por
 * las dos salidas sin `Medidor`: así una vuelta que no sale se cuenta aunque el
 * servidor simulado no reciba nada. Sólo pruebas (el banco de la app lo consume); producción no lo usa.
 */
@VisibleForTesting
public data class EnvioObservado(val bytes: Long, val cuerpoVaciado: Boolean)
