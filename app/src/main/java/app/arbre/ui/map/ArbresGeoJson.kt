package app.arbre.ui.map

import kotlin.text.Charsets.US_ASCII

internal const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}"

private val HEADER = "{\"type\":\"FeatureCollection\",\"features\":[".toByteArray(US_ASCII)
private val AFTER_GEOMETRY = ",\"properties\":{\"id\":".toByteArray(US_ASCII)
private val REMARQUABLE = ",\"remarquable\":".toByteArray(US_ASCII)
private val SK = ",\"sk\":".toByteArray(US_ASCII)
private val REMARQUABLE_TRUE = ",\"remarquable\":true".toByteArray(US_ASCII)
private val FEATURE_END = "}}".toByteArray(US_ASCII)
private val COLLECTION_END = "]".toByteArray(US_ASCII)
private val DISCOVERED = ",\"discovered\":1".toByteArray(US_ASCII)
private val DISCOVERED_REMARQUABLE = ",\"discovered_remarquable\":1".toByteArray(US_ASCII)

/**
 * Réécrit l'asset [raw] pour une source d'arbres, en un seul passage :
 *
 * - **Filtre** — avec [onlySks], ne garde que ces espèces, et retire les
 *   remarquables pas encore capturés : isolés sur une carte filtrée, même gris,
 *   ils trahiraient leur position. `null` = corpus complet, où tous restent.
 * - **Découverte** — pose `discovered: 1` sur les arbres débloqués (espèce
 *   capturée, ou remarquable lui-même capturé) et `discovered_remarquable: 1`
 *   sur les remarquables capturés. Supercluster les additionne pour colorer les
 *   clusters (cf. `PinLayers`).
 * - **Compacité** — `remarquable: false` et les 0 ne sont pas écrits : une
 *   propriété absente vaut `false` ou 0. `setGeoJson` copie la chaîne sur le main
 *   thread et MapLibre garde chaque propriété en mémoire, donc chaque octet
 *   compte 220 000 fois.
 *
 * [unlockedSks] doit inclure les `(G, sp.)` débloqués par leur genre (cf.
 * `SpeciesIndex.effectivelyCapturedSpecies`).
 *
 * Travail sur les octets et pas de parseur JSON : l'arbre d'objets de 30 Mo
 * ferait exploser la heap. **Contrat** avec `tools/build_dataset.py`
 * (`separators=(",", ":")`, ordre des clés stable), chaque arbre s'écrit
 *   `{"type":"Feature","geometry":{…},"properties":{"id":N,"remarquable":bool,"sk":N}}`
 * Un écart lève une exception ; `ArbresGeoJsonTest` lit le vrai asset.
 */
internal fun buildArbresGeoJson(
    raw: ByteArray,
    unlockedSks: Set<Int>,
    capturedRemarquables: Set<Long>,
    onlySks: Set<Int>? = null,
): String {
    val out = AsciiBuffer(if (onlySks == null) raw.size else 64 * 1024)
    out.append(HEADER)
    var first = true
    val cursor = AsciiCursor(raw)
    cursor.expect(HEADER)
    var more = !cursor.accept(']')
    while (more) {
        val start = cursor.pos
        cursor.skipPast('}') // fin de `geometry`, qui ne contient pas d'autre accolade
        cursor.expect(AFTER_GEOMETRY)
        val id = cursor.readLong()
        val idEnd = cursor.pos
        cursor.expect(REMARQUABLE)
        val remarquable = cursor.readBoolean()
        val skStart = cursor.pos
        cursor.expect(SK)
        val sk = cursor.readLong().toInt()
        val skEnd = cursor.pos
        cursor.expect(FEATURE_END)
        more = cursor.accept(',')
        if (!more) cursor.expect(COLLECTION_END)

        val remarquableCaptured = remarquable && id in capturedRemarquables
        if (onlySks != null && (sk !in onlySks || (remarquable && !remarquableCaptured))) continue

        if (!first) out.append(',')
        first = false
        out.append(raw, start, idEnd)
        if (remarquable) out.append(REMARQUABLE_TRUE)
        out.append(raw, skStart, skEnd)
        if (remarquableCaptured || (!remarquable && sk in unlockedSks)) out.append(DISCOVERED)
        if (remarquableCaptured) out.append(DISCOVERED_REMARQUABLE)
        out.append('}')
        out.append('}')
    }
    out.append(']')
    out.append('}')
    return out.toString()
}

private class AsciiCursor(private val bytes: ByteArray) {
    var pos = 0
        private set

    fun accept(c: Char): Boolean {
        val found = bytes[pos] == c.code.toByte()
        if (found) pos++
        return found
    }

    fun skipPast(c: Char) {
        while (bytes[pos] != c.code.toByte()) pos++
        pos++
    }

    fun expect(token: ByteArray) {
        for (b in token) require(bytes[pos++] == b) { "GeoJSON inattendu à l'octet $pos" }
    }

    fun readLong(): Long {
        val start = pos
        var n = 0L
        while (bytes[pos] in ZERO..NINE) n = n * 10 + (bytes[pos++] - ZERO)
        require(pos > start) { "nombre attendu à l'octet $pos" }
        return n
    }

    fun readBoolean(): Boolean {
        val value = bytes[pos] == 't'.code.toByte()
        pos += if (value) 4 else 5
        return value
    }

    private companion object {
        const val ZERO = '0'.code.toByte()
        const val NINE = '9'.code.toByte()
    }
}

private class AsciiBuffer(capacity: Int) {
    private var bytes = ByteArray(capacity.coerceAtLeast(64))
    private var size = 0

    fun append(c: Char) {
        ensure(1)
        bytes[size++] = c.code.toByte()
    }

    fun append(src: ByteArray, from: Int = 0, to: Int = src.size) {
        ensure(to - from)
        src.copyInto(bytes, size, from, to)
        size += to - from
    }

    private fun ensure(extra: Int) {
        if (size + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + extra))
    }

    override fun toString() = String(bytes, 0, size, US_ASCII)
}
