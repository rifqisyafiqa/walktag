package walktag.core

import java.text.Normalizer

/**
 * Merapikan genre: ejaan/bahasa/pemisah yang beda tapi maksudnya sama dijadikan satu nama
 * (nama genre gaya iTunes), dan subgenre dikelompokkan ke genre induknya.
 */
object Genres {
    /** Kunci pembanding: huruf kecil, tanpa aksen, & → and, hanya huruf/angka. */
    fun key(s: String): String {
        val n = Normalizer.normalize(s.trim().lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return n.replace("&", "and").replace("'n'", "and").replace(Regex("[^\\p{L}\\p{N}]+"), "")
    }

    /** Variasi tulisan / bahasa dari genre yang sama persis. */
    private val SAME: Map<String, String> = buildMap {
        fun alias(target: String, vararg keys: String) { for (k in keys) this[key(k)] = target }
        alias("Hip-Hop/Rap", "Hip-Hop/Rap", "Hip Hop/Rap", "Rap/Hip-Hop", "Rap/Hip Hop", "Hip-Hop", "Hip Hop", "Hiphop", "Rap",
            "Hip-Hop | Rap", "Rap & Hip-Hop", "ヒップホップ", "ヒップホップ/ラップ", "Hip-Hop/Rap; Rap")
        alias("Alternative", "Alternative", "Alternative & Indie", "Alternative and Indie", "Alternativ und Indie", "Alternatif et Indé",
            "Alternativo & Indie", "Alternativo e Indie", "Alternative/Indie", "Indie/Alternative", "Alternativ", "Alternatif", "Alternativo", "オルタナティブ")
        alias("R&B/Soul", "R&B/Soul", "R&B", "RnB", "R and B", "Soul", "Soul/R&B", "R&B Soul", "Soul/Funk/R&B", "Rhythm and Blues", "R&B/ソウル")
        alias("Electronic", "Electronic", "Electronica", "Électronique", "Eletrônica", "Electrónica", "Elektronisch", "Elektronik", "エレクトロニック")
        alias("Pop", "Pop", "ポップ", "Pop Indonesia")
        alias("Rock", "Rock", "ロック", "Rock Indonesia")
        alias("Metal", "Metal", "Heavy Metal")
        alias("Folk", "Folk", "Folk Music")
        alias("Soundtrack", "Soundtrack", "Score", "Film Score", "Original Score", "OST", "Soundtracks")
        alias("Jazz", "Jazz", "ジャズ")
        alias("Reggae", "Reggae")
        alias("Dance", "Dance")
        alias("Other", "Other", "Miscellaneous", "Misc", "Unknown", "Genre", "Other/Unknown")
        alias("K-Pop", "K-Pop", "KPop", "Korean Pop")
        alias("Classical", "Classical", "Klassik", "Classique", "Clásica", "クラシック")
        alias("Blues", "Blues")
        alias("Country", "Country")
        alias("Latin", "Latin", "Latino")
        alias("Singer/Songwriter", "Singer/Songwriter", "Singer-Songwriter", "Singer Songwriter")
    }

    /** Subgenre → genre induk (bisa dimatikan per kelompok di aplikasi). */
    private val FAMILY: List<Pair<Regex, String>> = listOf(
        Regex("hip ?hop|rap|trap|grime|drill|horrorcore|drain|boom ?bap|phonk") to "Hip-Hop/Rap",
        Regex("r ?& ?b|rnb|soul|funk|neo ?soul|motown") to "R&B/Soul",
        Regex("k-?pop") to "K-Pop",
        Regex("metal|metalcore|deathcore|grindcore") to "Metal",
        Regex("folk|americana|bluegrass|acoustic|accoustic") to "Folk",
        Regex("punk|shoegaze|grunge|\\bemo\\b|post-?rock|math ?rock|psychedel|garage|hard ?rock|prog|stoner|noise ?rock|krautrock|rock") to "Rock",
        Regex("indie|alternativ|alternatif|dream ?pop|lo-?fi|bedroom") to "Alternative",
        Regex("electro|elektro|eletr|house|techno|trance|ambient|drone|idm|glitch|dubstep|drum ?(and|&|n) ?bass|dnb|synth|trip ?hop|downtempo|chillwave|vaporwave|breakbeat|edm") to "Electronic",
        Regex("dub|dancehall|ska") to "Reggae",
        Regex("jazz|bossa|swing|bebop") to "Jazz",
        Regex("pop|dangdut") to "Pop",
        Regex("score|soundtrack|\\bost\\b") to "Soundtrack",
        Regex("dance|disco") to "Dance",
        Regex("classical|orchestra|piano|baroque|opera") to "Classical",
        Regex("blues") to "Blues",
        Regex("country") to "Country",
        Regex("latin|reggaeton|salsa") to "Latin",
    )

    private val SPLIT = Regex("""\s*[,;|]\s*|\s+/\s+""")

    /** Sama persis (hanya beda tulisan/bahasa/pemisah)? Kembalikan nama rapinya, atau null. */
    fun same(raw: String): String? {
        SAME[key(raw)]?.let { return it }
        // "Pop, Soul, R&B" / "Hip-Hop | Ambient" / "Folk / Indie" → bagian pertama.
        val first = raw.split(SPLIT).firstOrNull { it.isNotBlank() } ?: return null
        return SAME[key(first)]
    }

    /** Genre induk untuk subgenre ("Post-Rock" → "Rock"), atau null bila tidak dikenal. */
    fun family(raw: String): String? {
        same(raw)?.let { return it }
        // Bagian pertama dulu; bila tidak dikenal ("Experimental | Dub"), coba bagian berikutnya.
        for (part in raw.split(SPLIT).filter { it.isNotBlank() }.ifEmpty { listOf(raw) }) {
            SAME[key(part)]?.let { return it }
            val s = Normalizer.normalize(part.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            FAMILY.firstOrNull { it.first.containsMatchIn(s) }?.let { return it.second }
        }
        return null
    }

    data class Change(val from: String, val to: String, val count: Int, val subgenre: Boolean)

    /**
     * Usulan perubahan untuk seluruh pustaka. Genre yang tidak dikenal tapi hanya beda tulisan
     * dengan genre lain di pustaka (mis. "Post-rock" vs "Post-Rock") disatukan ke ejaan yang paling sering dipakai.
     */
    fun plan(genres: List<String>, groupSubgenres: Boolean = true): List<Change> {
        val counts = genres.map { it.trim() }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        // Ejaan paling umum per kunci untuk genre yang tidak dikenal.
        val spelling = counts.entries.groupBy { key(it.key) }
            .mapValues { (_, v) -> v.maxWith(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).key }
        return counts.mapNotNull { (raw, n) ->
            val exact = same(raw)
            val fam = if (groupSubgenres && exact == null) family(raw) else null
            val target = exact ?: fam ?: spelling[key(raw)]!!
            if (target == raw) null else Change(raw, target, n, subgenre = exact == null && fam != null)
        }.sortedWith(compareBy({ it.to }, { -it.count }))
    }

    /** Untuk genre baru dari internet: pakai nama rapi bila dikenal, selain itu apa adanya. */
    fun tidy(raw: String): String = if (raw.isBlank()) raw else same(raw) ?: raw.trim()
}
