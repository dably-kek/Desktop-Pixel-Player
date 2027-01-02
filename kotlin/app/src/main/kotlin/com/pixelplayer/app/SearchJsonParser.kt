package com.pixelplayer.app

/**
 * Minimal dependency-free parser for the core search JSON contract.
 *
 * Expected shape: [{"id":123,"title":"...","artist":"...","duration":12345,
 *                   "artwork":"...","permalink":"..."}, ...]
 *
 * Parsing is defensive: malformed items are skipped, unknown fields ignored.
 */
internal object SearchJsonParser {
    fun parseTracks(json: String): List<TrackUiModel> {
        val trimmed = json.trim()
        if (trimmed.isEmpty() || trimmed == "null") return emptyList()
        val parser = Parser(trimmed)
        val value = parser.parseValue()
        val arr = value as? JsonArr ?: return emptyList()
        return arr.items.mapNotNull { item ->
            val obj = (item as? JsonObj)?.map ?: return@mapNotNull null
            val id = (obj["id"] as? JsonNum)?.value?.toLong() ?: return@mapNotNull null
            val title = (obj["title"] as? JsonStr)?.value?.ifBlank { "Без названия" } ?: "Без названия"
            val artist = (obj["artist"] as? JsonStr)?.value.orEmpty()
            val durationMs = (obj["duration"] as? JsonNum)?.value?.toLong() ?: 0L
            val artwork = (obj["artwork"] as? JsonStr)?.value.orEmpty()
            val permalink = (obj["permalink"] as? JsonStr)?.value.orEmpty()
            TrackUiModel(
                id = id,
                title = title,
                artist = artist,
                durationMs = durationMs.coerceAtLeast(0L),
                artworkUrl = artwork,
                permalink = permalink,
                source = TrackSource.REMOTE,
            )
        }
    }

    private sealed interface JsonVal
    private data class JsonObj(val map: Map<String, JsonVal>) : JsonVal
    private data class JsonArr(val items: List<JsonVal>) : JsonVal
    private data class JsonStr(val value: String) : JsonVal
    private data class JsonNum(val value: Double) : JsonVal
    private data class JsonBool(val value: Boolean) : JsonVal
    private data object JsonNull : JsonVal

    private class Parser(private val s: String) {
        private var i = 0

        fun parseValue(): JsonVal {
            skipWs()
            if (i >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val c = s[i]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonStr(parseString())
                't', 'f' -> parseBool()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$c' at $i")
            }
        }

        private fun parseObject(): JsonObj {
            expect('{')
            val map = linkedMapOf<String, JsonVal>()
            skipWs()
            if (peek('}')) {
                i++
                return JsonObj(map)
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWs()
                if (peek('}')) {
                    i++
                    break
                }
                expect(',')
            }
            return JsonObj(map)
        }

        private fun parseArray(): JsonArr {
            expect('[')
            val items = mutableListOf<JsonVal>()
            skipWs()
            if (peek(']')) {
                i++
                return JsonArr(items)
            }
            while (true) {
                items += parseValue()
                skipWs()
                if (peek(']')) {
                    i++
                    break
                }
                expect(',')
            }
            return JsonArr(items)
        }

        private fun parseString(): String {
            expect('"')
            val out = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (i >= s.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = s[i++]) {
                            '"', '\\', '/' -> out.append(esc)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw IllegalArgumentException("Bad unicode escape")
                                val hex = s.substring(i, i + 4)
                                val cp = hex.toIntOrNull(16) ?: throw IllegalArgumentException("Bad unicode escape")
                                out.append(cp.toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("Bad escape: \\$esc")
                        }
                    }
                    else -> out.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): JsonNum {
            val start = i
            if (peek('-')) i++
            while (i < s.length && s[i].isDigit()) i++
            if (i < s.length && s[i] == '.') {
                i++
                while (i < s.length && s[i].isDigit()) i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                while (i < s.length && s[i].isDigit()) i++
            }
            val raw = s.substring(start, i)
            val num = raw.toDoubleOrNull() ?: throw IllegalArgumentException("Bad number: $raw")
            return JsonNum(num)
        }

        private fun parseBool(): JsonBool {
            return when {
                s.startsWith("true", i) -> {
                    i += 4; JsonBool(true)
                }
                s.startsWith("false", i) -> {
                    i += 5; JsonBool(false)
                }
                else -> throw IllegalArgumentException("Bad boolean at $i")
            }
        }

        private fun parseNull(): JsonNull {
            if (!s.startsWith("null", i)) throw IllegalArgumentException("Bad null at $i")
            i += 4
            return JsonNull
        }

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun expect(c: Char) {
            skipWs()
            if (i >= s.length || s[i] != c) throw IllegalArgumentException("Expected '$c' at $i")
            i++
        }

        private fun peek(c: Char): Boolean = i < s.length && s[i] == c
    }
}
