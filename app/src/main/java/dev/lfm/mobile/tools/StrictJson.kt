package dev.lfm.mobile.tools

/**
 * Strict RFC 8259 parser for tool arguments. Android's org.json is lenient (comments, single quotes,
 * trailing data, unquoted strings), so model output is parsed here instead. Accepts one JSON object
 * whose values are strings, numbers, booleans or arrays of those; nothing else.
 */
object StrictJson {
    fun parseArguments(text: String): Map<String, Any> {
        val p = Parser(text)
        p.ws(); val value = p.obj(); p.ws()
        require(p.done()) { "Trailing data after arguments object" }
        return value
    }

    private class Parser(val s: String) {
        var i = 0
        fun done() = i == s.length
        fun ws() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun expect(c: Char) { require(i < s.length && s[i] == c) { "Expected '$c' at $i" }; i++ }

        fun obj(): Map<String, Any> {
            expect('{'); ws()
            val out = LinkedHashMap<String, Any>()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                ws(); val key = string(); ws(); expect(':'); ws()
                require(key !in out) { "Duplicate argument $key" }
                out[key] = value(allowArray = true)
                ws()
                require(i < s.length) { "Unterminated arguments object" }
                if (s[i] == ',') { i++; continue }
                expect('}'); return out
            }
        }

        fun value(allowArray: Boolean): Any {
            require(i < s.length) { "Missing value" }
            return when (val c = s[i]) {
                '"' -> string()
                '[' -> { require(allowArray) { "Nested arrays are not allowed" }; array() }
                't' -> literal("true", true)
                'f' -> literal("false", false)
                else -> if (c == '-' || c in '0'..'9') number() else throw IllegalArgumentException("Unsupported value at $i")
            }
        }

        fun array(): List<Any> {
            expect('['); ws()
            val out = ArrayList<Any>()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                ws(); out += value(allowArray = false); ws()
                require(i < s.length) { "Unterminated array" }
                if (s[i] == ',') { i++; continue }
                expect(']'); return out
            }
        }

        fun literal(word: String, v: Boolean): Boolean {
            require(s.startsWith(word, i)) { "Invalid literal at $i" }; i += word.length; return v
        }

        fun number(): Any {
            val start = i
            if (s[i] == '-') i++
            require(i < s.length && s[i] in '0'..'9') { "Invalid number at $start" }
            if (s[i] == '0') i++ else while (i < s.length && s[i] in '0'..'9') i++
            var fractional = false
            if (i < s.length && s[i] == '.') {
                fractional = true; i++
                require(i < s.length && s[i] in '0'..'9') { "Invalid number at $start" }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                fractional = true; i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                require(i < s.length && s[i] in '0'..'9') { "Invalid number at $start" }
                while (i < s.length && s[i] in '0'..'9') i++
            }
            val text = s.substring(start, i)
            return if (fractional) text.toDouble() else (text.toLongOrNull() ?: throw IllegalArgumentException("Number out of range"))
        }

        fun string(): String {
            expect('"')
            val b = StringBuilder()
            while (true) {
                require(i < s.length) { "Unterminated string" }
                val c = s[i++]
                when {
                    c == '"' -> return b.toString()
                    c == '\\' -> {
                        require(i < s.length) { "Unterminated escape" }
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> b.append(e)
                            'b' -> b.append('\b')
                            'f' -> b.append('\u000C')
                            'n' -> b.append('\n')
                            'r' -> b.append('\r')
                            't' -> b.append('\t')
                            'u' -> {
                                require(i + 4 <= s.length) { "Bad unicode escape" }
                                b.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4
                            }
                            else -> throw IllegalArgumentException("Bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw IllegalArgumentException("Control character in string")
                    else -> b.append(c)
                }
            }
        }
    }
}
