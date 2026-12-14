package ru.liftzip.orders.domain

import org.junit.Assert.*
import org.junit.Test
import ru.liftzip.orders.domain.search.SearchQuery

class SearchQueryTest {
    @Test fun modelSearchIgnoresLookalikeLettersCaseAndSeparators() {
        val fields = listOf("Контроллер двери AT-120", "TEST-123", "Otis")
        for (query in listOf("AT", "АТ", "ат-", "Ат120", "AT120", "АТ 120", "AT–120", "ＡＴ－１２０", "ТЕSТ123")) {
            assertNotNull(query, SearchQuery(query).rank(fields))
        }
        assertNull(SearchQuery("АТ121").rank(fields))
        assertNull(SearchQuery("TEST124").rank(fields))
    }

    @Test fun exactModelRanksAheadOfLongerCodeAndWorksAcrossFields() {
        val query = SearchQuery("Ат120")
        val exact = query.rank(listOf("Контроллер AT-120"))!!
        val longer = query.rank(listOf("Контроллер AT-1200"))!!
        assertTrue(exact < longer)
        assertNotNull(SearchQuery("otis ат120").rank(listOf("Контроллер AT-120", "Otis")))
        assertNotNull(SearchQuery("Кнопка 120").rank(listOf("Кнопка открывания двери", "120")))
    }

    @Test fun wordsPermitOneTypoButNearbyNumericModelsStayDistinct() {
        val fields = listOf("Контроллер двери AT-120", "Шкив натяжной", "Приёмка")
        for (query in listOf("контролер", "контроллр", "контролелр", "контроллерр", "приемка")) {
            assertNotNull(query, SearchQuery(query).rank(fields))
        }
        assertNotNull(SearchQuery("контролер ат120").rank(fields))
        assertNull(SearchQuery("АТ121").rank(fields))
        assertNull(SearchQuery("контролер ат121").rank(fields))
        assertNull(SearchQuery("AR120").rank(fields))
        assertNull(SearchQuery("шпиц").rank(fields))
        assertTrue(SearchQuery("контроллер").rank(fields)!! < SearchQuery("контролер").rank(fields)!!)
    }

    @Test fun emptyQueryAndOriginalUnicodeTextAreSupported() {
        assertTrue(SearchQuery("  ").isEmpty)
        assertTrue(SearchQuery(" - ").isEmpty)
        assertNotNull(SearchQuery("").rank(emptyList()))
        assertNotNull(SearchQuery("КОНТАКТОР").rank(listOf("Контактор")))
        assertNotNull(SearchQuery("电梯").rank(listOf("电梯配件")))
    }
}
