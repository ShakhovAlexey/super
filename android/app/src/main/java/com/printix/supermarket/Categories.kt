package com.printix.supermarket

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Категории «Моих товаров» в порядке обхода магазина */
object Categories {
    val all = listOf(
        "Овощи и фрукты", "Мясо, птица, рыба", "Молочное и яйца", "Хлеб и выпечка", "Колбасы и деликатесы",
        "Бакалея", "Консервы, соусы, специи", "Заморозка", "Сладости и снеки", "Напитки", "Алкоголь",
        "Бытовая химия", "Гигиена и косметика", "Для дома и кухни", "Другое",
    )
    val icon = mapOf(
        "Овощи и фрукты" to "🥕", "Мясо, птица, рыба" to "🍗", "Молочное и яйца" to "🥛", "Хлеб и выпечка" to "🥖",
        "Колбасы и деликатесы" to "🥓", "Бакалея" to "🍝", "Консервы, соусы, специи" to "🥫", "Заморозка" to "🧊",
        "Сладости и снеки" to "🍫", "Напитки" to "🥤", "Алкоголь" to "🍷", "Бытовая химия" to "🧴",
        "Гигиена и косметика" to "🪥", "Для дома и кухни" to "🏠", "Другое" to "📦",
    )
    const val NONE = "Без категории"

    /** Разложить товары по категориям через Claude. Вход: id -> «название (иврит)». */
    suspend fun classify(key: String, items: Map<Long, String>): Map<Long, String> = withContext(Dispatchers.IO) {
        if (items.isEmpty() || key.isBlank()) return@withContext emptyMap()
        val out = HashMap<Long, String>()
        items.entries.chunked(80).forEach { chunk ->
            val list = JSONArray(chunk.map { JSONObject().put("id", it.key).put("name", it.value) })
            val prompt = "Разложи товары из супермаркета по категориям. Категории (пиши ТОЧНО так): " +
                all.joinToString("; ") + ".\nОтветь ТОЛЬКО JSON-объектом {\"id\": \"категория\"}.\nТовары: $list"
            val body = JSONObject().put("model", "claude-haiku-5-5").put("max_tokens", 4000)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            val c = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 20000; c.readTimeout = 120000
            c.setRequestProperty("x-api-key", key.trim())
            c.setRequestProperty("anthropic-version", "2023-06-01")
            c.setRequestProperty("content-type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            if (c.responseCode !in 200..299) { c.disconnect(); throw IllegalStateException("Claude API ответил ${c.responseCode}") }
            val resp = JSONObject(c.inputStream.bufferedReader().readText()); c.disconnect()
            val text = (0 until resp.getJSONArray("content").length()).joinToString("") { resp.getJSONArray("content").getJSONObject(it).optString("text") }
            val o = JSONObject(text.substring(text.indexOf('{'), text.lastIndexOf('}') + 1))
            o.keys().forEach { k -> val v = o.optString(k); k.toLongOrNull()?.let { id -> out[id] = if (v in all) v else "Другое" } }
        }
        out
    }
}
