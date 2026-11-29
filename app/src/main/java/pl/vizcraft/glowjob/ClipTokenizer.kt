package pl.vizcraft.glowjob

import java.io.File

/** CLIP BPE tokenizer (same output as transformers' CLIPTokenizer for SD 1.5 prompts). */
class ClipTokenizer(vocabJson: String, merges: List<String>) {
    private val encoder: Map<String, Int> = parseVocab(vocabJson)
    private val ranks = HashMap<Pair<String, String>, Int>()
    private val byteEncoder = bytesToUnicode()
    private val cache = HashMap<String, List<String>>()
    private val pat = Regex(
        """<\|startoftext\|>|<\|endoftext\|>|'s|'t|'re|'ve|'m|'ll|'d|[\p{L}]+|[\p{N}]|[^\s\p{L}\p{N}]+""",
        RegexOption.IGNORE_CASE
    )

    init {
        // first line is a version header; transformers uses merges[1 : 49152 - 256 - 2 + 1]
        val lines = merges.drop(1).take(49152 - 256 - 2)
        lines.forEachIndexed { i, l ->
            val p = l.trim().split(" ")
            if (p.size == 2) ranks[p[0] to p[1]] = i
        }
    }

    fun encode(text: String, maxLen: Int = 77): LongArray {
        val ids = ArrayList<Int>()
        ids.add(BOS)
        val clean = text.replace(Regex("\\s+"), " ").trim().lowercase()
        for (m in pat.findAll(clean)) {
            val tok = m.value.toByteArray(Charsets.UTF_8).joinToString("") { byteEncoder[it.toInt() and 0xff]!!.toString() }
            for (b in bpe(tok)) ids.add(encoder[b] ?: continue)
        }
        val out = LongArray(maxLen) { EOS.toLong() }
        val n = minOf(ids.size, maxLen - 1)
        for (i in 0 until n) out[i] = ids[i].toLong()
        out[n] = EOS.toLong()
        return out
    }

    private fun bpe(token: String): List<String> {
        cache[token]?.let { return it }
        var word = token.dropLast(1).map { it.toString() } + (token.last().toString() + "</w>")
        if (word.size == 1) return word.also { cache[token] = it }
        while (true) {
            var best: Pair<String, String>? = null
            var bestRank = Int.MAX_VALUE
            for (i in 0 until word.size - 1) {
                val r = ranks[word[i] to word[i + 1]] ?: continue
                if (r < bestRank) { bestRank = r; best = word[i] to word[i + 1] }
            }
            if (best == null) break
            val nw = ArrayList<String>()
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == best.first && word[i + 1] == best.second) {
                    nw.add(best.first + best.second); i += 2
                } else {
                    nw.add(word[i]); i++
                }
            }
            word = nw
            if (word.size == 1) break
        }
        cache[token] = word
        return word
    }

    companion object {
        const val BOS = 49406
        const val EOS = 49407

        fun load(dir: File) = ClipTokenizer(File(dir, "vocab.json").readText(), File(dir, "merges.txt").readLines())

        private fun bytesToUnicode(): Map<Int, Char> {
            val bs = ArrayList<Int>()
            bs += ('!'.code..'~'.code); bs += ('¡'.code..'¬'.code); bs += ('®'.code..'ÿ'.code)
            val cs = ArrayList(bs)
            var n = 0
            for (b in 0 until 256) if (b !in bs) { bs.add(b); cs.add(256 + n); n++ }
            return bs.indices.associate { bs[it] to cs[it].toChar() }
        }

        /** Minimal parser for the flat {"token": id, ...} vocab.json (handles JSON string escapes). */
        private fun parseVocab(s: String): Map<String, Int> {
            val map = HashMap<String, Int>(50000)
            var i = s.indexOf('{') + 1
            val sb = StringBuilder()
            while (i < s.length) {
                while (i < s.length && s[i] != '"' && s[i] != '}') i++
                if (i >= s.length || s[i] == '}') break
                i++
                sb.setLength(0)
                while (s[i] != '"') {
                    if (s[i] == '\\') {
                        i++
                        when (s[i]) {
                            'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                            'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                            else -> sb.append(s[i])
                        }
                    } else sb.append(s[i])
                    i++
                }
                i++
                while (s[i] != ':') i++
                i++
                while (s[i] == ' ') i++
                val st = i
                while (s[i].isDigit()) i++
                map[sb.toString()] = s.substring(st, i).toInt()
            }
            return map
        }
    }
}
