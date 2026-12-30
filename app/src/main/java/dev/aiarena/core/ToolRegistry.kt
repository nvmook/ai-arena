package dev.aiarena.core

import org.json.JSONObject
import java.lang.IllegalArgumentException
import java.util.Locale

object ToolRegistry {
    private val baseDictionary = mapOf(
        "hello" to "привет", "world" to "мир", "cat" to "кот", "dog" to "собака",
        "apple" to "яблоко", "book" to "книга", "computer" to "компьютер",
        "привет" to "hello", "мир" to "world", "кот" to "cat", "собака" to "dog",
        "яблоко" to "apple", "книга" to "book", "компьютер" to "computer"
    )

    fun execute(toolId: String, args: JSONObject, manifest: ToolManifest): String {
        require(toolId in manifest.enabledTools) { "Инструмент отключён в tools.json" }
        return when (toolId) {
            "calculator.evaluate" -> {
                val expression = args.optString("expression")
                val result = SafeExpression(expression).parse()
                if (!result.isFinite()) throw IllegalArgumentException("Результат не является конечным числом")
                result.toString()
            }
            "dictionary.lookup" -> {
                val word = args.optString("word").trim().lowercase(Locale.ROOT)
                require(word.isNotEmpty() && word.length <= 100) { "Некорректное слово" }
                manifest.dictionary[word] ?: baseDictionary[word] ?: "Слово не найдено"
            }
            else -> throw IllegalArgumentException("Неизвестный инструмент")
        }
    }
}

/** A tiny arithmetic parser. It deliberately does not use eval or a Python runtime. */
private class SafeExpression(private val input: String) {
    private var index = 0
    private var depth = 0

    fun parse(): Double {
        require(input.isNotBlank() && input.length <= 256) { "Формула пустая или слишком длинная" }
        val value = expression()
        skipSpaces()
        require(index == input.length) { "Недопустимый символ в формуле" }
        require(value.isFinite()) { "Переполнение или деление на ноль" }
        return value
    }

    private fun expression(): Double {
        var value = term()
        while (true) {
            skipSpaces()
            value = when (peek()) {
                '+' -> { index++; value + term() }
                '-' -> { index++; value - term() }
                else -> return value
            }
        }
    }

    private fun term(): Double {
        var value = factor()
        while (true) {
            skipSpaces()
            value = when (peek()) {
                '*' -> { index++; value * factor() }
                '/' -> {
                    index++
                    val divisor = factor()
                    require(divisor != 0.0) { "Деление на ноль" }
                    value / divisor
                }
                else -> return value
            }
        }
    }

    private fun factor(): Double {
        skipSpaces()
        return when (peek()) {
            '+' -> { index++; factor() }
            '-' -> { index++; -factor() }
            '(' -> {
                depth++
                require(depth <= 32) { "Слишком глубокие скобки" }
                index++
                val value = expression()
                skipSpaces()
                require(peek() == ')') { "Не закрыта скобка" }
                index++
                depth--
                value
            }
            else -> number()
        }
    }

    private fun number(): Double {
        skipSpaces()
        val start = index
        var dotSeen = false
        while (index < input.length) {
            val c = input[index]
            if (c.isDigit()) index++
            else if (c == '.' && !dotSeen) { dotSeen = true; index++ }
            else break
        }
        require(index > start) { "Ожидалось число" }
        return input.substring(start, index).toDouble()
    }

    private fun peek(): Char? = input.getOrNull(index)
    private fun skipSpaces() { while (index < input.length && input[index].isWhitespace()) index++ }
}


data class RoutedToolCall(val toolId: String, val result: String)

object ToolCallRouter {
    /** Accepts a JSON call emitted by a model; only IDs in ToolRegistry can run. */
    fun route(modelOutput: String, manifest: ToolManifest): RoutedToolCall? {
        val start = modelOutput.indexOf('{')
        val end = modelOutput.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val json = runCatching { JSONObject(modelOutput.substring(start, end + 1)) }.getOrNull() ?: return null
        val toolId = json.optString("tool")
        val arguments = json.optJSONObject("arguments") ?: return null
        if (toolId !in setOf("calculator.evaluate", "dictionary.lookup")) return null
        val result = ToolRegistry.execute(toolId, arguments, manifest)
        return RoutedToolCall(toolId, result)
    }
}
