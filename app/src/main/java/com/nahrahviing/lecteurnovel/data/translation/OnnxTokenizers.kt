package com.nahrahviing.lecteurnovel.data.translation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/**
 * Tenseurs d'entrée tokenisés prêts pour ONNX Runtime (int64).
 */
data class OnnxTokenizedInput(
    val inputIds: LongArray,
    val attentionMask: LongArray,
    val tokenTypeIds: LongArray
)

interface OnnxTextTokenizer {
    fun encode(text: String, maxLength: Int = 256): OnnxTokenizedInput
}

/**
 * Tokenizer BERT WordPiece 100 % Kotlin pour `Xenova/LaBSE` (`vocab.txt`, sensible à la casse).
 * Gère les écritures latines, ponctuation et caractères CJK/Hangul sans dépendance native.
 */
class BertWordPieceTokenizer(
    private val vocab: Map<String, Int>,
    private val doLowerCase: Boolean = false
) : OnnxTextTokenizer {

    private val clsId: Long = (vocab["[CLS]"] ?: 101).toLong()
    private val sepId: Long = (vocab["[SEP]"] ?: 102).toLong()
    private val unkId: Long = (vocab["[UNK]"] ?: 100).toLong()

    override fun encode(text: String, maxLength: Int): OnnxTokenizedInput {
        val safeMax = maxLength.coerceAtLeast(4)
        val basicTokens = basicTokenize(text)
        val ids = ArrayList<Long>(minOf(safeMax, basicTokens.size * 2 + 2))
        ids.add(clsId)

        val contentLimit = safeMax - 2
        outer@ for (word in basicTokens) {
            if (ids.size - 1 >= contentLimit) break
            val subIds = wordPieceTokenize(word)
            for (subId in subIds) {
                if (ids.size - 1 >= contentLimit) break@outer
                ids.add(subId)
            }
        }
        ids.add(sepId)

        val inputIds = ids.toLongArray()
        val attentionMask = LongArray(inputIds.size) { 1L }
        val tokenTypeIds = LongArray(inputIds.size) { 0L }
        return OnnxTokenizedInput(inputIds, attentionMask, tokenTypeIds)
    }

    private fun basicTokenize(raw: String): List<String> {
        val spaced = StringBuilder(raw.length + 16)
        for (ch in raw) {
            val code = ch.code
            if (code == 0 || code == 0xFFFD || isControlChar(ch)) continue
            if (isWhitespaceChar(ch)) {
                spaced.append(' ')
            } else if (isCjkOrHangul(code)) {
                spaced.append(' ').append(ch).append(' ')
            } else {
                spaced.append(if (doLowerCase) ch.lowercaseChar() else ch)
            }
        }

        val result = ArrayList<String>()
        val whitespaceTokens = spaced.toString().split(' ')
        for (token in whitespaceTokens) {
            if (token.isEmpty()) continue
            splitOnPunctuation(token, result)
        }
        return result
    }

    private fun splitOnPunctuation(token: String, out: MutableList<String>) {
        var start = 0
        for (i in token.indices) {
            if (isPunctuationChar(token[i])) {
                if (i > start) out.add(token.substring(start, i))
                out.add(token.substring(i, i + 1))
                start = i + 1
            }
        }
        if (start < token.length) {
            out.add(token.substring(start))
        }
    }

    private fun wordPieceTokenize(word: String): List<Long> {
        if (word.length > 100) return listOf(unkId)
        vocab[word]?.let { return listOf(it.toLong()) }

        val subTokens = ArrayList<Long>()
        var start = 0
        val len = word.length
        while (start < len) {
            var end = len
            var foundId: Int? = null
            while (start < end) {
                val substr = if (start == 0) {
                    word.substring(start, end)
                } else {
                    "##" + word.substring(start, end)
                }
                val id = vocab[substr]
                if (id != null) {
                    foundId = id
                    break
                }
                end--
            }
            if (foundId == null) {
                return listOf(unkId)
            }
            subTokens.add(foundId.toLong())
            start = end
        }
        return subTokens
    }

    private fun isWhitespaceChar(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || Character.isWhitespace(ch)

    private fun isControlChar(ch: Char): Boolean {
        if (ch == '\t' || ch == '\n' || ch == '\r') return false
        val type = Character.getType(ch)
        return type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }

    private fun isPunctuationChar(ch: Char): Boolean {
        val code = ch.code
        if ((code in 33..47) || (code in 58..64) || (code in 91..96) || (code in 123..126)) {
            return true
        }
        val type = Character.getType(ch)
        return type == Character.CONNECTOR_PUNCTUATION.toInt() ||
            type == Character.DASH_PUNCTUATION.toInt() ||
            type == Character.START_PUNCTUATION.toInt() ||
            type == Character.END_PUNCTUATION.toInt() ||
            type == Character.INITIAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
            type == Character.OTHER_PUNCTUATION.toInt()
    }

    private fun isCjkOrHangul(code: Int): Boolean =
        (code in 0x4E00..0x9FFF) ||
            (code in 0x3400..0x4DBF) ||
            (code in 0xF900..0xFAFF) ||
            (code in 0x3040..0x30FF) ||
            (code in 0xAC00..0xD7AF)

    companion object {
        fun fromVocabFile(file: File, doLowerCase: Boolean = false): BertWordPieceTokenizer {
            val map = HashMap<String, Int>(65536)
            var idx = 0
            file.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { rawLine ->
                    val token = rawLine.trimEnd('\r', '\n')
                    if (token.isNotEmpty() || idx == 0) {
                        map[token] = idx
                    }
                    idx++
                }
            }
            return BertWordPieceTokenizer(map, doLowerCase)
        }
    }
}

