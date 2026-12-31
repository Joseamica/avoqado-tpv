package com.jaac.avoqado_tpv.features.timeclock.presentation

/**
 * Types of photos that can be captured during clock-in/out flow.
 * Used to drive multi-step photo capture with different UI text per type.
 */
enum class PhotoType {
    CLOCK_IN_SELFIE,   // Existing verification selfie (clock-in)
    FACADE,            // Panoramic store front photo (clock-in)
    DEPOSIT_VOUCHER,   // Bank deposit receipt photo (clock-out)
    CLOCK_OUT_SELFIE   // Selfie at checkout (clock-out, after deposit voucher)
}

/**
 * Reasons for skipping checkout photos.
 * Stored with the time entry for audit trail.
 */
enum class CheckoutSkipReason(val displayName: String) {
    NO_SYSTEM("Sin sistema"),
    NO_SALES("No hubo ventas"),
    EMERGENCY("Emergencia"),
    OTHER("Otro")
}

/** Lo que se ve en el reloj checador. A él sólo se llega desde Inicio, con la persona adentro y su entrada o su salida ya pedida. */
sealed class TimeclockState {

    /** Se está guardando o mandando. */
    data class Processing(val message: String) : TimeclockState()

    /** Falta esa foto. @param canSkip el puesto de la persona la puede omitir. */
    data class RequiresPhoto(val staffName: String, val canSkip: Boolean, val photoType: PhotoType) : TimeclockState()

    /** La cámara está abierta. */
    data class CapturingPhoto(val photoType: PhotoType) : TimeclockState()

    /** La foto que tomó, antes de confirmarla. */
    data class PhotoPreview(val staffName: String, val localPath: String, val photoType: PhotoType) : TimeclockState()

    /** Lo que la persona tiene que leer antes de irse. @param aviso la checada que ya leyó: sale de la terminal con «Listo». */
    data class Resultado(val titulo: String, val detalle: String? = null, val aviso: String? = null) : TimeclockState()

    /** No se guardó nada. */
    data class Error(val message: String, val sePuedeReintentar: Boolean = true) : TimeclockState()

    /** Quedó, o la canceló: de vuelta a Inicio. */
    data object Terminado : TimeclockState()
}
