package be.koen.trajectcontrole

import android.content.Context
import android.content.Intent
import android.net.Uri
import java.io.File
import java.net.URLEncoder

/**
 * "Niet in deze richting": een vermoede tegenrichting die na een passage niet blijkt te bestaan.
 * Lokaal meteen uitgeschakeld (files/niet_omgekeerd.txt), en via een GitHub-issue doorgegeven zodat de
 * pipeline die richting voortaan niet meer spiegelt (data/niet_omgekeerd.tsv).
 */
object NotReverse {
    private fun file(ctx: Context) = File(ctx.filesDir, "niet_omgekeerd.txt")

    /** Ids (positief, = het traject in de bronrichting) waarvan de vermoede tegenrichting uitgeschakeld is. */
    fun ids(ctx: Context): Set<Long> = file(ctx).takeIf { it.exists() }?.readLines()
        ?.mapNotNull { it.substringBefore('\t').trim().toLongOrNull() }?.toSet() ?: emptySet()

    fun add(ctx: Context, baseId: Long, name: String) {
        if (baseId in ids(ctx)) return
        file(ctx).appendText("$baseId\t${name.replace('\t', ' ')}\n")
    }

    /** Opent een vooraf ingevuld issue; de workflow 'meldingen-verwerken' neemt het op in de data. */
    fun submit(ctx: Context, baseId: Long, name: String) {
        val clean = name.removeSuffix(" (omgekeerd, vermoed)").replace(';', ',')
        val body = "Ingediend vanuit de app (${BuildConfigLite.version(ctx)}): geen trajectcontrole in de omgekeerde richting.\n\n" +
            "```trajectcontrole\nnietomgekeerd;id=$baseId;naam=$clean\n```\n"
        val u = "https://github.com/${SegmentData.REPO}/issues/new?labels=melding&title=" +
            URLEncoder.encode("Melding: niet in omgekeerde richting – $clean".take(100), "UTF-8") +
            "&body=" + URLEncoder.encode(body, "UTF-8")
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
