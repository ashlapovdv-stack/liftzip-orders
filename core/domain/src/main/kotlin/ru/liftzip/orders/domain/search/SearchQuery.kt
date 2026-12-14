package ru.liftzip.orders.domain.search

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** Search equivalence is independent of the stored product name and article identity. */
class SearchQuery(query: String) {
    private val folded = fold(query)
    private val compactQuery = compact(folded)
    private val terms = folded.split(whitespace).map(::compact).filter { it.isNotEmpty() }.distinct()
    val isEmpty: Boolean get() = compactQuery.isEmpty()

    /** Lower values are closer matches. A null result does not match the query. */
    fun rank(fields: Iterable<String?>): Int? {
        if (isEmpty) return EXACT
        val candidates = fields.mapNotNull { value ->
            value?.takeIf { it.isNotBlank() }?.let(::SearchField)
        }

        // A complete model or phrase wins even if spaces or dashes were omitted.
        match(compactQuery, candidates, allowTypo = false)?.let { return it }

        // Separate words may occur in any order or in different searchable fields.
        var rank = TERM_MATCH
        for (term in terms) {
            rank += match(term, candidates, allowTypo = true) ?: return null
        }
        return rank
    }

    private fun match(term: String, fields: List<SearchField>, allowTypo: Boolean): Int? {
        val containing = fields.filter { it.compactText.contains(term) }
        if (containing.any { it.isExact(term) }) return EXACT
        if (containing.isNotEmpty()) return SUBSTRING

        // Tolerate one spelling error in a word, including a swapped pair of letters.
        // Short words and identifiers containing digits retain exact character matching.
        if (allowTypo && term.length >= 5 && term.all { it.isLetter() } &&
            fields.any { field -> field.words.any { word -> matchesTypo(term, word) } }
        ) return TYPO
        return null
    }
}

private const val EXACT = 0
private const val SUBSTRING = 1
private const val TERM_MATCH = 2
private const val TYPO = 100
private val whitespace = Regex("[\\s\\p{Z}]+")
private val separators = Regex("[^\\p{L}\\p{N}]+")

private class SearchField(value: String) {
    private val folded = fold(value)
    val compactText = compact(folded)
    val words by lazy(LazyThreadSafetyMode.NONE) { folded.split(separators).filter { it.isNotEmpty() } }
    private val chunks by lazy(LazyThreadSafetyMode.NONE) { folded.split(whitespace).map(::compact) }

    fun isExact(term: String): Boolean = compactText == term || term in words || term in chunks
}

private fun compact(value: String): String = separators.replace(value, "")

private fun fold(value: String): String = buildString {
    for (char in Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)) {
        append(when (char) {
            'а' -> 'a'
            'в' -> 'b'
            'е', 'ё' -> 'e'
            'к' -> 'k'
            'м' -> 'm'
            'н' -> 'h'
            'о' -> 'o'
            'р' -> 'p'
            'с' -> 'c'
            'т' -> 't'
            'у' -> 'y'
            'х' -> 'x'
            else -> char
        })
    }
}

private fun matchesTypo(term: String, word: String): Boolean {
    if (word.any { !it.isLetter() }) return false
    // Prefixes support searching while typing, with at most one extra or missing letter.
    val lengths = (term.length - 1)..minOf(word.length, term.length + 1)
    return lengths.any { length -> oneEditOrSwap(term, word.substring(0, length)) }
}

private fun oneEditOrSwap(first: String, second: String): Boolean {
    if (abs(first.length - second.length) > 1) return false
    if (first.length == second.length) {
        val mismatch = first.indices.firstOrNull { first[it] != second[it] } ?: return true
        val tail = mismatch + 1
        if (first.regionMatches(tail, second, tail, first.length - tail)) return true
        return tail < first.length && first[mismatch] == second[tail] && first[tail] == second[mismatch] &&
            first.regionMatches(tail + 1, second, tail + 1, first.length - tail - 1)
    }
    val shorter = if (first.length < second.length) first else second
    val longer = if (first.length < second.length) second else first
    val mismatch = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return true
    return longer.regionMatches(mismatch + 1, shorter, mismatch, shorter.length - mismatch)
}
