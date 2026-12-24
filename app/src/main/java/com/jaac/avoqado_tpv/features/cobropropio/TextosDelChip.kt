package com.jaac.avoqado_tpv.features.cobropropio

import com.avoqado.motorlab.AvisoDelLector

/** Bloque 2: lo que dice la pantalla cuando se cobra insertando la tarjeta. */
internal object TextosDelChip {
    const val TECLEA_TU_NIP = "Teclea tu NIP en la terminal"

    /** El segundo aviso y los que sigan: el NIP anterior no valió; el lector no sabe por qué. */
    const val VUELVE_A_TECLEAR_TU_NIP = "Vuelve a teclear tu NIP"

    /** A la tarjeta le queda uno: si también falla, bloquea su NIP. Gana a los otros dos, aunque sea el primer aviso. */
    const val ULTIMO_INTENTO_DE_NIP = "Último intento de NIP"
    const val NO_RETIRES_LA_TARJETA = "No retires la tarjeta"

    /** La ranura no quedó lista: esta venta sólo se puede cobrar acercando la tarjeta. */
    const val ESPERA_SOLO_ANTENA = "Acerca la tarjeta"

    /** A meses sin intereses sólo se cobra por el chip: la antena nunca se abre. */
    const val ESPERA_SOLO_CHIP = "Inserta la tarjeta"
    const val RETIRA_LA_TARJETA = "Retira la tarjeta"

    /** Mientras la antena escucha, el lector no mira la ranura: el aviso sigue puesto aunque ya sacaran la tarjeta, y no afirma que hay una. */
    const val SI_HAY_UNA_TARJETA_SACALA = "Si hay una tarjeta en la ranura, sácala"
    const val PARA_INSERTAR_VUELVE_A_COBRAR = "Para insertar, vuelve a cobrar"

    /** El chip no contestó: se vuelve a intentar en la misma venta. */
    const val METELA_OTRA_VEZ = "Saca la tarjeta y métela otra vez"
    const val NO_SE_LEYO_EL_CHIP = "No se leyó el chip"

    const val NO_SE_TECLEO_EL_NIP = "No se cobró: no se tecleó el NIP"

    /** También sale con el NIP ya bloqueado: la terminal ni lo pide. */
    const val NIP_INCORRECTO = "No se cobró: NIP incorrecto o bloqueado"
    const val SE_RETIRO_LA_TARJETA = "No se cobró: se retiró la tarjeta"
    const val ACERCA_LA_TARJETA = "No se cobró: toca «Reintentar» y acerca la tarjeta"
    const val NECESITA_REINICIARSE = "No se cobró: la terminal necesita reiniciarse"
    const val REINICIAR = "Reiniciar"
}

internal fun textoDeLaCausa(c: CausaDelNoSeCobro): String = when (c) {
    CausaDelNoSeCobro.NIP_NO_TECLEADO -> TextosDelChip.NO_SE_TECLEO_EL_NIP
    CausaDelNoSeCobro.NIP_INCORRECTO -> TextosDelChip.NIP_INCORRECTO
    CausaDelNoSeCobro.TARJETA_RETIRADA -> TextosDelChip.SE_RETIRO_LA_TARJETA
    CausaDelNoSeCobro.ACERCA_LA_TARJETA -> TextosDelChip.ACERCA_LA_TARJETA
    CausaDelNoSeCobro.REINICIAR -> TextosDelChip.NECESITA_REINICIARSE
}

/** Lo que pide el lector a media venta: lo que manda, en grande, y abajo el paso que sigue o el porqué. */
internal data class Franja(val grande: String, val chica: String? = null)

/** `null` = el lector no pide nada y no hay franja. */
internal fun textoDeLaFranja(aviso: AvisoDelLector): Franja? = when (aviso) {
    is AvisoDelLector.PideNip -> Franja(
        TextosDelChip.NO_RETIRES_LA_TARJETA,
        when {
            aviso.ultimo -> TextosDelChip.ULTIMO_INTENTO_DE_NIP
            aviso.n >= 2 -> TextosDelChip.VUELVE_A_TECLEAR_TU_NIP
            else -> TextosDelChip.TECLEA_TU_NIP
        },
    )
    is AvisoDelLector.NoRetiresLaTarjeta -> Franja(TextosDelChip.NO_RETIRES_LA_TARJETA)
    is AvisoDelLector.RetiraLaTarjeta -> Franja(TextosDelChip.RETIRA_LA_TARJETA)
    is AvisoDelLector.RetiraLaAnterior -> Franja(TextosDelChip.SI_HAY_UNA_TARJETA_SACALA, TextosDelChip.PARA_INSERTAR_VUELVE_A_COBRAR)
    is AvisoDelLector.MeteOtraVez -> Franja(TextosDelChip.METELA_OTRA_VEZ, TextosDelChip.NO_SE_LEYO_EL_CHIP)
    AvisoDelLector.Nada -> null
}

/** El lector está leyendo el chip: la espera deja de pedir la tarjeta. En los de retirarla puede haber una en la ranura, pero nadie la lee. */
internal fun tarjetaAdentro(aviso: AvisoDelLector): Boolean = when (aviso) {
    is AvisoDelLector.PideNip, is AvisoDelLector.NoRetiresLaTarjeta -> true
    is AvisoDelLector.RetiraLaTarjeta, is AvisoDelLector.RetiraLaAnterior, is AvisoDelLector.MeteOtraVez, AvisoDelLector.Nada -> false
}

/** El centro ya dijo «Procesando chip...»: no vuelve a pedir la tarjeta, salvo que el lector pida meterla otra vez. */
internal fun sigueConElChip(antes: Boolean, aviso: AvisoDelLector): Boolean =
    tarjetaAdentro(aviso) || (antes && aviso !is AvisoDelLector.MeteOtraVez)

/** La antena está apagada: ni el texto ([textoDeEspera]) ni el dibujo de la espera pueden pedir que acerquen la tarjeta. */
internal fun soloSeInserta(isRefund: Boolean, aviso: AvisoDelLector, soloChip: Boolean): Boolean =
    !isRefund && (soloChip || aviso is AvisoDelLector.MeteOtraVez)

/**
 * El texto de la espera de la tarjeta. El reembolso del SDK conserva el suyo; el del motor sólo se lee sin contacto ([soloAntena]). Con
 * `MeteOtraVez` la antena está apagada hasta que saquen la tarjeta que no contestó: pedir que acerquen una no serviría. Con [soloChip] (a
 * meses) nunca se pide acercarla.
 */
internal fun textoDeEspera(soloAntena: Boolean, isRefund: Boolean, aviso: AvisoDelLector, soloChip: Boolean = false): String = when {
    isRefund -> if (soloAntena) TextosDeLaDevolucion.ACERCA_LA_MISMA else "Acerca o inserta la tarjeta para reembolso"
    aviso is AvisoDelLector.MeteOtraVez -> TextosDelChip.METELA_OTRA_VEZ
    soloChip -> TextosDelChip.ESPERA_SOLO_CHIP
    soloAntena -> TextosDelChip.ESPERA_SOLO_ANTENA
    else -> "Acerca o inserta la tarjeta"
}
