package com.jaac.avoqado_tpv.features.tables.domain

private val PALABRA_MESA = Regex("^(mesa|table)(?!\\p{L})[\\s#:.\\-–]*", RegexOption.IGNORE_CASE)
private val DOS_LETRAS = Regex("\\p{L}{2}")
private val CIFRAS = Regex("\\d+")

/**
 * Cómo se nombra una mesa en pantalla, comanda y ticket (hz:3a60856a:D4, 27-nov).
 * El número es texto libre: un plano puede tener «Mesa 1» y «Bar 1». Un número o código («5», «A1», «12B») lleva «Mesa»;
 * lo que ya trae una palabra («Bar 1», «Terraza 3») va tal cual; y nunca «Mesa Mesa 1». Igual que tableName() del DASHBOARD.
 */
fun etiquetaDeMesa(numero: String): String {
    val n = numero.trim()
    val sinPalabra = PALABRA_MESA.replace(n, "").ifBlank { n }
    return if (DOS_LETRAS.containsMatchIn(sinPalabra)) sinPalabra else "Mesa $sinPalabra"
}

/**
 * hz:14c40593:D5: con varias cuentas en una mesa, la primera es «Mesa 4» y las demás «Mesa 4 - 2», «Mesa 4 - 3»… según su [lugar] en la lista
 * del SERVIDOR, igual que en el POS. Si la cuenta tiene nombre, manda su nombre: eso lo ve quien llama.
 */
fun etiquetaDeCuenta(numero: String, lugar: Int): String = etiquetaDeMesa(numero) + if (lugar > 1) " - $lugar" else ""

/** hz:9a3fa1e1:D4: el orden en que una persona cuenta las mesas: M2 va antes que M10 (el del texto las pone al revés). */
internal val ordenDeMesas: Comparator<String> = compareBy { numero -> CIFRAS.replace(numero.trim().lowercase()) { it.value.padStart(9, '0') } }
