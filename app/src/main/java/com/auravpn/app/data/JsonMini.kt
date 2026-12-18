package com.auravpn.app.data

import com.auravpn.app.ui.L10n

/**
 * محلل/كاتب JSON صغير وكافٍ لبروفايلات SSH/TLS، بدون أي اعتماديات خارجية.
 *
 * نموذج القيم:
 * - object  -> [Map] ‏(LinkedHashMap، بترتيب الإدخال)
 * - array   -> [List]
 * - string  -> [String]
 * - number  -> [Long] إن كان صحيحاً وضمن المدى، وإلا [Double]
 * - boolean -> [Boolean]
 * - null    -> null
 *
 * صارم عمداً: يرفض المحتوى الزائد بعد القيمة، والمفاتيح المكررة، وأحرف
 * التحكم غير المُهرَّبة داخل النصوص، والهروب غير الصالح، والتعمّق المفرط.
 * رسائل الأخطاء لا تتضمن أي جزء من المدخلات (قد تحتوي أسراراً).
 */
object JsonMini {

    private const val MAX_INPUT_LENGTH = 4 * 1024 * 1024
    private const val MAX_DEPTH = 64

    fun parse(text: String): Any? {
        require(text.length <= MAX_INPUT_LENGTH) { L10n.t("حجم JSON أكبر من الحد المسموح") }
        val parser = Parser(text)
        val value = parser.parseValue(0)
        parser.skipWhitespace()
        if (!parser.atEnd()) throw IllegalArgumentException(L10n.t("محتوى زائد بعد نهاية JSON"))
        return value
    }

