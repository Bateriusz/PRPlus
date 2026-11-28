package pl.prplus.archive.catalog

import java.text.Normalizer
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException
import java.util.Locale

internal object PolishSearch {
    private val marks = Regex("\\p{M}+")
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val explicitDate = Regex("""(?<![\p{L}\p{N}])[0-9]{4}-[0-9]{2}(?:-[0-9]{2})?(?![\p{L}\p{N}]|-[0-9])""")

    // FTS unicode61 alone does not equate ł/l or the standalone wg/według alias.
    private fun tokens(value: String): Sequence<String> {
        val decomposed = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        val plain = marks.replace(decomposed, "").replace('ł', 'l')
        return words.findAll(plain).map { if (it.value == "wg") "wedlug" else it.value }
    }

    fun document(vararg fields: String): String =
        fields.asSequence().flatMap(::tokens).joinToString(" ")

    private fun monthToken(month: YearMonth) = "m" + month.toString().replace("-", "")
    private fun dayToken(date: LocalDate) = "d" + date.toString().replace("-", "")

    fun broadcastTerms(date: LocalDate): String = "${monthToken(YearMonth.from(date))} ${dayToken(date)}"

    fun prefixMatch(value: String): String? {
        val dates = linkedSetOf<String>()
        var invalidDate = false
        val freeText = explicitDate.replace(value.take(512)) { match ->
            val iso = match.value
            try {
                val term = if (iso.length == 7) monthToken(YearMonth.parse(iso)) else dayToken(LocalDate.parse(iso))
                dates.add("broadcast_terms:$term")
            } catch (_: DateTimeParseException) {
                invalidDate = true
            }
            " "
        }
        if (invalidDate || dates.size > 4) return null
        val text = tokens(freeText).take(16).distinct().map { "search_terms:$it*" }.toList()
        // Android FTS4's standard parser treats capital AND as a search term.
        // Whitespace is conjunction in both standard and enhanced parsers.
        return (text + dates).joinToString(" ").ifEmpty { null }
    }
}
