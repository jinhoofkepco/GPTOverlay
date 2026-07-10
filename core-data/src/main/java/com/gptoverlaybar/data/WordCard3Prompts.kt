package com.gptoverlaybar.data

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object WordCard3Prompts {
    const val STAGE_EXTRACT = "extract-candidates"
    const val STAGE_CARDS = "explain-cards"
    const val PASSAGE_PLACEHOLDER = "{{passage}}"
    const val SELECTED_WORDS_PLACEHOLDER = "{{selected_words_json}}"

    val defaultStageOnePrompt: String = """
        첨부된 화면은 영어책 지문이야. 아이가 읽을 영어 지문과 공부할 단어 후보를 추출해줘.
        문제 지시문, 번호, 선택지, 한국어 설명, 낙서는 제외하고 영어 지문은 원문 그대로 유지해.
        줄바꿈 때문에 끊긴 문장만 자연스럽게 합치고, 임의로 문장을 고치거나 추가하지 마.
        단어 후보에서는 이름·지명·숫자·기본 기능어를 빼고, 같은 기본형은 하나로 묶어.
        구동사나 여러 단어가 한 뜻이면 하나의 후보로 묶어.
        각 후보의 src에는 그 단어가 나온 원문 문장 전체를 넣어.
        단어 후보는 초등학생에게 어려운 것부터 쉬운 것 순서로 정렬해.

        설명과 코드펜스 없이 아래 형태의 JSON 객체만 출력해.
        {"pages":[{"pageNumber":1,"lines":["Original sentence."]}],"candidates":[{"word":"base word or phrase","src":"Original sentence."}]}
    """.trimIndent()

    val defaultStageTwoPrompt: String = """
        선택한 단어를 7세 아이가 이해할 수 있는 단어카드로 만들어줘.
        모든 선택 단어를 주어진 순서 그대로 사용하고 다른 단어는 추가하지 마.
        meaningKo는 이 지문에서 쓰인 뜻을 쉬운 순한글 말투로 설명해.
        structureKo는 해당 원문 문장에서 단어가 어떤 모양으로 쓰이고 무엇과 연결되는지 설명해.
        examples는 쉬운 문장부터 원문에 가까운 문장까지 3개를 만들고 en, ko, noteKo를 채워.

        선택 단어 JSON:
        $SELECTED_WORDS_PLACEHOLDER

        영어 지문:
        $PASSAGE_PLACEHOLDER

        설명과 코드펜스 없이 아래 형태의 JSON 객체만 출력해.
        {"title":"Short English title","cards":[{"id":"w_word","word":"selected word","meaningKo":["쉬운 뜻 설명"],"structureKo":["문장 구조 설명"],"examples":[{"en":"Easy sentence.","ko":"쉬운 뜻","noteKo":"쓰임 설명"}]}]}
    """.trimIndent()

    fun renderStageTwo(
        template: String,
        passage: String,
        selected: List<WordCandidate>,
    ): String {
        val selectedJson = buildJsonArray {
            selected.forEach { candidate ->
                add(
                    buildJsonObject {
                        put("word", candidate.word)
                        put("src", candidate.sourceSentence)
                    }
                )
            }
        }
        return template
            .replace(SELECTED_WORDS_PLACEHOLDER, selectedJson.toString())
            .replace(PASSAGE_PLACEHOLDER, passage)
    }

    fun autoSelect(candidates: List<WordCandidate>, count: Int): String = buildString {
        append("다음 영어 단어 후보 중 초등학생 아이에게 어려운 순으로 정확히 $count")
        appendLine("개를 골라줘.")
        appendLine("설명과 코드펜스 없이 단어 문자열 JSON 배열만 출력해.")
        append("후보: ")
        append(candidates.joinToString(", ") { it.word })
    }
}
