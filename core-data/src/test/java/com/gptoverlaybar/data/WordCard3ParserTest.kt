package com.gptoverlaybar.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordCard3ParserTest {
    private val parser = WordCard3Parser()

    @Test
    fun extraction_acceptsFencedJsonAndSentenceAlias() {
        val result = parser.parseExtraction(
            """
            결과입니다.
            ```json
            {
              "pages": [{"pageNumber": 2, "sentences": ["The robot carries a cup."]}],
              "candidates": [{"word": "carry", "src": "The robot carries a cup."}]
            }
            ```
            """.trimIndent()
        )

        assertEquals("The robot carries a cup.", result.passage)
        assertEquals("carry", result.candidates.single().word)
        assertEquals(2, result.pages.single().pageNumber)
    }

    @Test
    fun cards_normalizesLegacyWordCardFieldsAndSelectedOrder() {
        val selected = listOf(
            WordCandidate("c1", "build", "They built a house."),
            WordCandidate("c2", "carry", "They carry wood."),
        )
        val cards = parser.parseCards(
            """
            {
              "cards": [
                {"word":"carry","ko_sense":"나르다","frame":"carry + [물건]","examples":["I carry a bag."],"ex_ko":["나는 가방을 날라."]},
                {"word":"build","meaningKo":["짓다"],"structureKo":["build 뒤에 만든 것이 와요."],"examples":[{"en":"We build it.","ko":"우리가 그것을 지어.","noteKo":"무엇을 만드는 말이에요."}]}
              ]
            }
            """.trimIndent(),
            selected,
        )

        assertEquals(listOf("build", "carry"), cards.map { it.word })
        assertEquals("짓다", cards.first().meaningKo.single())
        assertTrue(cards.last().structureKo.single().contains("carry + [물건]"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun cards_rejectsMissingSelectedWord() {
        parser.parseCards(
            """{"cards":[{"word":"carry","meaningKo":["나르다"]}]}""",
            listOf(WordCandidate("c1", "build", "They built it.")),
        )
    }

    @Test
    fun cards_withoutSelectionRestoresLegacyHistoryInResponseOrder() {
        val cards = parser.parseCards(
            """{"cards":[{"word":"fortune","meaningKo":["재산"]},{"word":"palace","meaningKo":["궁전"]}]}"""
        )

        assertEquals(listOf("fortune", "palace"), cards.map { it.word })
        assertEquals("재산", cards.first().meaningKo.single())
    }

    @Test
    fun checks_discardsInvalidRows() {
        val checks = parser.parseChecks(
            """
            {"checks":[
              {"question":"What did it carry?","choices":["A cup","A car","A tree","A bed"],"answer":"A cup"},
              {"question":"Broken","choices":["A","B"],"answer":"C"}
            ]}
            """.trimIndent()
        )

        assertEquals(1, checks.size)
        assertEquals("A cup", checks.single().answer)
    }
}