/**
 * Tokenizer SentencePiece Unigram 100 % Kotlin (Viterbi exact) lisant `tokenizer.json`
 * pour `Xenova/multilingual-e5-small` (architecture XLM-RoBERTa).
 */
class UnigramJsonTokenizer(
    private val pieceIds: Map<String, Int>,
    private val pieceScores: FloatArray,
    private val maxPieceLen: Int,
    private val bosId: Long = 0L,
    private val eosId: Long = 2L,
    private val unkId: Long = 3L,
    private val textPrefix: String = "query: "
) : OnnxTextTokenizer {

    override fun encode(text: String, maxLength: Int): OnnxTokenizedInput {
        val safeMax = maxLength.coerceAtLeast(4)
        val prefixed = if (textPrefix.isNotEmpty() && !text.startsWith(textPrefix)) {
            textPrefix + text.trim()
        } else {
            text.trim()
        }

        val normalized = normalizeSentencePiece(prefixed)
        val ids = ArrayList<Long>(minOf(safeMax, normalized.length / 2 + 4))
        ids.add(bosId)

        if (normalized.isNotEmpty()) {
            val segmented = viterbiSegment(normalized, maxTokens = safeMax - 2)
            ids.addAll(segmented)
        }
        ids.add(eosId)

        val inputIds = ids.toLongArray()
        val attentionMask = LongArray(inputIds.size) { 1L }
        val tokenTypeIds = LongArray(inputIds.size) { 0L }
        return OnnxTokenizedInput(inputIds, attentionMask, tokenTypeIds)
    }

    private fun normalizeSentencePiece(raw: String): String {
        val collapsed = raw.trim().replace(Regex("\\s+"), " ")
        if (collapsed.isEmpty()) return ""
        return "\u2581" + collapsed.replace(' ', '\u2581')
    }

    private fun viterbiSegment(input: String, maxTokens: Int): List<Long> {
        // Pour éviter une matrice DP trop grande sur de très longs blocs, borner à 1800 caractères
        val s = if (input.length > 1800) input.substring(0, 1800) else input
        val n = s.length
        val bestScore = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val bestPrev = IntArray(n + 1) { -1 }
        val bestTokenId = IntArray(n + 1) { unkId.toInt() }
        bestScore[0] = 0f

        for (i in 0 until n) {
            val baseScore = bestScore[i]
            if (baseScore == Float.NEGATIVE_INFINITY) continue

            var matchedAny = false
            val maxEnd = minOf(n, i + maxPieceLen)
            for (end in (i + 1)..maxEnd) {
                val sub = s.substring(i, end)
                val id = pieceIds[sub]
                if (id != null) {
                    matchedAny = true
                    val score = baseScore + (if (id in pieceScores.indices) pieceScores[id] else -10f)
                    if (score > bestScore[end]) {
                        bestScore[end] = score
                        bestPrev[end] = i
                        bestTokenId[end] = id
                    }
                }
            }

            if (!matchedAny) {
                val next = i + 1
                val score = baseScore - 20f
                if (score > bestScore[next]) {
                    bestScore[next] = score
                    bestPrev[next] = i
                    bestTokenId[next] = unkId.toInt()
                }
            }
        }

        val reversed = ArrayList<Long>()
        var pos = n
        while (pos > 0) {
            val prev = bestPrev[pos]
            if (prev < 0) {
                reversed.add(unkId)
                pos--
            } else {
                reversed.add(bestTokenId[pos].toLong())
                pos = prev
            }
        }
        reversed.reverse()
        return if (reversed.size > maxTokens) reversed.subList(0, maxTokens) else reversed
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun fromTokenizerJsonFile(file: File, textPrefix: String = "query: "): UnigramJsonTokenizer {
            val content = file.readText(Charsets.UTF_8)
            return fromTokenizerJsonString(content, textPrefix)
        }

        fun fromTokenizerJsonString(jsonText: String, textPrefix: String = "query: "): UnigramJsonTokenizer {
            val root = json.parseToJsonElement(jsonText).jsonObject
            val modelObj = root["model"]?.jsonObject
                ?: throw IllegalArgumentException("Champ 'model' absent dans tokenizer.json")
            val vocabArray: JsonArray = modelObj["vocab"]?.jsonArray
                ?: throw IllegalArgumentException("Champ 'model.vocab' absent dans tokenizer.json")

            val size = vocabArray.size
            val pieceIds = HashMap<String, Int>((size * 1.35f).toInt().coerceAtLeast(16))
            val pieceScores = FloatArray(size) { -10f }
            var maxLen = 1

            for (idx in 0 until size) {
                val entry = vocabArray[idx]
                if (entry is JsonArray && entry.size >= 2) {
                    val piece = entry[0].jsonPrimitive.contentOrNull ?: continue
                    val score = entry[1].jsonPrimitive.doubleOrNull?.toFloat() ?: -10f
                    pieceIds[piece] = idx
                    pieceScores[idx] = score
                    if (piece.length > maxLen && piece.length <= 32) {
                        maxLen = piece.length
                    }
                }
            }

            var bosId = (pieceIds["<s>"] ?: 0).toLong()
            var eosId = (pieceIds["</s>"] ?: 2).toLong()
            var unkId = (modelObj["unk_id"]?.jsonPrimitive?.intOrNull ?: pieceIds["<unk>"] ?: 3).toLong()

            val addedTokens = root["added_tokens"] as? JsonArray
            addedTokens?.forEach { elem ->
                val obj = elem as? JsonObject ?: return@forEach
                val id = obj["id"]?.jsonPrimitive?.intOrNull ?: return@forEach
                when (obj["content"]?.jsonPrimitive?.contentOrNull) {
                    "<s>" -> bosId = id.toLong()
                    "</s>" -> eosId = id.toLong()
                    "<unk>" -> unkId = id.toLong()
                }
            }

            return UnigramJsonTokenizer(
                pieceIds = pieceIds,
                pieceScores = pieceScores,
                maxPieceLen = maxLen.coerceIn(4, 32),
                bosId = bosId,
                eosId = eosId,
                unkId = unkId,
                textPrefix = textPrefix
            )
        }
    }
}
