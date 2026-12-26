package com.printix.supermarket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

// ---------- Чек ----------

data class ReceiptLine(
    val name: String,          // как в чеке (иврит)
    val ru: String,            // по-русски
    val code: String?,         // штрихкод, если есть
    val qty: Double,
    val unit: Double,          // цена за штуку / за кг
    val sum: Double,
    val weighted: Boolean,
    var matched: String? = null, // штрихкод найденного товара в каталоге
) {
    fun toJson() = JSONObject().apply {
        put("name", name); put("ru", ru); put("code", code ?: JSONObject.NULL); put("qty", qty); put("unit", unit)
        put("sum", sum); put("weighted", weighted); put("matched", matched ?: JSONObject.NULL)
    }
    companion object {
        fun from(o: JSONObject) = ReceiptLine(
            name = o.optString("name"), ru = o.optString("ru").ifBlank { o.optString("name") },
            code = o.optString("code").takeIf { it.isNotBlank() && it != "null" }?.filter { it.isDigit() }?.trimStart('0')?.ifBlank { null },
            qty = o.optDouble("qty", 1.0).takeIf { !it.isNaN() } ?: 1.0,
            unit = o.optDouble("unit", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            sum = o.optDouble("sum", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            weighted = o.optBoolean("weighted"),
            matched = o.optString("matched").takeIf { it.isNotBlank() && it != "null" },
        )
    }
}

data class Receipt(
    val id: Long,
    val store: String,          // K/S/D/M/L или "?"
    val storeName: String,
    val date: String,           // YYYY-MM-DD
    val total: Double,
    val lines: List<ReceiptLine>,
    val discounts: Double,      // сумма скидок (отрицательные строки)
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("store", store); put("storeName", storeName); put("date", date); put("total", total)
        put("discounts", discounts); put("lines", JSONArray(lines.map { it.toJson() }))
    }
    companion object {
        fun from(o: JSONObject) = Receipt(
            id = o.optLong("id"), store = o.optString("store", "?"), storeName = o.optString("storeName"),
            date = o.optString("date"), total = o.optDouble("total", 0.0), discounts = o.optDouble("discounts", 0.0),
            lines = o.optJSONArray("lines")?.let { a -> (0 until a.length()).map { ReceiptLine.from(a.getJSONObject(it)) } } ?: emptyList(),
        )
    }
}

/** Цена, увиденная в чеке (для магазинов без открытых файлов: Merkaza, Лаав) */
data class Seen(val code: String, val he: String, val ru: String, val weighted: Boolean, val prices: Map<String, Pair<Double, String>>)

fun storeFromName(n: String): String {
    val s = n.lowercase()
    return when {
        "מרכזה" in s || "merkaza" in s || "מ.ח" in s || "מרקזה" in s -> "M"
        "קינג" in s || "king" in s -> "K"
        "קשת" in s || "keshet" in s -> "S"
        "דבאח" in s || "dabach" in s || "dabbah" in s -> "D"
        "להב" in s || "lahav" in s -> "L"
        else -> "?"
    }
}

// ---------- Разбор через Claude ----------

object ReceiptReader {
    private const val API = "https://api.anthropic.com/v1/messages"
    private const val TEXT_MODEL = "claude-haiku-5-5"
    private const val PHOTO_MODEL = "claude-opus-5-5" // фото мелкого чека — нужна самая точная модель

    private val PROMPT = """
Это чек израильского супермаркета. Верни ТОЛЬКО JSON без пояснений:
{"store": "название магазина как в чеке", "date": "YYYY-MM-DD", "total": итог к оплате (число),
 "lines": [{"name": "название как в чеке (иврит)", "ru": "коротко по-русски", "code": "штрихкод/код товара или null",
            "qty": количество или вес, "unit": цена за штуку или за кг, "sum": сумма строки, "weighted": true если весовой}],
 "discounts": сумма всех скидок (отрицательных строк) как положительное число}
Правила: строки депозита за бутылки (פיקדון) НЕ включай в lines. Строки скидок (красные, со знаком минус, «מבצע», «מגוון») НЕ включай
в lines — только сложи их в discounts. Код товара — это число под/рядом с названием (часто 13 цифр, у весовых короткий).
Если дата в формате ДД-ММ — года ставь как в чеке. Не выдумывай: чего нет в чеке — null.
Как устроен израильский бумажный чек: строка «штрихкод название сумма», под ней иногда «2 X 9.90 יחידה» (количество × цена)
или «0.516 X 68.99 ק"ג» (вес × цена за кг) и сумма; строки «* הנחה …» со знаком минус — это скидки.
Числа читай очень внимательно, сумма строк минус скидки должна сходиться с «לתשלום».
""".trimIndent()

    private fun call(key: String, model: String, content: JSONArray): JSONObject {
        val body = JSONObject().put("model", model).put("max_tokens", 8000)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val c = URL(API).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 20000; c.readTimeout = 90000
        c.setRequestProperty("x-api-key", key.trim())
        c.setRequestProperty("anthropic-version", "2023-06-01")
        c.setRequestProperty("content-type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        c.disconnect()
        if (code == 401 || code == 403) throw IllegalStateException("Ключ Claude API не принят. Проверь его во вкладке «Чеки» → ⚙.")
        if (code !in 200..299) throw IllegalStateException("Claude API ответил $code: ${text.take(200)}")
        val resp = JSONObject(text)
        val out = (0 until resp.getJSONArray("content").length())
            .joinToString("") { resp.getJSONArray("content").getJSONObject(it).optString("text") }
        val json = out.substring(out.indexOf('{'), out.lastIndexOf('}') + 1)
        return JSONObject(json)
    }

    /** Электронный чек по ссылке: открываем страницу с телефона, как браузер, и отдаём текст Claude */
    suspend fun fromUrl(key: String, url: String): JSONObject = withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) Super/1.0")
        c.connectTimeout = 20000; c.readTimeout = 60000; c.instanceFollowRedirects = true
        val html = c.inputStream.bufferedReader().readText()
        c.disconnect()
        val text = html
            .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</(div|tr|p|li|td|th|span)>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            .lines().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.isNotBlank() }
            .joinToString("\n").take(40000)
        fromText(key, text)
    }

    /** Текст чека, уже показанного в WebView (страница собирается JavaScript-ом) */
    suspend fun fromText(key: String, text: String): JSONObject = withContext(Dispatchers.IO) {
        val t = text.lines().map { it.trim() }.filter { it.isNotBlank() }.joinToString("\n").take(40000)
        if (t.length < 50 || !t.any { it.isDigit() }) throw IllegalStateException("Страница чека пустая — подожди, пока чек загрузится, и нажми ещё раз")
        call(key, TEXT_MODEL, JSONArray().put(JSONObject().put("type", "text").put("text", PROMPT + "\n\nТекст чека:\n" + t)))
    }

    /** Фото бумажного чека (одно или несколько). Длинный чек режем на куски, чтобы мелкий текст не терялся. */
    suspend fun fromPhotos(ctx: Context, key: String, uris: List<Uri>): JSONObject = withContext(Dispatchers.IO) {
        val content = JSONArray()
        var parts = 0
        fun addImage(b: Bitmap) {
            val scale = minOf(1f, 1500f / b.width, 1500f / b.height)
            val small = if (scale < 1f) Bitmap.createScaledBitmap(b, (b.width * scale).toInt(), (b.height * scale).toInt(), true) else b
            val bos = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 90, bos)
            content.put(JSONObject().put("type", "image").put("source", JSONObject().put("type", "base64")
                .put("media_type", "image/jpeg").put("data", Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP))))
            parts++
        }
        uris.take(5).forEach { uri ->
            val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: throw IllegalStateException("Не удалось открыть фото")
            // высокий узкий чек: режем по высоте на куски ~1.3 ширины с нахлёстом 12%
            if (bmp.height > bmp.width * 1.8f) {
                val step = (bmp.width * 1.3f).toInt()
                val overlap = (step * 0.12f).toInt()
                var y = 0
                while (y < bmp.height && parts < 16) {
                    val h = minOf(step + overlap, bmp.height - y)
                    addImage(Bitmap.createBitmap(bmp, 0, y, bmp.width, h))
                    y += step
                }
            } else addImage(bmp)
        }
        content.put(JSONObject().put("type", "text").put("text",
            PROMPT + if (parts > 1) "\nЭто $parts фрагментов одного чека сверху вниз с нахлёстом — строки на стыках не дублируй." else ""))
        call(key, PHOTO_MODEL, content)
    }

    /** Превратить ответ Claude в чек и сопоставить строки с каталогом */
    fun toReceipt(o: JSONObject, cat: Catalog, id: Long): Receipt {
        val storeName = o.optString("store")
        val store = storeFromName(storeName)
        val lines = o.optJSONArray("lines")?.let { a -> (0 until a.length()).map { ReceiptLine.from(a.getJSONObject(it)) } } ?: emptyList()
        lines.forEach { l -> l.matched = match(l, store, cat) }
        val date = o.optString("date").takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
            ?: java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        return Receipt(id, store, storeName, date, o.optDouble("total", lines.sumOf { it.sum }),
            lines.filter { !it.name.contains("פיקדון") }, o.optDouble("discounts", 0.0).let { if (it.isNaN()) 0.0 else kotlin.math.abs(it) })
    }

    private fun match(l: ReceiptLine, store: String, cat: Catalog): String? {
        l.code?.let { if (cat.products.containsKey(it)) return it }
        // без штрихкода: в том же магазине та же цена и общее слово в названии
        if (store in Stores.order && l.unit > 0) {
            val words = l.name.split(" ").filter { it.length >= 3 }
            return cat.products.values.firstOrNull { p ->
                p.price[store]?.let { kotlin.math.abs(it - l.unit) < 0.01 } == true && words.any { it in p.he }
            }?.code
        }
        return l.code // код есть, но товара нет в файлах (например, Merkaza) — всё равно запомним по нему
    }
}

