package com.avoqado.cobropropio.libreta

/** Los finales de una VENTA. Una sola definición (D4): la libreta la usa para su gancho y la app (`MarcaDelFinal`) para el suyo. */
public val FINALES_DE_VENTA: Set<EstadoDelIntento> = setOf(
    EstadoDelIntento.APROBADO,
    EstadoDelIntento.RECHAZADO,
    EstadoDelIntento.NO_SALIO,
    EstadoDelIntento.NO_SE,
    EstadoDelIntento.NO_SE_COBRO,
)

/**
 * El aviso de la libreta cuando una VENTA llega a un final ([FINALES_DE_VENTA], al cambiar de estado) o se compromete a
 * reversarla (su reverso deja `NINGUNO`). Nunca para una cancelación.
 *
 * Corre DENTRO de la transacción que escribió la fila, antes del commit y con [nueva] ya escrita: lo que el gancho escriba en
 * la misma base queda junto con la fila, y si lanza, la escritura entera se revierte (la fila sigue como estaba). En un
 * barrido (`recuperarAlArrancar` y [Libreta.recuperarSinMotor]) la escritura es el barrido entero, en UNA transacción: si el
 * gancho lanza con una fila, se revierten todas las del barrido, también las que ya había cerrado. [previa] es null cuando la
 * fila nace ya en su final (un corte sin fila). Corre en el hilo de quien escribe: sin red ni esperas, y lo que escriba va por
 * llamadas BLOQUEANTES de un DAO de esa misma base (una `suspend` corre en otra conexión, fuera de esta transacción, y espera
 * el candado de escritura que esta misma transacción tiene).
 */
public fun interface AlTerminarUnaVenta {
    public fun alTerminar(previa: IntentoEntity?, nueva: IntentoEntity)
}
