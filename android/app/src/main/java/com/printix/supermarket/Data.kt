package com.printix.supermarket

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

// ---------- Магазины ----------

object Stores {
    val order = listOf("K", "S", "D")
    val names = mapOf("K" to "King Store", "S" to "Кешет", "D" to "Дабах", "M" to "Merkaza", "L" to "Лаав")
    val full = mapOf(
        "K" to "King Store · Офер Центр",
        "S" to "Кешет Теамим · Амаль 1",
        "D" to "Дабах · Назарет",
        "M" to "Merkaza · Ноф а-Галиль",
        "L" to "Махсанэй Лаав",
    )
    fun name(k: String) = names[k] ?: k
}

fun fmt(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else String.format("%.2f", v).trimEnd('0').trimEnd('.', ',')

// ---------- Данные из сборщика ----------

data class Product(
    val code: String,
    val he: String,
    val ru: String?,
    val maker: String,
    val uom: String,          // "100 גרם", "1 קילוגרם"
    val qty: Double?,
    val unitQty: String,
    val weighted: Boolean,
    val price: Map<String, Double>,
    val unitPrice: Map<String, Double>,
) {
    val name: String get() = ru ?: he
    val hasRu: Boolean get() = ru != null
    /** «за кг» / «за 100 г» — подпись к цене за единицу */
    val uomRu: String get() = translateUom(uom)
}

fun translateUom(u: String): String = u
    .replace("קילוגרם", "кг").replace("ק\"ג", "кг").replace("גרם", "г").replace("מיליליטר", "мл")
    .replace("ליטר", "л").replace("יחידות", "шт").replace("יחידה", "шт").trim().let { if (it.isBlank()) "" else "за $it" }

data class Promo(
    val store: String,
    val id: String,
    val he: String,
    val ru: String?,
    val from: String?,
    val to: String?,
    val qty: Double?,
    val price: Double?,
    val club: Boolean,
    val items: List<String>,
    val allCount: Int,
    val cat: String? = null,
) {
    val text: String get() = ru ?: he
    /** Цена за 1 штуку по акции, если её можно посчитать */
    val unitDeal: Double? get() = if (price != null && qty != null && qty >= 1) price / qty else null
    val untilRu: String get() = to?.takeIf { it.length >= 10 }?.let { "до " + it.substring(8, 10) + "." + it.substring(5, 7) } ?: ""
}

data class MerkazaDeal(val ru: String, val price: String, val until: String?, val food: Boolean, val post: Int, val date: String?, val cat: String? = null)

class Catalog(
    val built: String,
    val products: Map<String, Product>,
    val promos: List<Promo>,
    val merkaza: List<MerkazaDeal>,
    val seenDates: Map<String, Map<String, String>> = emptyMap(), // цены из моих чеков: код -> магазин -> дата
) {
    /** Магазины для сравнения: три с открытыми файлами + Merkaza/Лаав, если есть цены из чеков */
    val storeOrder: List<String> by lazy { Stores.order + listOf("M", "L").filter { s -> seenDates.values.any { s in it } } }

    fun withSeen(seen: Map<String, Seen>): Catalog {
        if (seen.isEmpty()) return this
        val prods = HashMap(products)
        val dates = HashMap<String, Map<String, String>>()
        for ((code, s) in seen) {
            val extra = s.prices.filterKeys { it == "M" || it == "L" }
            if (extra.isEmpty()) continue
            val base = prods[code] ?: Product(code, s.he, s.ru, "", "", null, "", s.weighted, emptyMap(), emptyMap())
            prods[code] = base.copy(price = base.price + extra.mapValues { it.value.first })
            dates[code] = extra.mapValues { it.value.second }
        }
        return Catalog(built, prods, promos, merkaza, dates)
    }

    val promosByCode: Map<String, List<Promo>> by lazy {
        val m = HashMap<String, MutableList<Promo>>()
        promos.forEach { p -> p.items.forEach { c -> m.getOrPut(c) { mutableListOf() }.add(p) } }
        m
    }
    val translatedShare: Int get() = if (products.isEmpty()) 0 else products.values.count { it.hasRu } * 100 / products.size

    /** Лучшая цена товара в магазине с учётом акции (без клубных — их показываем отдельно) */
    fun bestIn(code: String, store: String, withClub: Boolean = false): Double? {
        val regular = products[code]?.price?.get(store) ?: return null
        val deal = promosByCode[code].orEmpty().filter { it.store == store && (withClub || !it.club) }
            .mapNotNull { it.unitDeal }.minOrNull()
        return if (deal != null && deal < regular) deal else regular
    }

    fun search(q: String, limit: Int = 150): List<Product> {
        val s = q.trim().lowercase()
        if (s.length < 2) return emptyList()
        val words = s.split(" ").filter { it.isNotBlank() }
        val digits = s.filter { it.isDigit() }
        if (digits.length >= 6 && digits.length == s.length) {
            products[digits.trimStart('0')]?.let { return listOf(it) }
        }
        return products.values.asSequence()
            .filter { p -> val hay = (p.he + " " + (p.ru ?: "") + " " + p.maker).lowercase(); words.all { it in hay } }
            .sortedWith(compareByDescending<Product> { it.price.size }.thenBy { it.name.length })
            .take(limit).toList()
    }

    /** Похожие товары подешевле: первые 2 слова названия на иврите совпадают, та же единица измерения */
    fun cheaperSimilar(p: Product, limit: Int = 6): List<Pair<Product, Double>> {
        val key = p.he.split(" ").filter { it.length > 1 }.take(2)
        if (key.isEmpty()) return emptyList()
        val mine = p.unitPrice.values.minOrNull() ?: return emptyList()
        return products.values.asSequence()
            .filter { it.code != p.code && it.uom == p.uom && key.all { k -> it.he.contains(k) } }
            .mapNotNull { o -> o.unitPrice.values.minOrNull()?.let { o to it } }
            .filter { it.second < mine * 0.97 }
            .sortedBy { it.second }.take(limit).toList()
    }
}

// ---------- Загрузка ----------

object Repo {
    private const val BASE = "https://github.com/ShakhovAlexey/super/releases/download/data-latest/"
    val files = listOf("items.json.gz", "promos.json.gz", "merkaza.json", "history.json")

    @Volatile private var cache: Catalog? = null
    @Volatile private var historyCache: JSONObject? = null

    private fun fetch(url: String, dest: File): Boolean {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000; c.readTimeout = 90000; c.instanceFollowRedirects = true
        return try {
            if (c.responseCode != 200) return false
            val tmp = File(dest.path + ".tmp")
            c.inputStream.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            tmp.renameTo(dest)
        } catch (e: Exception) { false } finally { c.disconnect() }
    }

    /** Скачать свежие данные. true — если основные файлы обновились. */
    suspend fun refresh(ctx: Context): Boolean = withContext(Dispatchers.IO) {
        var ok = true
        for (f in files) {
            val got = fetch(BASE + f, File(ctx.filesDir, f))
            if (!got && f.startsWith("items")) ok = false
        }
        if (ok) { cache = null; historyCache = null }
        ok
    }

    fun hasData(ctx: Context) = File(ctx.filesDir, "items.json.gz").exists()

    private fun readText(ctx: Context, name: String): String? {
        val f = File(ctx.filesDir, name)
        if (!f.exists()) return null
        return if (name.endsWith(".gz")) GZIPInputStream(f.inputStream()).bufferedReader().use { it.readText() }
        else f.readText()
    }

    suspend fun catalog(ctx: Context): Catalog? = withContext(Dispatchers.Default) {
        cache ?: runCatching { parse(ctx) }.getOrNull()?.also { cache = it }
    }

    private fun parse(ctx: Context): Catalog? {
        val itemsDoc = JSONObject(readText(ctx, "items.json.gz") ?: return null)
        val items = itemsDoc.getJSONObject("items")
        val products = HashMap<String, Product>(items.length() * 2)
        val keys = items.keys()
        while (keys.hasNext()) {
            val code = keys.next()
            val o = items.getJSONObject(code)
            products[code] = Product(
                code = code,
                he = o.optString("n"),
                ru = o.optString("ru").ifBlank { null },
                maker = o.optString("m").takeIf { it != "לא ידוע" } ?: "",
                uom = o.optString("uom"),
                qty = o.optDouble("qty").takeIf { !it.isNaN() },
                unitQty = o.optString("uq"),
                weighted = o.optBoolean("w"),
                price = o.optJSONObject("p").toDoubleMap(),
                unitPrice = o.optJSONObject("up").toDoubleMap(),
            )
        }
        val promos = mutableListOf<Promo>()
        readText(ctx, "promos.json.gz")?.let { t ->
            val arr = JSONObject(t).getJSONArray("promos")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                promos += Promo(
                    store = o.optString("s"), id = o.optString("id"), he = o.optString("d"),
                    ru = o.optString("ru").ifBlank { null },
                    from = o.optString("from").ifBlank { null }?.takeIf { it != "null" },
                    to = o.optString("to").ifBlank { null }?.takeIf { it != "null" },
                    qty = o.optDouble("q").takeIf { !it.isNaN() },
                    price = o.optDouble("p").takeIf { !it.isNaN() },
                    club = o.optBoolean("club"),
                    items = o.optJSONArray("it").toStringList(),
                    allCount = o.optInt("all"),
                    cat = o.optString("cat").ifBlank { null },
                )
            }
        }
        val merkaza = mutableListOf<MerkazaDeal>()
        readText(ctx, "merkaza.json")?.let { t ->
            val arr = JSONObject(t).optJSONArray("active") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                merkaza += MerkazaDeal(o.optString("ru"), o.optString("price"),
                    o.optString("until").ifBlank { null }?.takeIf { it != "null" },
                    o.optBoolean("food", true), o.optInt("post"), o.optString("date").ifBlank { null },
                    o.optString("cat").ifBlank { null }?.takeIf { it in Categories.all })
            }
        }
        return Catalog(itemsDoc.optString("built"), products, promos, merkaza)
    }

    /** История цены: магазин -> [(дата, цена)] */
    suspend fun history(ctx: Context, code: String): Map<String, List<Pair<String, Double>>> = withContext(Dispatchers.Default) {
        val h = historyCache ?: runCatching { JSONObject(readText(ctx, "history.json") ?: "{}") }.getOrNull()?.also { historyCache = it }
        val o = h?.optJSONObject(code) ?: return@withContext emptyMap()
        val out = mutableMapOf<String, List<Pair<String, Double>>>()
        o.keys().forEach { s ->
            val a = o.getJSONArray(s)
            out[s] = (0 until a.length()).map { i -> a.getJSONArray(i).let { it.getString(0) to it.getDouble(1) } }
        }
        out
    }
}

