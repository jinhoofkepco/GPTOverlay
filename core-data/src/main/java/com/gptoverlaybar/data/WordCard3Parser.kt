package com.gptoverlaybar.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

data class WordCard3Extraction(
    val pages: List<PassagePage>,
    val candidates: List<WordCandidate>,
) {
    val passage: String = pages
        .flatMap { it.lines }
        .joinToString("\n")
        .trim()
}

class WordCard3Parser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    fun parseExtraction(response: String): WordCard3Extraction {
        val root = parseRoot(response)
        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("지문 추출 응답이 JSON 객체가 아닙니다.")
        val pages = parsePages(obj)
        val candidates = parseCandidates(obj)
        require(pages.any { it.lines.isNotEmpty() }) { "지문 추출 응답에 영어 문장이 없습니다." }
        require(candidates.isNotEmpty()) { "지문 추출 응답에 단어 후보가 없습니다." }
        return WordCard3Extraction(pages, candidates)
    }

    fun parseCards(response: String): List<WordCardResult> {
        val root = parseRoot(response)
        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("카드 응답이 JSON 객체가 아닙니다.")
        val rawCards = obj["cards"] as? JsonArray
            ?: throw IllegalArgumentException("카드 응답에 cards 배열이 없습니다.")
        val parsed = rawCards.mapIndexedNotNull { index, element ->
            parseCard(element as? JsonObject ?: return@mapIndexedNotNull null, index)
        }
        require(parsed.isNotEmpty()) { "카드 응답에서 유효한 카드를 찾지 못했습니다." }
        return parsed
    }

    fun parseCards(response: String, selected: List<WordCandidate>): List<WordCardResult> {
        val parsed = parseCards(response)
        val remaining = parsed.toMutableList()
        return selected.map { candidate ->
            val matchIndex = remaining.indexOfFirst { it.word.equals(candidate.word, ignoreCase = true) }
            require(matchIndex >= 0) { "선택한 단어 '${candidate.word}' 카드가 응답에 없습니다." }
            val card = remaining.removeAt(matchIndex)
            card.copy(
                examples = card.examples.ifEmpty {
                    listOf(
                        WordCardExample(
                            en = candidate.sourceSentence.ifBlank { "This sentence uses ${candidate.word}." },
                            ko = "",
                            noteKo = "${candidate.word}가 지문에서 쓰인 문장이에요.",
                        )
                    )
                }
            )
        }
    }

    fun parseChecks(response: String): List<ComprehensionCheck> {
        val root = parseRoot(response)
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["checks"] as? JsonArray)
                ?: (root["questions"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return array.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val question = obj.string("question")
            val choices = obj.stringList("choices").distinct().take(4)
            val answer = obj.string("answer")
            if (question.isBlank() || choices.size !in 3..4 || answer !in choices) {
                return@mapIndexedNotNull null
            }
            ComprehensionCheck(
                id = obj.string("id").ifBlank { "q${index + 1}" },
                question = question,
                choices = choices,
                answer = answer,
            )
        }.take(3)
    }

    fun parseWordSelection(response: String): List<String> {
        val root = parseRoot(response)
        val array = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["words"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return array.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
    }

    private fun parsePages(root: JsonObject): List<PassagePage> {
        val rawPages = root["pages"] as? JsonArray
        val pages = rawPages?.mapIndexedNotNull { index, element ->
            val obj = element as? JsonObject ?: return@mapIndexedNotNull null
            val lines = (obj["lines"] as? JsonArray)?.stringValues()
                .orEmpty()
                .ifEmpty { (obj["sentences"] as? JsonArray)?.stringValues().orEmpty() }
                .map(String::trim)
                .filter(String::isNotBlank)
            PassagePage(
                pageNumber = obj["pageNumber"]?.jsonPrimitive?.intOrNull ?: index + 1,
                lines = lines,
            )
        }.orEmpty()
        if (pages.isNotEmpty()) return pages

        val passage = root.string("passage")
        if (passage.isBlank()) return emptyList()
        return listOf(
            PassagePage(
                pageNumber = 1,
                lines = passage.lineSequence().map(String::trim).filter(String::isNotBlank).toList(),
            )
        )
    }

    private fun parseCandidates(root: JsonObject): List<WordCandidate> {
        val array = (root["candidates"] as? JsonArray)
            ?: (root["words"] as? JsonArray)
            ?: JsonArray(emptyList())
        return array.mapIndexedNotNull { index, element ->
            when (element) {
                is JsonObject -> {
                    val word = element.string("word")
                    val source = element.string("src").ifBlank { element.string("sourceSentence") }
                    if (word.isBlank()) null else WordCandidate(
                        id = element.string("id").ifBlank { "candidate-${index + 1}" },
                        word = word,
                        sourceSentence = source,
                    )
                }
                is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { word ->
                    WordCandidate("candidate-${index + 1}", word, "")
                }
                else -> null
            }
        }.distinctBy { "${it.word.lowercase()}|${it.sourceSentence.lowercase()}" }
    }

    private fun parseCard(obj: JsonObject, index: Int): WordCardResult? {
        val word = obj.string("word")
        if (word.isBlank()) return null
        val meaning = obj.stringList("meaningKo").ifEmpty {
            listOf(obj.string("ko_sense"), obj.string("desc")).filter(String::isNotBlank)
        }
        val structure = obj.stringList("structureKo").ifEmpty {
            obj.string("frame").takeUnless { it.isBlank() || it.equals("null", true) }
                ?.let { listOf("이 단어는 문장에서 $it 모양으로 쓰여요.") }
                .orEmpty()
        }
        val exampleKo = obj.stringList("ex_ko")
        val examples = (obj["examples"] as? JsonArray)?.mapIndexedNotNull { exampleIndex, element ->
            when (element) {
                is JsonObject -> element.string("en").takeIf(String::isNotBlank)?.let { en ->
                    WordCardExample(
                        en = en,
                        ko = element.string("ko").ifBlank { exampleKo.getOrNull(exampleIndex).orEmpty() },
                        noteKo = element.string("noteKo"),
                    )
                }
                is JsonPrimitive -> element.contentOrNull?.trim()?.takeIf(String::isNotBlank)?.let { en ->
                    WordCardExample(en, exampleKo.getOrNull(exampleIndex).orEmpty())
                }
                else -> null
            }
        }.orEmpty()
        return WordCardResult(
            id = obj.string("id").ifBlank { "w${index + 1}_${slug(word)}" },
            word = word,
            meaningKo = meaning.ifEmpty { listOf("$word 뜻을 지문 속 문장에서 확인해요.") },
            structureKo = structure.ifEmpty { listOf("${word}가 문장에서 어떤 일을 하는지 살펴봐요.") },
            examples = examples,
        )
    }

    private fun parseRoot(response: String): JsonElement {
        val candidate = extractJson(response)
            ?: throw IllegalArgumentException("응답에서 JSON을 찾지 못했습니다.")
        return runCatching { json.parseToJsonElement(candidate) }
            .getOrElse { throw IllegalArgumentException("JSON 파싱 실패: ${it.message}", it) }
    }

    private fun extractJson(response: String): String? {
        val trimmed = response.trim()
        val fenced = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
            .find(trimmed)?.groupValues?.getOrNull(1)?.trim()
        val source = fenced ?: trimmed
        val start = source.indexOfFirst { it == '{' || it == '[' }
        if (start < 0) return null
        val open = source[start]
        val close = if (open == '{') '}' else ']'
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until source.length) {
            val char = source[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                open -> depth += 1
                close -> {
                    depth -= 1
                    if (depth == 0) return source.substring(start, index + 1)
                }
            }
        }
        return source.substring(start).takeIf(String::isNotBlank)
    }

    private fun JsonObject.string(key: String): String =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.stringList(key: String): List<String> = when (val value = this[key]) {
        is JsonArray -> value.stringValues()
        is JsonPrimitive -> listOfNotNull(value.contentOrNull?.trim()).filter(String::isNotBlank)
        else -> emptyList()
    }

    private fun JsonArray.stringValues(): List<String> =
        mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter(String::isNotBlank)

    private fun slug(value: String): String = value.lowercase()
        .replace(Regex("[^a-z0-9]+"), "_")
        .trim('_')
        .ifBlank { "word" }
}
