package com.avoqado.cobropropio.admision

import com.avoqado.cobropropio.dominio.Cvm
import com.avoqado.cobropropio.dominio.Entrada
import com.avoqado.cobropropio.dominio.Lectura
import com.avoqado.cobropropio.dominio.Marca
import com.avoqado.cobropropio.dominio.Medio
import com.avoqado.cobropropio.dominio.Operacion
import com.avoqado.cobropropio.dominio.ResultadoKernel
import com.avoqado.cobropropio.fixtures.LecturasDePrueba
import com.avoqado.cobropropio.fixtures.LecturasDePrueba.con
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TablaDeAdmisionTest {

    private val venta = Operacion.VENTA
    private val cancelacion = Operacion.CANCELACION

    private fun admite(lectura: Lectura, marca: Marca, medio: Medio, operacion: Operacion, importe: Long = 100) =
        assertEquals(Admision.Admitida(Combinacion(marca, medio, Entrada.SIN_CONTACTO, operacion)),
            TablaDeAdmision.evaluar(lectura, operacion, importe))

    private fun niega(motivo: MotivoNoAdmitida, lectura: Lectura, operacion: Operacion = venta, importe: Long = 100) =
        assertEquals(Admision.NoAdmitida(motivo), TablaDeAdmision.evaluar(lectura, operacion, importe))

    // ── Las 13 combinaciones medidas con $1 real ──

    @Test fun `visa plastico venta`() = admite(LecturasDePrueba.visaPlasticoVenta(), Marca.VISA, Medio.PLASTICO, venta)
    @Test fun `visa plastico cancelacion`() =
        admite(LecturasDePrueba.visaPlasticoCancelacion(), Marca.VISA, Medio.PLASTICO, cancelacion)
    @Test fun `visa plastico extranjera cancelacion pide banco`() =
        admite(LecturasDePrueba.visaPlasticoExtranjeraCancelacion(), Marca.VISA, Medio.PLASTICO, cancelacion)
    @Test fun `visa celular venta`() = admite(LecturasDePrueba.visaCelularVenta(), Marca.VISA, Medio.CELULAR, venta)
    @Test fun `visa celular cancelacion con codigo -27`() =
        admite(LecturasDePrueba.visaCelularCancelacion(), Marca.VISA, Medio.CELULAR, cancelacion)
    @Test fun `mastercard plastico venta`() =
        admite(LecturasDePrueba.mastercardPlasticoVenta(), Marca.MASTERCARD, Medio.PLASTICO, venta)
    @Test fun `mastercard plastico cancelacion`() =
        admite(LecturasDePrueba.mastercardPlasticoCancelacion(), Marca.MASTERCARD, Medio.PLASTICO, cancelacion)
    @Test fun `mastercard celular venta`() =
        admite(LecturasDePrueba.mastercardCelularVenta(), Marca.MASTERCARD, Medio.CELULAR, venta)
    @Test fun `mastercard celular cancelacion`() =
        admite(LecturasDePrueba.mastercardCelularCancelacion(), Marca.MASTERCARD, Medio.CELULAR, cancelacion)
    @Test fun `amex plastico venta`() = admite(LecturasDePrueba.amexPlasticoVenta(), Marca.AMEX, Medio.PLASTICO, venta)
    @Test fun `amex plastico cancelacion`() =
        admite(LecturasDePrueba.amexPlasticoCancelacion(), Marca.AMEX, Medio.PLASTICO, cancelacion)
    @Test fun `amex celular venta`() = admite(LecturasDePrueba.amexCelularVenta(), Marca.AMEX, Medio.CELULAR, venta)
    @Test fun `amex celular cancelacion`() =
        admite(LecturasDePrueba.amexCelularCancelacion(), Marca.AMEX, Medio.CELULAR, cancelacion)

    @Test fun `la tabla trae los 17 perfiles medidos y el importe real`() {
        assertEquals(17, Perfiles.MEDIDOS.size)
        admite(LecturasDePrueba.mastercardPlasticoVenta(12_345), Marca.MASTERCARD, Medio.PLASTICO, venta, 12_345)
        // Mastercard sí devuelve el 9F03: si falta, la lectura está incompleta (Visa y Amex nunca lo traen)
        niega(MotivoNoAdmitida.LECTURA_INCOMPLETA, LecturasDePrueba.mastercardPlasticoVenta().con(sin = setOf(0x9F03)))
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F03 to "000000000001")))
    }

    // ── D14 · arriba del límite el lector reporta FIRMA: sólo se admite al devolver, con el plástico y sin contacto ──

    private val conFirma = 200_000L

    /** Con firma, el método del 9F34 es 1E; el 1E0302 de Visa es su relleno de siempre. Lo que traen las demás no está medido. */
    private fun Lectura.firmada(tag9F34: String = if (kernel == Marca.VISA) "1E0302" else "1E0300") =
        con(cvm = Cvm.FIRMA, tags = mapOf(0x9F34 to tag9F34))

    private fun admiteFirmada(lectura: Lectura, marca: Marca) {
        admite(lectura, marca, Medio.PLASTICO, cancelacion, conFirma)
        assertEquals("encaja en una sola fila", 1,
            Perfiles.MEDIDOS.count { TablaDeAdmision.evaluar(lectura, cancelacion, conFirma, listOf(it)) is Admision.Admitida })
    }

    @Test fun `con firma, visa plastico cancelacion`() = admiteFirmada(LecturasDePrueba.visaPlasticoCancelacion(conFirma).firmada(), Marca.VISA)
    @Test fun `con firma, visa plastico extranjera cancelacion`() =
        admiteFirmada(LecturasDePrueba.visaPlasticoExtranjeraCancelacion(conFirma).firmada(), Marca.VISA)
    @Test fun `con firma, mastercard plastico cancelacion`() {
        // con y sin el bit «seguir si falla», como el 1F de «sin CVM»
        for (tag9F34 in listOf("1E0300", "5E0300"))
            admiteFirmada(LecturasDePrueba.mastercardPlasticoCancelacion(conFirma).firmada(tag9F34), Marca.MASTERCARD)
    }
    @Test fun `con firma, amex plastico cancelacion`() {
        for (tag9F34 in listOf("1E0300", "5E0300")) admiteFirmada(LecturasDePrueba.amexPlasticoCancelacion(conFirma).firmada(tag9F34), Marca.AMEX)
    }

    @Test fun `con firma, ninguna venta sin contacto se admite`() {
        for (plastico in listOf(LecturasDePrueba.visaPlasticoVenta(conFirma), LecturasDePrueba.mastercardPlasticoVenta(conFirma),
            LecturasDePrueba.amexPlasticoVenta(conFirma))) niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, plastico.firmada(), importe = conFirma)
    }

    @Test fun `con firma, el celular no se admite ni al devolver`() {
        for (celular in listOf(LecturasDePrueba.visaCelularVenta(conFirma).firmada(), LecturasDePrueba.amexCelularVenta(conFirma).firmada(),
            LecturasDePrueba.mastercardCelularVenta(conFirma).firmada("3F0002")))
            niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, celular, importe = conFirma)
        for (celular in listOf(LecturasDePrueba.visaCelularCancelacion(conFirma).firmada(), LecturasDePrueba.amexCelularCancelacion(conFirma).firmada(),
            LecturasDePrueba.mastercardCelularCancelacion(conFirma).firmada("3F0002")))
            niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, celular, cancelacion, conFirma)
    }

    @Test fun `al devolver, el 9F34 tiene que decir lo mismo que el lector`() {
        val mastercard = LecturasDePrueba.mastercardPlasticoCancelacion(conFirma)
        val amex = LecturasDePrueba.amexPlasticoCancelacion(conFirma)
        // el lector dice firma y el 9F34 no: sin CVM, sin CVM del celular, NIP y nada
        for (tag9F34 in listOf("1F0002", "1F0000", "3F0002", "440302", "000000")) for (plastico in listOf(
            LecturasDePrueba.visaPlasticoCancelacion(conFirma), LecturasDePrueba.visaPlasticoExtranjeraCancelacion(conFirma), mastercard, amex))
            niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, plastico.firmada(tag9F34), cancelacion, conFirma)
        // y al revés; en Visa no aplica, porque su 1E0302 es relleno
        for (tag9F34 in listOf("1E0300", "1E0302")) for (plastico in listOf(mastercard, amex))
            niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, plastico.con(tags = mapOf(0x9F34 to tag9F34)), cancelacion, conFirma)
    }

    /** Medido el 25-dic: la Visa de plástico contesta igual que la del celular, así que entra por su fila. Una fila propia las volvería ambiguas. */
    @Test fun `arriba del limite, visa plastico se devuelve por la fila del celular`() = admite(
        LecturasDePrueba.visaPlasticoCancelacion(conFirma).con(resultado = ResultadoKernel.NEGADA_SIN_BANCO, codigoKernel = -27),
        Marca.VISA, Medio.CELULAR, cancelacion, conFirma)

    // ── D15 · arriba del límite el celular ya comprobó a su dueño: se cobra y se devuelve ──

    /** Lo que contestó la PAX con un iPhone arriba del límite (25-dic, con los parámetros de prueba y con los de producción). */
    private fun Lectura.comprobadaEnElCelular() = when (kernel) {
        Marca.MASTERCARD -> con(cvm = Cvm.DISPOSITIVO, tags = mapOf(0x9F34 to "010002"))
        else -> con(cvm = Cvm.SIN_CVM, tags = mapOf(0x9F34 to "410302")) // Amex: el lector dice «sin CVM»; lo comprobado va en el 9F34 y el 9F71
    }

    private fun niegaArribaDelLimite(vararg lecturas: Pair<Lectura, Operacion>) {
        for ((lectura, operacion) in lecturas) niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, lectura, operacion, conFirma)
    }

    @Test fun `comprobada en el celular, mastercard y amex se cobran y se devuelven`() {
        admite(LecturasDePrueba.mastercardCelularVenta(conFirma).comprobadaEnElCelular(), Marca.MASTERCARD, Medio.CELULAR, venta, conFirma)
        admite(LecturasDePrueba.mastercardCelularCancelacion(conFirma).comprobadaEnElCelular(), Marca.MASTERCARD, Medio.CELULAR, cancelacion, conFirma)
        for (sinElBit in listOf(emptyMap(), mapOf(0x9F34 to "010302"))) { // con y sin «seguir si falla», como la firma
            admite(LecturasDePrueba.amexCelularVenta(conFirma).comprobadaEnElCelular().con(tags = sinElBit), Marca.AMEX, Medio.CELULAR, venta, conFirma)
            admite(LecturasDePrueba.amexCelularCancelacion(conFirma).comprobadaEnElCelular().con(tags = sinElBit), Marca.AMEX, Medio.CELULAR, cancelacion,
                conFirma)
        }
    }

    @Test fun `comprobada en el celular, amex exige el 9F71 y que no venga el 9F67`() {
        niegaArribaDelLimite(LecturasDePrueba.amexPlasticoVenta(conFirma).comprobadaEnElCelular() to venta, // el plástico: al revés
            LecturasDePrueba.amexPlasticoCancelacion(conFirma).comprobadaEnElCelular() to cancelacion)
        for ((celular, operacion) in listOf(LecturasDePrueba.amexCelularVenta(conFirma) to venta, LecturasDePrueba.amexCelularCancelacion(conFirma) to cancelacion))
            niegaArribaDelLimite(celular.comprobadaEnElCelular().con(tags = mapOf(0x9F67 to "010203")) to operacion, // las dos señales
                celular.comprobadaEnElCelular().con(sin = setOf(0x9F71)) to operacion) // ninguna
    }

    @Test fun `comprobada en el celular, el 9F34 tiene que decir lo mismo que el lector`() {
        val mastercard = listOf(LecturasDePrueba.mastercardCelularVenta(conFirma) to venta, LecturasDePrueba.mastercardCelularCancelacion(conFirma) to cancelacion)
        for ((celular, operacion) in mastercard) {
            for (otro in listOf("3F0002", "1F0002", "1E0300", "010001"))
                niegaArribaDelLimite(celular.con(cvm = Cvm.DISPOSITIVO, tags = mapOf(0x9F34 to otro)) to operacion)
            niegaArribaDelLimite(celular.con(tags = mapOf(0x9F34 to "010002")) to operacion) // el lector dice «sin CVM»
        }
        val amex = listOf(LecturasDePrueba.amexCelularVenta(conFirma) to venta, LecturasDePrueba.amexCelularCancelacion(conFirma) to cancelacion)
        for ((celular, operacion) in amex) {
            for (otro in listOf("410301", "410300", "440302", "5E0300")) niegaArribaDelLimite(celular.con(tags = mapOf(0x9F34 to otro)) to operacion)
            niegaArribaDelLimite(celular.comprobadaEnElCelular().con(cvm = Cvm.DISPOSITIVO) to operacion) // no se ha visto en Amex
        }
    }

    // ── Negativas ──

    @Test fun `lectura que no encaja en ningun perfil no se admite`() {
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.visaPlasticoMexicanaCancelacionPideBanco(), cancelacion)
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.amexConLasDosSenales())
        // sin marca conocida (Discover, JCB, Carnet…): no hay perfil
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.mastercardPlasticoVenta().con(kernel = null))
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.visaPlasticoVenta().con(cvm = Cvm.FIRMA))
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.visaPlasticoVenta().con(codigoKernel = -1))
        // el -27 sólo vale al devolver a una Visa
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.mastercardCelularCancelacion().con(codigoKernel = -27), cancelacion)
        // el 3F0002 de Mastercard en el celular no es señal en Visa, ni el CVM del teléfono en Mastercard
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F34 to "3F0002")))
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, LecturasDePrueba.mastercardPlasticoVenta().con(cvm = Cvm.DISPOSITIVO))
        // la Visa extranjera exige un 5F28 que no sea el de México
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO,
            LecturasDePrueba.visaPlasticoExtranjeraCancelacion().con(sin = setOf(0x5F28)), cancelacion)
        // y falla cerrado: un 5F28 que no son 4 dígitos (el «484» de México recortado) nunca cuenta como extranjero
        for (pais in listOf("484", "840", "08400", "084A"))
            niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO,
                LecturasDePrueba.visaPlasticoExtranjeraCancelacion().con(tags = mapOf(0x5F28 to pais)), cancelacion)
    }

    @Test fun `lectura ambigua entre plastico y celular no se admite`() {
        val lectura = LecturasDePrueba.amexPlasticoVenta().con(sin = setOf(0x9F67))
        val plastico = PerfilMedido(Combinacion(Marca.AMEX, Medio.PLASTICO, Entrada.SIN_CONTACTO, venta),
            setOf(ResultadoKernel.PIDE_BANCO), setOf(0), setOf(Cvm.SIN_CVM), null, emptySet(), emptySet())
        val celular = plastico.copy(combinacion = plastico.combinacion.copy(medio = Medio.CELULAR))
        assertEquals(Admision.NoAdmitida(MotivoNoAdmitida.PERFIL_AMBIGUO),
            TablaDeAdmision.evaluar(lectura, venta, 100, listOf(plastico, celular)))
        // dos perfiles del mismo medio no son ambigüedad
        assertEquals(Admision.Admitida(plastico.combinacion),
            TablaDeAdmision.evaluar(lectura, venta, 100, listOf(plastico, plastico.copy(codigoKernel = setOf(0, -2)))))
        // y la tabla real no tiene dos perfiles que se pisen con las lecturas medidas
        niega(MotivoNoAdmitida.PERFIL_NO_MEDIDO, lectura)
    }

    @Test fun `chip no se admite todavia`() {
        niega(MotivoNoAdmitida.CHIP_TODAVIA_NO, LecturasDePrueba.visaPlasticoVenta().con(entrada = Entrada.CHIP))
        niega(MotivoNoAdmitida.CHIP_TODAVIA_NO, LecturasDePrueba.amexPlasticoCancelacion().con(entrada = Entrada.CHIP), cancelacion)
    }

    @Test fun `cvm pin no se admite`() {
        niega(MotivoNoAdmitida.PIDE_NIP, LecturasDePrueba.visaPlasticoVenta().con(cvm = Cvm.PIN))
        niega(MotivoNoAdmitida.PIDE_NIP, LecturasDePrueba.mastercardCelularVenta().con(cvm = Cvm.PIN))
        niega(MotivoNoAdmitida.PIDE_NIP, LecturasDePrueba.visaCelularCancelacion().con(cvm = Cvm.PIN), cancelacion)
    }

    @Test fun `importe distinto no se admite`() {
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.visaPlasticoVenta(), importe = 200)
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.amexPlasticoVenta(12_345), importe = 12_346)
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.visaPlasticoVenta(), importe = 0)
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.visaPlasticoVenta(), importe = -100)
        niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, LecturasDePrueba.mastercardPlasticoVenta().con(tags = mapOf(0x9F03 to "000000000001")))
    }

    /**
     * Bloque 4-L · L-b: el laboratorio cobra montos distintos de $1 (en la PAX, hasta $100 con la tarjeta de laboratorio).
     * `TablaDeAdmision` es `internal` y la app de laboratorio no la puede preguntar: se afirma aquí. Las seis ventas medidas,
     * Amex incluida, se admiten con el importe REAL de la venta; con el 9F02 de otro importe, no.
     */
    @Test fun `las seis ventas medidas se admiten con importes distintos de un peso`() {
        val ventas: List<Triple<Marca, Medio, (Long) -> Lectura>> = listOf(
            Triple(Marca.VISA, Medio.PLASTICO, LecturasDePrueba::visaPlasticoVenta),
            Triple(Marca.VISA, Medio.CELULAR, LecturasDePrueba::visaCelularVenta),
            Triple(Marca.MASTERCARD, Medio.PLASTICO, LecturasDePrueba::mastercardPlasticoVenta),
            Triple(Marca.MASTERCARD, Medio.CELULAR, LecturasDePrueba::mastercardCelularVenta),
            Triple(Marca.AMEX, Medio.PLASTICO, LecturasDePrueba::amexPlasticoVenta),
            Triple(Marca.AMEX, Medio.CELULAR, LecturasDePrueba::amexCelularVenta),
        )
        for ((marca, medio, lectura) in ventas) for (importe in listOf(1L, 99L, 101L, 2_550L, 10_000L, 999_999_999_999L)) {
            admite(lectura(importe), marca, medio, venta, importe)
            niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, lectura(importe), importe = importe + 1)
            if (importe > 1) niega(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, lectura(importe), importe = importe - 1)
        }
    }

    @Test fun `moneda distinta no se admite`() {
        niega(MotivoNoAdmitida.MONEDA_O_PAIS, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x5F2A to "0840")))
        niega(MotivoNoAdmitida.MONEDA_O_PAIS, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F1A to "0840")))
        niega(MotivoNoAdmitida.MONEDA_O_PAIS,
            LecturasDePrueba.visaPlasticoExtranjeraCancelacion().con(tags = mapOf(0x9F1A to "0840")), cancelacion)
    }

    @Test fun `venta exige 9C 00 y cancelacion 9C 20`() {
        niega(MotivoNoAdmitida.TIPO_DE_OPERACION, LecturasDePrueba.amexPlasticoCancelacion(), venta)
        niega(MotivoNoAdmitida.TIPO_DE_OPERACION, LecturasDePrueba.amexPlasticoVenta(), cancelacion)
        niega(MotivoNoAdmitida.TIPO_DE_OPERACION, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9C to "09")))
    }

    @Test fun `venta con APROBADA_SIN_BANCO no se admite`() {
        val visa = LecturasDePrueba.visaPlasticoCancelacion().con(tags = mapOf(0x9C to "00"))
        assertFalse(TablaDeAdmision.evaluar(visa, venta, 100) is Admision.Admitida)
        val mc = LecturasDePrueba.mastercardPlasticoCancelacion().con(tags = mapOf(0x9C to "00"))
        assertFalse(TablaDeAdmision.evaluar(mc, venta, 100) is Admision.Admitida)
        // y una venta que pide banco con AAC tampoco: pedir banco exige ARQC
        niega(MotivoNoAdmitida.CRIPTOGRAMA, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F27 to "00")))
        niega(MotivoNoAdmitida.CRIPTOGRAMA, LecturasDePrueba.visaPlasticoCancelacion().con(tags = mapOf(0x9F27 to "80")), cancelacion)
        niega(MotivoNoAdmitida.CRIPTOGRAMA, LecturasDePrueba.visaPlasticoVenta().con(resultado = ResultadoKernel.OTRO))
    }

    @Test fun `kernel visa con bin 5 no se admite`() {
        niega(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, LecturasDePrueba.mastercardPlasticoVenta().con(kernel = Marca.VISA))
        niega(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, LecturasDePrueba.visaPlasticoVenta().con(kernel = Marca.AMEX))
        niega(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, LecturasDePrueba.amexPlasticoVenta()
            .con(kernel = Marca.MASTERCARD, tags = mapOf(0x9F03 to "000000000000")))
        niega(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, LecturasDePrueba.amexPlasticoVenta()
            .con(tags = mapOf(0x57 to LecturasDePrueba.banda("3782822463100055"))))
    }

    @Test fun `9F26 en ceros no se admite`() {
        niega(MotivoNoAdmitida.CRIPTOGRAMA, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F26 to "0".repeat(16))))
        niega(MotivoNoAdmitida.CRIPTOGRAMA, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F37 to "0".repeat(8))))
        niega(MotivoNoAdmitida.LECTURA_INCOMPLETA, LecturasDePrueba.visaPlasticoVenta().con(sin = setOf(0x9F26)))
        niega(MotivoNoAdmitida.LECTURA_INCOMPLETA, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F10 to "06010A03A0000")))
        niega(MotivoNoAdmitida.LECTURA_INCOMPLETA, LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x57 to LecturasDePrueba.PAN_VISA)))
    }

    @Test fun `NoAdmitida no trae texto con tags`() {
        val secretos = listOf(LecturasDePrueba.PAN_VISA, LecturasDePrueba.banda(LecturasDePrueba.PAN_VISA), "A1B2C3D4E5F60718",
            "06010A03A00000", "1E0302", "0840")
        val lecturas = listOf(
            LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F26 to "A1B2C3D4E5F6071")),
            LecturasDePrueba.visaPlasticoVenta().con(kernel = Marca.MASTERCARD),
            LecturasDePrueba.visaPlasticoVenta().con(tags = mapOf(0x9F34 to "3F0000")),
            LecturasDePrueba.visaPlasticoExtranjeraCancelacion().con(tags = mapOf(0x9C to "00")),
        )
        for (lectura in lecturas) {
            val texto = TablaDeAdmision.evaluar(lectura, venta, 100).toString()
            secretos.forEach { assertFalse("$texto deja ver un dato", texto.contains(it)) }
        }
    }

    // ── Bloque 2: chip con NIP fuera de línea, sólo Mastercard, Visa y Amex, y sólo con sus perfiles en la lista ──

    private val conChip = Perfiles.MEDIDOS + Perfiles.CHIP

    /** Una venta por chip buena de cada marca medida: lo de abajo vale para las tres. */
    private val buenas = mapOf(
        Marca.MASTERCARD to LecturasDePrueba.mastercardChipVenta(),
        Marca.VISA to LecturasDePrueba.visaChipVenta(),
        Marca.AMEX to LecturasDePrueba.amexChipVenta(),
    )

    /** La misma lectura con otro 9F34 y, si se dice, otro 95. */
    private fun Lectura.nip(tag9F34: String, tvr: String = tags.getValue(0x95)) = con(tags = mapOf(0x9F34 to tag9F34, 0x95 to tvr))

    private fun admiteChip(marca: Marca, lectura: Lectura, importe: Long = 100) = assertEquals(
        Admision.Admitida(Combinacion(marca, Medio.PLASTICO, Entrada.CHIP, venta)),
        TablaDeAdmision.evaluar(lectura, venta, importe, conChip))

    private fun niegaChip(motivo: MotivoNoAdmitida, lectura: Lectura, operacion: Operacion = venta) = assertEquals(
        "kernel ${lectura.kernel}, 84 ${lectura.tags[0x84]}, 9F34 ${lectura.tags[0x9F34]}",
        Admision.NoAdmitida(motivo), TablaDeAdmision.evaluar(lectura, operacion, 100, conChip))

    @Test fun `c0 con MEDIDOS la venta por chip con NIP verificado es CHIP_TODAVIA_NO en las tres marcas`() {
        for (buena in buenas.values) niega(MotivoNoAdmitida.CHIP_TODAVIA_NO, buena)
    }

    /** Lo que midió la PAX el 22-dic, escrito aquí: si el fixture se aparta de eso, truena. */
    @Test fun `c1 Visa y Amex por chip con los tags medidos se admiten, cada una en su combinacion`() {
        for ((marca, tvr) in listOf(Marca.VISA to "0080008000", Marca.AMEX to "0000008000")) {
            val medida = buenas.getValue(marca)
            assertEquals(listOf("440302", tvr, "80"), listOf(0x9F34, 0x95, 0x9F27).map { medida.tags[it] })
            admiteChip(marca, medida)
        }
    }

    @Test fun `c2 por chip con NIP verificado se admite en las tres marcas`() {
        for ((marca, buena) in buenas) {
            admiteChip(marca, buena)
            admiteChip(marca, buena.con(tags = mapOf(0x9F02 to "000000012345")), 12_345)
            // métodos 01 (en claro) y 04 (cifrado), con y sin el bit «seguir si falla»
            for (tag9F34 in listOf("010302", "410302", "040302", "440302")) admiteChip(marca, buena.nip(tag9F34))
        }
    }

    @Test fun `c3 Enter vacio por chip es NIP_NO_TECLEADO`() {
        for (buena in buenas.values) {
            niegaChip(MotivoNoAdmitida.NIP_NO_TECLEADO, buena.nip("1E0300", "0000080000")) // como se midió: el kernel pasó a firma
            niegaChip(MotivoNoAdmitida.NIP_NO_TECLEADO, buena.nip("440302", "0000080000"))
            // el veredicto del NIP va antes que los largos
            niegaChip(MotivoNoAdmitida.NIP_NO_TECLEADO, buena.nip("1E0300", "0000080000").con(sin = setOf(0x9F26)))
        }
    }

    @Test fun `c4 NIP fallido es NIP_FALLIDO`() {
        for (buena in buenas.values) {
            niegaChip(MotivoNoAdmitida.NIP_FALLIDO, buena.nip("440301"))
            for (tvr in listOf("0000800000", "0000200000", "0000100000")) niegaChip(MotivoNoAdmitida.NIP_FALLIDO, buena.nip("440302", tvr))
        }
    }

    @Test fun `c5 NIP mas firma metodo 03 o 05 es NIP_NO_PERMITIDO`() {
        for (buena in buenas.values) for (tag9F34 in listOf("030302", "430302", "050302", "450302"))
            niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, buena.nip(tag9F34))
    }

    @Test fun `c6 NIP en linea metodo 02 es NIP_NO_PERMITIDO`() {
        for (buena in buenas.values) for (tag9F34 in listOf("020300", "420302")) niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, buena.nip(tag9F34))
    }

    /**
     * 9F34 de una tarjeta que no pide NIP, con lo que el lector dice de cada uno: firma, «sin CVM» cumplido y, si su 82 dice que no comprueba
     * a nadie, el 3F0000 de «no se hizo CVM». Con y sin el bit «seguir si falla».
     */
    private val sinNip = mapOf("1E0300" to Cvm.FIRMA, "5E0300" to Cvm.FIRMA, "1F0302" to Cvm.SIN_CVM, "5F0002" to Cvm.SIN_CVM, "3F0000" to Cvm.SIN_CVM)

    /** Una tarjeta de verdad: la de firma o «sin CVM» sí comprueba a su dueño (82, 3000); sólo la de 3F0000 dice que no (2000). */
    private fun Lectura.sinNip(tag9F34: String, cvm: Cvm, tvr: String = "0000000000") =
        nip(tag9F34, tvr).con(cvm = cvm, tags = mapOf(0x82 to if (tag9F34 == "3F0000") "2000" else "3000"))

    /** D2: su banco la deja pasar con firma o sin comprobación. */
    @Test fun `c7 la tarjeta que no pide NIP se admite por chip en las tres marcas y por cualquier importe`() {
        for ((marca, buena) in buenas) for ((tag9F34, cvm) in sinNip) for (tvr in listOf("0000000000", "0080008000", "0000400000")) {
            val lectura = buena.sinNip(tag9F34, cvm, tvr)
            admiteChip(marca, lectura)
            admiteChip(marca, lectura.con(tags = mapOf(0x9F02 to "000000250000")), 250_000)
        }
    }

    /** 0x10 dice lo mismo si quería el NIP en línea que si el teclado falló: no se sabe, no sale. */
    @Test fun `c7b sin NIP pero con la comprobacion fallida, bloqueada o sin teclear no se admite`() {
        for (buena in buenas.values) for ((tag9F34, cvm) in sinNip) {
            val lectura = { tvr: String -> buena.sinNip(tag9F34, cvm, tvr) }
            for (tvr in listOf("0000800000", "0000100000", "0000900000")) niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, lectura(tvr))
            for (tvr in listOf("0000200000", "0000A00000", "0000300000")) niegaChip(MotivoNoAdmitida.NIP_FALLIDO, lectura(tvr))
            for (tvr in listOf("0000080000", "0000180000", "0000880000")) niegaChip(MotivoNoAdmitida.NIP_NO_TECLEADO, lectura(tvr))
        }
    }

    /** El 1E0302 es lo que el kernel SIN contacto le rellena a toda Visa, haya o no NIP: por chip no prueba nada y nunca se admite. */
    @Test fun `c7c un 9F34 que no es de firma ni de sin CVM, o con otro resultado, no se admite`() {
        val malos = listOf("1E0302", "1E0301", "1F0300", "1F0000", "1F0301", "3F0001", "3F0002", "000000", "060302", "1D0302", "200302")
        for (buena in buenas.values) {
            for (tag9F34 in malos) for (cvm in Cvm.entries)
                niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, buena.nip(tag9F34, "0000000000").con(cvm = cvm))
            // La tarjeta sí comprueba (82, 0x10) y no se hizo, o no se sabe si comprueba.
            val noSeHizo = buena.nip("3F0000", "0000000000").con(cvm = Cvm.SIN_CVM)
            for (tag82 in listOf("3000", "1800")) niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, noSeHizo.con(tags = mapOf(0x82 to tag82)))
            niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, noSeHizo.con(sin = setOf(0x82)))
        }
    }

    /** OTRO es lo que dice el lector cuando el NIP se pidió y el kernel acabó en firma o sin CVM. */
    @Test fun `c7d sin NIP el lector y el 9F34 tienen que decir lo mismo`() {
        for (buena in buenas.values) for ((tag9F34, suyo) in sinNip) for (cvm in Cvm.entries - suyo)
            niegaChip(MotivoNoAdmitida.PERFIL_NO_MEDIDO, buena.sinNip(tag9F34, cvm))
    }

    @Test fun `c7e sin NIP tampoco se admite una cancelacion ni otra marca, y valen las reglas comunes`() {
        for (buena in buenas.values) {
            val lectura = buena.sinNip("1E0300", Cvm.FIRMA)
            niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO, lectura.con(tags = mapOf(0x9C to "20")), cancelacion)
            niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO, lectura.con(kernel = null, tags = mapOf(0x84 to "A0000000651010")))
            niegaChip(MotivoNoAdmitida.CRIPTOGRAMA, lectura.con(tags = mapOf(0x9F27 to "00")))
            niegaChip(MotivoNoAdmitida.LECTURA_INCOMPLETA, lectura.con(sin = setOf(0x57)))
            niega(MotivoNoAdmitida.CHIP_TODAVIA_NO, lectura) // con MEDIDOS, el chip sigue cerrado
        }
    }

    @Test fun `c8 una cancelacion por chip es CHIP_TODAVIA_NO`() {
        for (buena in buenas.values) niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO, buena.con(tags = mapOf(0x9C to "20")), cancelacion)
        // ni las de plástico medidas, si entraran por chip
        for ((marca, plastico) in listOf(
            Marca.MASTERCARD to LecturasDePrueba.mastercardPlasticoCancelacion(), Marca.VISA to LecturasDePrueba.visaPlasticoCancelacion(),
            Marca.VISA to LecturasDePrueba.visaPlasticoExtranjeraCancelacion(), Marca.AMEX to LecturasDePrueba.amexPlasticoCancelacion(),
        )) niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO,
            plastico.con(entrada = Entrada.CHIP, tags = mapOf(0x84 to buenas.getValue(marca).tags.getValue(0x84))), cancelacion)
    }

    @Test fun `c9 sin contacto con cvm PIN sigue siendo PIDE_NIP`() {
        for (plastico in listOf(
            LecturasDePrueba.mastercardPlasticoVenta(), LecturasDePrueba.visaPlasticoVenta(), LecturasDePrueba.amexPlasticoVenta(),
        )) niegaChip(MotivoNoAdmitida.PIDE_NIP, plastico.con(cvm = Cvm.PIN))
        // ni con todo lo demás de una lectura de chip buena
        for (buena in buenas.values)
            niegaChip(MotivoNoAdmitida.PIDE_NIP, buena.con(entrada = Entrada.SIN_CONTACTO, tags = mapOf(0x9F03 to "000000000000")))
    }

    @Test fun `c10 por chip con 4F y sin 84 es CHIP_TODAVIA_NO`() {
        for (buena in buenas.values)
            niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO, buena.con(tags = mapOf(0x4F to buena.tags.getValue(0x84)), sin = setOf(0x84)))
    }

    @Test fun `c11 la lectura de chip no necesita 9F1E`() {
        // ni los que el mensaje omite si faltan
        for ((marca, buena) in buenas) admiteChip(marca, buena.con(sin = setOf(0x9F1E, 0x9F33, 0x9A, 0x9F35, 0x5F34, 0x9F09, 0x50)))
    }

    @Test fun `c12 por chip un 9F03 que falta vale cero y uno con importe se niega`() {
        // Medido en la PAX el 21-dic: el kernel de contacto no lo devuelve. Exigirlo negaba toda Mastercard por chip.
        for ((marca, buena) in buenas) {
            admiteChip(marca, buena.con(sin = setOf(0x9F03)))
            admiteChip(marca, buena.con(tags = mapOf(0x9F03 to "000000000000")))
            niegaChip(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, buena.con(tags = mapOf(0x9F03 to "000000000001")))
            // mal formado no es lo mismo que ausente
            niegaChip(MotivoNoAdmitida.LECTURA_INCOMPLETA, buena.con(tags = mapOf(0x9F03 to "00")))
        }
    }

    @Test fun `c13 por chip sin 57 es LECTURA_INCOMPLETA`() {
        for (buena in buenas.values) niegaChip(MotivoNoAdmitida.LECTURA_INCOMPLETA, buena.con(sin = setOf(0x57)))
    }

    @Test fun `c14 NIP fuera de linea sin resultado 02 o sin 9F34 o 95 es NIP_NO_PERMITIDO`() {
        for (buena in buenas.values) {
            for (tag9F34 in listOf("440300", "010300", "440303")) niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, buena.nip(tag9F34))
            for (falta in listOf(0x9F34, 0x95)) niegaChip(MotivoNoAdmitida.NIP_NO_PERMITIDO, buena.con(sin = setOf(falta)))
        }
    }

    @Test fun `c15 por chip tambien valen las reglas comunes y el perfil completo`() {
        for ((marca, buena) in buenas) {
            niegaChip(MotivoNoAdmitida.CRIPTOGRAMA, buena.con(tags = mapOf(0x9F27 to "40")))
            niegaChip(MotivoNoAdmitida.IMPORTE_NO_COINCIDE, buena.con(tags = mapOf(0x9F02 to "000000000101")))
            for (otra in buenas.keys - marca) niegaChip(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, buena.con(kernel = otra))
            niegaChip(MotivoNoAdmitida.PERFIL_NO_MEDIDO, buena.con(kernel = null))
            niegaChip(MotivoNoAdmitida.PERFIL_NO_MEDIDO, buena.con(cvm = Cvm.SIN_CVM))
            niegaChip(MotivoNoAdmitida.PERFIL_NO_MEDIDO, buena.con(codigoKernel = -1))
        }
    }

    /** Carnet, JCB y un AID que nadie conoce. El lector saca la marca del 84, así que su kernel llega `null`; aquí, también con el del BIN. */
    @Test fun `c16 el AID de otra red por chip es CHIP_TODAVIA_NO`() {
        for ((marca, buena) in buenas) for (aid in listOf("A0000007241010", "A0000000651010", "A0000009990101")) for (kernel in listOf(null, marca))
            niegaChip(MotivoNoAdmitida.CHIP_TODAVIA_NO, buena.con(kernel = kernel, tags = mapOf(0x84 to aid)))
    }

    /** Con las tres marcas abiertas, que el 84 tenga perfil ya no basta: tiene que ser el de ESTA marca, diga lo que diga el kernel. */
    @Test fun `c17 el AID de una marca con el BIN de otra no se admite`() {
        for ((marca, buena) in buenas) for ((otra, suya) in buenas - marca) {
            val cruzada = buena.con(tags = mapOf(0x84 to suya.tags.getValue(0x84)))
            niegaChip(MotivoNoAdmitida.MARCA_Y_BIN_NO_COINCIDEN, cruzada.con(kernel = otra)) // el kernel del AID, como lo entrega el lector
            niegaChip(MotivoNoAdmitida.PERFIL_NO_MEDIDO, cruzada) // el kernel del BIN
        }
    }

    /** Escritas una por una y en este orden: con `Marca.entries` una marca nueva entraría al banco sin medirla, y así truena desde hoy. */
    @Test fun `c18 por chip solo tienen perfil Mastercard, Visa y Amex`() =
        assertEquals(
            listOf(Marca.MASTERCARD, Marca.VISA, Marca.AMEX).flatMap { listOf(it to true, it to false) },
            Perfiles.CHIP.map { it.combinacion.marca to it.nipFueraDeLinea },
        )
}