private fun JSONObject?.toDoubleMap(): Map<String, Double> {
    if (this == null) return emptyMap()
    val m = HashMap<String, Double>(4)
    keys().forEach { k -> optDouble(k).takeIf { !it.isNaN() }?.let { m[k] = it } }
    return m
}

private fun JSONArray?.toStringList(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }

// ---------- Мои товары (хранятся на телефоне) ----------

data class MyItem(
    val id: Long,
    val title: String,
    val codes: List<String> = emptyList(),   // привязанные штрихкоды; несколько = «любой, самый дешёвый»
    val inList: Boolean = false,             // в текущем списке покупок
    val done: Boolean = false,               // отмечен купленным
    val regular: Boolean = true,             // в постоянном списке
    val onlyPromo: Boolean = false,          // брать только по акции
    val target: Double? = null,              // сообщить, если цена ≤
    val notified: List<String> = emptyList(),// о чём уже сообщали
    val lastBest: Double? = null,            // лучшая цена при прошлой проверке
    val cat: String? = null,                 // категория
) {
    fun toJson() = JSONObject().apply {
        put("id", id); put("title", title); put("codes", JSONArray(codes)); put("inList", inList); put("done", done)
        put("regular", regular); put("onlyPromo", onlyPromo); target?.let { put("target", it) }
        put("notified", JSONArray(notified.takeLast(60))); lastBest?.let { put("lastBest", it) }; cat?.let { put("cat", it) }
    }

    companion object {
        fun from(o: JSONObject) = MyItem(
            id = o.getLong("id"), title = o.optString("title"), codes = o.optJSONArray("codes").toStringList(),
            inList = o.optBoolean("inList"), done = o.optBoolean("done"), regular = o.optBoolean("regular", true),
            onlyPromo = o.optBoolean("onlyPromo"), target = o.optDouble("target").takeIf { !it.isNaN() },
            notified = o.optJSONArray("notified").toStringList(), lastBest = o.optDouble("lastBest").takeIf { !it.isNaN() },
            cat = o.optString("cat").ifBlank { null },
        )
    }
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("super", Context.MODE_PRIVATE)

    var items: List<MyItem>
        get() = runCatching {
            val a = JSONArray(sp.getString("items", "[]"))
            (0 until a.length()).map { MyItem.from(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) { sp.edit().putString("items", JSONArray(v.map { it.toJson() }).toString()).apply() }

    var withClub: Boolean
        get() = sp.getBoolean("withClub", false)
        set(v) { sp.edit().putBoolean("withClub", v).apply() }

    var seenMerkaza: Int
        get() = sp.getInt("seenMerkaza", 0)
        set(v) { sp.edit().putInt("seenMerkaza", v).apply() }

    fun update(id: Long, f: (MyItem) -> MyItem) { items = items.map { if (it.id == id) f(it) else it } }
    fun add(item: MyItem) { items = items + item }
    fun remove(id: Long) { items = items.filter { it.id != id } }
}

/** Вставка списка вида «[ ] Молоко / [X] Сыр» (как из Google Keep) */
fun parsePastedList(text: String, startId: Long): List<MyItem> {
    var id = startId
    return text.lines().mapNotNull { line ->
        val l = line.trim()
        if (l.isBlank()) return@mapNotNull null
        val checked = l.startsWith("[X]", true) || l.startsWith("[x]") || l.startsWith("☑") || l.startsWith("✅")
        val title = l.removePrefix("[ ]").removePrefix("[X]").removePrefix("[x]").removePrefix("☐").removePrefix("☑")
            .removePrefix("✅").removePrefix("-").removePrefix("•").trim()
        if (title.isBlank()) null else MyItem(id = id++, title = title, inList = !checked, regular = true,
            onlyPromo = title.contains("если акция", true))
    }
}

// ---------- Подсчёты для моего товара ----------

data class Offer(val store: String, val code: String, val regular: Double, val best: Double, val promo: Promo?)

/** Лучшее предложение по моему товару в каждом магазине */
fun offers(cat: Catalog, item: MyItem, withClub: Boolean): Map<String, Offer> {
    val out = mutableMapOf<String, Offer>()
    for (code in item.codes) {
        val p = cat.products[code] ?: continue
        for ((s, reg) in p.price) {
            val promo = cat.promosByCode[code].orEmpty().filter { it.store == s && (withClub || !it.club) }
                .filter { it.unitDeal != null && it.unitDeal!! < reg }.minByOrNull { it.unitDeal!! }
            val best = promo?.unitDeal ?: reg
            if (out[s] == null || best < out[s]!!.best) out[s] = Offer(s, code, reg, best, promo)
        }
    }
    return out
}

/** Все акции на привязанные товары (включая те, где цену за штуку посчитать нельзя) */
fun promosFor(cat: Catalog, item: MyItem, withClub: Boolean): List<Promo> =
    item.codes.flatMap { cat.promosByCode[it].orEmpty() }.filter { withClub || !it.club }.distinctBy { it.store + it.id }

data class Basket(val perStore: Map<String, Pair<Double, Int>>, val splitTotal: Double, val splitStores: Map<String, Int>, val unlinked: Int)

fun basket(cat: Catalog, list: List<MyItem>, withClub: Boolean): Basket {
    val active = list.filter { it.inList && !it.done }
    val per = cat.storeOrder.associateWith { 0.0 to 0 }.toMutableMap()
    var split = 0.0
    val splitStores = mutableMapOf<String, Int>()
    var unlinked = 0
    for (it in active) {
        if (it.codes.isEmpty()) { unlinked++; continue }
        val o = offers(cat, it, withClub)
        if (o.isEmpty()) { unlinked++; continue }
        cat.storeOrder.forEach { s -> o[s]?.let { off -> per[s] = (per[s]!!.first + off.best) to (per[s]!!.second + 1) } }
        val b = o.values.minBy { it.best }
        split += b.best
        splitStores[b.store] = (splitStores[b.store] ?: 0) + 1
    }
    return Basket(per, split, splitStores, unlinked)
}

/** Склеить дубли: один штрихкод (или одинаковое название без штрихкода) = один товар */
fun mergeDuplicates(list: List<MyItem>): List<MyItem> {
    val byKey = LinkedHashMap<String, MyItem>()
    val codeOwner = HashMap<String, String>()   // штрихкод -> ключ товара, который его уже содержит
    for (it in list) {
        val key = it.codes.firstNotNullOfOrNull { c -> codeOwner[c] }
            ?: if (it.codes.isNotEmpty()) "c:" + it.codes.first() else "t:" + it.title.trim().lowercase()
        val old = byKey[key]
        val merged = if (old == null) it else old.copy(
            codes = (old.codes + it.codes).distinct(),
            inList = old.inList || it.inList,
            done = old.done && it.done,
            regular = old.regular || it.regular,
            onlyPromo = old.onlyPromo || it.onlyPromo,
            target = listOfNotNull(old.target, it.target).minOrNull(),
            cat = old.cat ?: it.cat,
            notified = (old.notified + it.notified).distinct(),
        )
        byKey[key] = merged
        merged.codes.forEach { c -> codeOwner[c] = key }
    }
    return byKey.values.toList()
}


/** Честное сравнение магазинов: только по товарам, цена которых известна хотя бы в двух магазинах */
data class StoreCompare(
    val common: Int,                                  // сколько товаров сравниваем
    val perStore: Map<String, Pair<Double, Int>>,     // магазин -> (сумма, сколько из common есть)
    val best: String?,                                // где дешевле
    val bestSave: Double,                             // насколько дешевле самого дорогого (по общим товарам)
    val worst: String?,
    val onlyIn: Map<String, Int>,                     // товары, которые есть только в одном магазине
    val unknown: Int,                                 // без привязки / нет нигде
)

fun compareStores(cat: Catalog, list: List<MyItem>, withClub: Boolean): StoreCompare {
    val active = list.filter { it.inList && !it.done }
    val offersBy = active.associateWith { offers(cat, it, withClub) }
    val common = offersBy.filter { it.value.size >= 2 }
    val onlyIn = offersBy.values.filter { it.size == 1 }.groupingBy { it.keys.first() }.eachCount()
    val unknown = offersBy.values.count { it.isEmpty() }
    val stores = common.values.flatMap { it.keys }.toSet()
    val per = stores.associateWith { s ->
        val got = common.values.mapNotNull { it[s] }
        got.sumOf { it.best } to got.size
    }
    // лучший: среди магазинов, где есть все общие товары, — самый дешёвый;
    // если таких нет — по средней «переплате» относительно самой низкой цены каждого товара
    val n = common.size
    val full = per.filter { it.value.second == n && n > 0 }
    val best: String?; val worst: String?; val save: Double
    if (full.size >= 2) {
        best = full.minBy { it.value.first }.key; worst = full.maxBy { it.value.first }.key
        save = full[worst]!!.first - full[best]!!.first
    } else {
        val ratio = stores.associateWith { s ->
            val r = common.values.mapNotNull { o -> o[s]?.let { it.best / o.values.minOf { x -> x.best } } }
            if (r.size * 2 >= n) r.average() else Double.MAX_VALUE
        }.filterValues { it < Double.MAX_VALUE }
        best = ratio.minByOrNull { it.value }?.key; worst = ratio.maxByOrNull { it.value }?.key
        save = 0.0
    }
    return StoreCompare(n, per, best, save, worst, onlyIn, unknown)
}