    /** يكتب قيمة من نموذج القيم أعلاه كـ JSON. */
    fun stringify(value: Any?): String {
        val sb = StringBuilder()
        writeValue(sb, value, 0)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, value: Any?, depth: Int) {
        require(depth <= MAX_DEPTH) { L10n.t("تعمّق JSON أكبر من الحد المسموح") }
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is String -> writeString(sb, value)
            is Int, is Long, is Short, is Byte -> sb.append(value.toString())
            is Double -> {
                require(value.isFinite()) { L10n.t("لا يمكن كتابة عدد غير منتهٍ في JSON") }
                sb.append(value.toString())
            }
            is Float -> {
                require(value.isFinite()) { L10n.t("لا يمكن كتابة عدد غير منتهٍ في JSON") }
                sb.append(value.toString())
            }
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    require(k is String) { L10n.t("مفاتيح JSON يجب أن تكون نصوصاً") }
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    writeValue(sb, v, depth + 1)
                }
                sb.append('}')
            }
            is List<*> -> {
                sb.append('[')
                value.forEachIndexed { index, item ->
                    if (index > 0) sb.append(',')
                    writeValue(sb, item, depth + 1)
                }
                sb.append(']')
            }
            else -> throw IllegalArgumentException(L10n.t("نوع غير مدعوم في JSON"))
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> {
                    if (c < ' ') {
                        sb.append("\\u")
                        sb.append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(c)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val text: String) {
        private var pos = 0

        fun atEnd(): Boolean = pos >= text.length

        fun skipWhitespace() {
            while (pos < text.length &&
                (text[pos] == ' ' || text[pos] == '\t' || text[pos] == '\n' || text[pos] == '\r')
            ) pos++
        }

        private fun fail(reason: String): Nothing =
            throw IllegalArgumentException(L10n.t("JSON غير صالح: $reason"))

        private fun peek(): Char {
            if (pos >= text.length) fail(L10n.t("نهاية غير متوقعة"))
            return text[pos]
        }

        fun parseValue(depth: Int): Any? {
            if (depth > MAX_DEPTH) fail(L10n.t("تعمّق أكبر من الحد المسموح"))
            skipWhitespace()
            return when (peek()) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> fail(L10n.t("قيمة غير متوقعة"))
            }
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            if (!text.regionMatches(pos, literal, 0, literal.length)) fail(L10n.t("قيمة غير متوقعة"))
            pos += literal.length
            return value
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            pos++ // '{'
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("مفتاح كائن يجب أن يكون نصاً")
                val key = parseString()
                if (result.containsKey(key)) fail(L10n.t("مفتاح مكرر في الكائن"))
                skipWhitespace()
                if (peek() != ':') fail(L10n.t("متوقع ':' بعد المفتاح"))
                pos++
                result[key] = parseValue(depth + 1)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return result
                    }
                    else -> fail(L10n.t("متوقع ',' أو '}' في الكائن"))
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            pos++ // '['
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return result
            }
            while (true) {
                result.add(parseValue(depth + 1))
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return result
                    }
                    else -> fail(L10n.t("متوقع ',' أو ']' في المصفوفة"))
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (true) {
                if (pos >= text.length) fail(L10n.t("نص غير منتهٍ"))
                val c = text[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> sb.append(parseEscape())
                    c < ' ' -> fail(L10n.t("حرف تحكم غير مُهرَّب داخل نص"))
                    else -> sb.append(c)
                }
            }
        }

        private fun parseEscape(): CharSequence {
            if (pos >= text.length) fail(L10n.t("هروب غير منتهٍ"))
            return when (text[pos++]) {
                '"' -> "\""
                '\\' -> "\\"
                '/' -> "/"
                'b' -> "\b"
                'f' -> "\u000C"
                'n' -> "\n"
                'r' -> "\r"
                't' -> "\t"
                'u' -> parseUnicodeEscape()
                else -> fail(L10n.t("تسلسل هروب غير صالح"))
            }
        }

        private fun parseUnicodeEscape(): CharSequence {
            val first = parseHex4()
            if (first in 0xD800..0xDBFF) {
                // زوج بديل (surrogate pair): يجب أن يتبعه \uDC00..\uDFFF
                if (pos + 1 < text.length && text[pos] == '\\' && text[pos + 1] == 'u') {
                    pos += 2
                    val second = parseHex4()
                    if (second !in 0xDC00..0xDFFF) fail(L10n.t("زوج Unicode بديل غير صالح"))
                    return String(charArrayOf(first.toChar(), second.toChar()))
                }
                fail(L10n.t("زوج Unicode بديل غير مكتمل"))
            }
            if (first in 0xDC00..0xDFFF) fail(L10n.t("زوج Unicode بديل غير صالح"))
            return first.toChar().toString()
        }

        private fun parseHex4(): Int {
            if (pos + 4 > text.length) fail(L10n.t("هروب Unicode غير مكتمل"))
            var value = 0
            repeat(4) {
                val digit = text[pos++].digitToIntOrNull(16) ?: fail(L10n.t("هروب Unicode غير صالح"))
                value = value * 16 + digit
            }
            return value
        }

        private fun parseNumber(): Any {
            val start = pos
            if (peek() == '-') pos++
            if (pos >= text.length) fail(L10n.t("عدد غير مكتمل"))
            when {
                text[pos] == '0' -> pos++
                text[pos] in '1'..'9' -> while (pos < text.length && text[pos].isDigit()) pos++
                else -> fail(L10n.t("عدد غير صالح"))
            }
            var isDouble = false
            if (pos < text.length && text[pos] == '.') {
                isDouble = true
                pos++
                if (pos >= text.length || !text[pos].isDigit()) fail(L10n.t("عدد غير صالح"))
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                isDouble = true
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos >= text.length || !text[pos].isDigit()) fail(L10n.t("عدد غير صالح"))
                while (pos < text.length && text[pos].isDigit()) pos++
            }
            val raw = text.substring(start, pos)
            if (!isDouble) {
                raw.toLongOrNull()?.let { return it }
            }
            val d = raw.toDoubleOrNull() ?: fail(L10n.t("عدد غير صالح"))
            if (!d.isFinite()) fail(L10n.t("عدد خارج المدى"))
            return d
        }
    }
}
