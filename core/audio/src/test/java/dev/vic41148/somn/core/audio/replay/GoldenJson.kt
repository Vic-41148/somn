package dev.vic41148.somn.core.audio.replay

/**
 * Golden expectations for the replay harness (3.8/F13), loaded from
 * `replay/golden.json`. The `split` field marks the frozen acceptance set:
 * fixtures there must never be edited to make a tuning change pass.
 */
data class AudioGolden(
    val name: String,
    val split: String,
    val expectedEvents: List<ExpectedEvent>
)

data class EpochGolden(
    val name: String,
    val split: String,
    val expectedStages: List<String>
)

data class GoldenExpectations(
    val audioFixtures: List<AudioGolden>,
    val epochFixtures: List<EpochGolden>
)

object GoldenJson {

    fun load(text: String): GoldenExpectations {
        val root = parse(text) as? Map<*, *>
            ?: throw IllegalArgumentException("Golden JSON root must be an object")

        val audio = ((root["audioFixtures"] as? List<*>) ?: emptyList<Any?>()).map { entry ->
            val fixture = entry as? Map<*, *>
                ?: throw IllegalArgumentException("audioFixtures entry must be an object")
            AudioGolden(
                name = fixture.requiredString("name"),
                split = fixture["split"]?.toString() ?: "tuning",
                expectedEvents = ((fixture["expectedEvents"] as? List<*>) ?: emptyList<Any?>())
                    .map { eventEntry ->
                        val event = eventEntry as? Map<*, *>
                            ?: throw IllegalArgumentException("expectedEvents entry must be an object")
                        ExpectedEvent(
                            type = event.requiredString("type"),
                            startMs = (event["startMs"] as? Number)?.toLong() ?: 0L,
                            durationSec = (event["durationSec"] as? Number)?.toInt() ?: 0
                        )
                    }
            )
        }
        val epochs = ((root["epochFixtures"] as? List<*>) ?: emptyList<Any?>()).map { entry ->
            val fixture = entry as? Map<*, *>
                ?: throw IllegalArgumentException("epochFixtures entry must be an object")
            EpochGolden(
                name = fixture.requiredString("name"),
                split = fixture["split"]?.toString() ?: "tuning",
                expectedStages = ((fixture["expectedStages"] as? List<*>) ?: emptyList<Any?>())
                    .map { it.toString() }
            )
        }
        return GoldenExpectations(audioFixtures = audio, epochFixtures = epochs)
    }

    private fun Map<*, *>.requiredString(key: String): String =
        (this[key] as? String)
            ?: throw IllegalArgumentException("Golden JSON entry is missing string '$key'")

    /** Minimal JSON parser for the committed golden file - just enough for objects,
     * arrays, strings, numbers, booleans, and null. No third-party dependency. */
    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.parseValue()
        parser.skipWhitespace()
        require(parser.atEnd()) { "Trailing content in golden JSON at index ${parser.index}" }
        return value
    }

    private class Parser(private val text: String) {
        var index: Int = 0
            private set

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun parseValue(): Any? {
            skipWhitespace()
            require(!atEnd()) { "Unexpected end of golden JSON" }
            return when (val char = text[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                else -> parseNumber(char)
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (!atEnd() && text[index] == '}') {
                index++
                return map
            }
            while (true) {
                val key = parseString()
                skipWhitespace()
                expect(':')
                map[key] = parseValue()
                skipWhitespace()
                if (!atEnd() && text[index] == '}') {
                    index++
                    return map
                }
                expect(',')
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (!atEnd() && text[index] == ']') {
                index++
                return list
            }
            while (true) {
                list += parseValue()
                skipWhitespace()
                if (!atEnd() && text[index] == ']') {
                    index++
                    return list
                }
                expect(',')
            }
        }

        private fun parseString(): String {
            skipWhitespace()
            expect('"')
            val builder = StringBuilder()
            while (index < text.length) {
                when (val char = text[index++]) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        require(index < text.length) { "Unterminated escape in golden JSON" }
                        when (val escaped = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'n' -> builder.append('\n')
                            't' -> builder.append('\t')
                            'r' -> builder.append('\r')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'u' -> {
                                require(index + 4 <= text.length) { "Truncated unicode escape" }
                                builder.append(text.substring(index, index + 4).toInt(16).toChar())
                                index += 4
                            }
                            else -> throw IllegalArgumentException(
                                "Unsupported escape '\\$escaped' in golden JSON"
                            )
                        }
                    }
                    else -> builder.append(char)
                }
            }
            throw IllegalArgumentException("Unterminated string in golden JSON")
        }

        private fun parseLiteral(literal: String, value: Any?): Any? {
            require(text.startsWith(literal, index)) { "Expected '$literal' in golden JSON" }
            index += literal.length
            return value
        }

        private fun parseNumber(first: Char): Double {
            val start = index
            require(first == '-' || first.isDigit()) { "Unexpected character '$first' in golden JSON" }
            while (index < text.length &&
                (text[index].isDigit() || text[index] in "-+.eE")
            ) {
                index++
            }
            return text.substring(start, index).toDouble()
        }

        private fun expect(char: Char) {
            skipWhitespace()
            require(!atEnd() && text[index] == char) {
                "Expected '$char' in golden JSON at index $index"
            }
            index++
        }
    }
}
