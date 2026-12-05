package be.koen.trajectcontrole.core

import java.io.BufferedReader
import java.io.Reader

/**
 * Leest segments.tsv (gegenereerd door export_tsv.py uit OpenStreetMap-data).
 * Kolommen: id \t naam \t limiet \t tweerichting(0/1/2) \t volgende ids (komma) \t lat,lon;lat,lon;...
 * Tweerichtingstrajecten worden ook omgekeerd toegevoegd, met negatief id. 2 = de tegenrichting is vermoed
 * (niet in de bron, gespiegeld): die krijgt guessed = true.
 * Een eigen correctiebestand in hetzelfde formaat kan erna geladen worden: zelfde id = vervangen,
 * limiet 0 = traject uitschakelen.
 */
object SegmentStore {

    fun parse(reader: Reader): List<Segment> {
        val out = LinkedHashMap<Long, Segment>()
        merge(out, reader)
        return out.values.toList()
    }

    fun parse(base: Reader, overrides: Reader?): List<Segment> = parse(base, listOfNotNull(overrides), emptyList())

    /**
     * Basisdata, dan aanvullingen in hetzelfde formaat (zelfde id = vervangen),
     * dan geometriecorrecties: regels "id \t lat,lon;lat,lon;..." die enkel de lijn van dat id vervangen
     * (ook voor een negatief id = één richting van een tweerichtingstraject).
     */
    fun parse(base: Reader, extra: List<Reader>, geometry: List<Reader>): List<Segment> {
        val out = LinkedHashMap<Long, Segment>()
        merge(out, base)
        extra.forEach { merge(out, it) }
        geometry.forEach { applyGeometry(out, it) }
        return out.values.filter { it.maxSpeed > 0 }
    }

    fun parsePoints(text: String): List<DoubleArray> = text.split(';').mapNotNull { p ->
        val ll = p.split(',')
        if (ll.size != 2) null else {
            val la = ll[0].trim().toDoubleOrNull(); val lo = ll[1].trim().toDoubleOrNull()
            if (la == null || lo == null) null else doubleArrayOf(la, lo)
        }
    }

    fun formatPoints(pts: List<DoubleArray>): String =
        pts.joinToString(";") { "%.6f,%.6f".format(java.util.Locale.US, it[0], it[1]) }

    private fun applyGeometry(out: MutableMap<Long, Segment>, reader: Reader) {
        BufferedReader(reader).useLines { lines ->
            for (raw in lines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val c = line.split('\t')
                if (c.size < 2) continue
                val id = c[0].trim().toLongOrNull() ?: continue
                val old = out[id] ?: continue
                val pts = parsePoints(c[1])
                if (pts.size < 2) continue
                out[id] = Segment(id, old.name, old.maxSpeed, Polyline(pts), old.nextIds, old.guessed)
            }
        }
    }

    private fun merge(out: MutableMap<Long, Segment>, reader: Reader) {
        BufferedReader(reader).useLines { lines ->
            for (raw in lines) {
                val line = raw.trimEnd()
                if (line.isEmpty() || line.startsWith("#")) continue
                val c = line.split('\t')
                if (c.size < 6) continue
                val id = c[0].trim().toLongOrNull() ?: continue
                val name = c[1].trim()
                val limit = c[2].trim().toIntOrNull() ?: continue
                val dir = c[3].trim()
                val bidirectional = dir == "1" || dir == "2"
                val next = c[4].split(',').mapNotNull { it.trim().toLongOrNull() }
                val pts = c[5].split(';').mapNotNull { p ->
                    val ll = p.split(',')
                    if (ll.size != 2) null else {
                        val la = ll[0].toDoubleOrNull(); val lo = ll[1].toDoubleOrNull()
                        if (la == null || lo == null) null else doubleArrayOf(la, lo)
                    }
                }
                out.remove(-id)
                if (limit <= 0 || pts.size < 2) { out.remove(id); continue }
                out[id] = Segment(id, name, limit, Polyline(pts), next)
                if (bidirectional) {
                    out[-id] = if (dir == "2") Segment(-id, "$name (omgekeerd, vermoed)", limit, Polyline(pts.reversed()), emptyList(), guessed = true)
                    else Segment(-id, "$name (omgekeerd)", limit, Polyline(pts.reversed()), emptyList())
                }
            }
        }
    }
}