// ---------- Хранение чеков и увиденных цен ----------

class ReceiptStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("receipts", Context.MODE_PRIVATE)

    var apiKey: String
        get() = sp.getString("key", "") ?: ""
        set(v) { sp.edit().putString("key", v.trim()).apply() }

    var receipts: List<Receipt>
        get() = runCatching {
            val a = JSONArray(sp.getString("list", "[]"))
            (0 until a.length()).map { Receipt.from(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) { sp.edit().putString("list", JSONArray(v.map { it.toJson() }).toString()).apply() }

    /** Цены из чеков: штрихкод -> магазин -> (цена, дата); берём самый свежий чек */
    fun seen(): Map<String, Seen> {
        val out = HashMap<String, Seen>()
        receipts.sortedBy { it.date }.forEach { r ->
            if (r.store == "?") return@forEach
            r.lines.forEach { l ->
                val code = l.matched ?: l.code ?: return@forEach
                if (l.unit <= 0) return@forEach
                val old = out[code]
                out[code] = Seen(code, old?.he ?: l.name, old?.ru ?: l.ru, l.weighted,
                    (old?.prices ?: emptyMap()) + (r.store to (l.unit to r.date)))
            }
        }
        return out
    }
}

// ---------- «Пора купить»: как часто я покупаю каждый товар ----------

data class Due(val item: MyItem, val lastDate: String, val everyDays: Int, val daysSince: Int, val times: Int)

/**
 * Для каждого моего товара ищем по чекам даты покупок. Если покупок на разные дни хотя бы 2,
 * средний промежуток = (последняя − первая) / (число покупок − 1). Товар «пора купить»,
 * если с последней покупки прошло не меньше 85% этого промежутка.
 */
fun dueItems(items: List<MyItem>, receipts: List<Receipt>, today: java.time.LocalDate = java.time.LocalDate.now()): List<Due> {
    val datesByCode = HashMap<String, MutableSet<java.time.LocalDate>>()
    receipts.forEach { r ->
        val d = runCatching { java.time.LocalDate.parse(r.date) }.getOrNull() ?: return@forEach
        r.lines.forEach { l -> (l.matched ?: l.code)?.let { datesByCode.getOrPut(it) { mutableSetOf() }.add(d) } }
    }
    return items.mapNotNull { item ->
        val dates = item.codes.flatMap { datesByCode[it].orEmpty() }.toSortedSet()
        if (dates.size < 2) return@mapNotNull null
        val span = java.time.temporal.ChronoUnit.DAYS.between(dates.first(), dates.last()).toInt()
        val every = maxOf(2, span / (dates.size - 1))
        val since = java.time.temporal.ChronoUnit.DAYS.between(dates.last(), today).toInt()
        // пора — если прошло ≥85% обычного промежутка; но если прошло больше 3 промежутков, товар уже не регулярный
        if (since >= every * 0.85 && since <= every * 3) Due(item, dates.last().toString(), every, since, dates.size) else null
    }.sortedByDescending { it.daysSince.toDouble() / it.everyDays }
}

/** Сколько раз товар был в чеках — чтобы понимать, хватает ли истории */
fun receiptDays(receipts: List<Receipt>) = receipts.map { it.date }.distinct().size
