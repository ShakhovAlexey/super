@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.printix.supermarket

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch

// ---------- Оформление ----------
val Ink = Color(0xFF14161B)
val Muted = Color(0xFF5B6170)
val Ground = Color(0xFFF3F4F7)
val CardBg = Color.White
val Sale = Color(0xFFC2410C)
val Good = Color(0xFF15803D)
val Club = Color(0xFF6D28D9)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        CheckWorker.schedule(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Good, secondary = Sale, background = Ground, surface = CardBg)) {
                App()
            }
        }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf<Catalog?>(null) }
    var items by remember { mutableStateOf(prefs.items) }
    var loading by remember { mutableStateOf(false) }
    var withClub by remember { mutableStateOf(prefs.withClub) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openCode by remember { mutableStateOf<String?>(null) }
    var editId by remember { mutableStateOf<Long?>(null) }
    var linkFor by remember { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    fun save(new: List<MyItem>) { prefs.items = new; items = new }
    fun upd(id: Long, f: (MyItem) -> MyItem) = save(items.map { if (it.id == id) f(it) else it })
    fun nextId() = (items.maxOfOrNull { it.id } ?: 0L) + 1
    fun refresh() = scope.launch {
        loading = true
        val ok = Repo.refresh(ctx)
        cat = Repo.catalog(ctx)
        loading = false
        if (!ok) Toast.makeText(ctx, "Не удалось обновить — нет интернета?", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(Unit) {
        cat = Repo.catalog(ctx)
        refresh()
    }

    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val code = r.contents?.trim()?.trimStart('0') ?: return@rememberLauncherForActivityResult
        if (cat?.products?.containsKey(code) == true) openCode = code
        else Toast.makeText(ctx, "Товар $code не найден в этих магазинах", Toast.LENGTH_LONG).show()
    }
    fun startScan() = scan.launch(ScanOptions().setPrompt("Наведи на штрихкод").setBeepEnabled(false).setOrientationLocked(false))

    Scaffold(
        containerColor = Ground,
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                listOf(
                    Triple("Список", Icons.Filled.ShoppingCart, 0),
                    Triple("Мои товары", Icons.Filled.Checklist, 1),
                    Triple("Акции", Icons.Filled.LocalOffer, 2),
                    Triple("Поиск", Icons.Filled.Search, 3),
                ).forEach { (label, icon, i) ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i },
                        icon = { Icon(icon, null) }, label = { Text(label, fontSize = 11.sp) })
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            val c = cat
            if (c == null) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (loading) { CircularProgressIndicator(); Spacer(Modifier.height(12.dp)); Text("Скачиваю цены…", color = Muted) }
                    else { Text("Нет данных", color = Muted); TextButton(onClick = { refresh() }) { Text("Обновить") } }
                }
            } else when (tab) {
                0 -> ListScreen(c, items, withClub, loading, onRefresh = { refresh() },
                    onAdd = { t -> save(items + MyItem(nextId(), t, inList = true)) },
                    onToggleDone = { id -> upd(id) { it.copy(done = !it.done) } },
                    onClearDone = { save(items.map { if (it.done) it.copy(done = false, inList = false) else it }) },
                    onEdit = { editId = it })
                1 -> MyItemsScreen(c, items, withClub,
                    onToggleList = { id -> upd(id) { it.copy(inList = !it.inList, done = false) } },
                    onPaste = { text -> save(items + parsePastedList(text, nextId())) },
                    onEdit = { editId = it })
                2 -> PromosScreen(c, items, withClub, onClub = { withClub = it; prefs.withClub = it }, onOpen = { openCode = it })
                3 -> SearchScreen(c, query, onQuery = { query = it }, linkingTitle = items.firstOrNull { it.id == linkFor }?.title,
                    onScan = { startScan() }, onCancelLink = { linkFor = null },
                    onPick = { code ->
                        val lf = linkFor
                        if (lf != null) {
                            upd(lf) { it.copy(codes = (it.codes + code).distinct()) }
                            Toast.makeText(ctx, "Привязано. Можно выбрать ещё — тогда будет «любой, самый дешёвый»", Toast.LENGTH_SHORT).show()
                        } else openCode = code
                    })
            }
        }
    }

    // Карточка товара
    openCode?.let { code ->
        val c = cat ?: return@let
        ProductDialog(c, code, withClub, linkingTitle = items.firstOrNull { it.id == linkFor }?.title,
            onClose = { openCode = null },
            onAddMine = { p -> save(items + MyItem(nextId(), p.name, codes = listOf(p.code), inList = true)); openCode = null
                Toast.makeText(ctx, "Добавлено в список", Toast.LENGTH_SHORT).show() },
            onLink = { p -> linkFor?.let { lf -> upd(lf) { it.copy(codes = (it.codes + p.code).distinct()) } }; openCode = null },
            onOpen = { openCode = it })
    }

    // Редактирование моего товара
    editId?.let { id ->
        val item = items.firstOrNull { it.id == id } ?: run { editId = null; return@let }
        val c = cat ?: return@let
        ItemDialog(c, item, withClub, onClose = { editId = null }, onSave = { upd(id) { _ -> it } },
            onDelete = { save(items.filter { it.id != id }); editId = null },
            onFind = { linkFor = id; query = item.title; tab = 3; editId = null },
            onOpen = { openCode = it })
    }
}

// ---------- Общие куски ----------

@Composable
fun CardBox(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(CardBg).let { if (onClick != null) it.clickable { onClick() } else it }.padding(12.dp),
        content = content,
    )
}

@Composable
fun Badge(text: String, color: Color) {
    Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color).padding(horizontal = 6.dp, vertical = 2.dp))
}

@Composable
fun Header(title: String, sub: String? = null, action: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
            if (sub != null) Text(sub, fontSize = 12.sp, color = Muted)
        }
        action()
    }
}

fun builtRu(b: String) = if (b.length >= 16) "обновлено ${b.substring(8, 10)}.${b.substring(5, 7)} в ${b.substring(11, 16)}" else b

// ---------- Экран «Список» ----------

@Composable
fun ListScreen(
    cat: Catalog, items: List<MyItem>, withClub: Boolean, loading: Boolean, onRefresh: () -> Unit,
    onAdd: (String) -> Unit, onToggleDone: (Long) -> Unit, onClearDone: () -> Unit, onEdit: (Long) -> Unit,
) {
    val active = items.filter { it.inList && !it.done }
    val done = items.filter { it.inList && it.done }
    var newText by remember { mutableStateOf("") }
    val b = remember(cat, items, withClub) { basket(cat, items, withClub) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Список покупок", builtRu(cat.built)) {
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Обновить") }
            }
        }
        if (cat.translatedShare < 60) item {
            Text("Названия товаров ещё переводятся на русский (${cat.translatedShare}%) — пока часть на иврите.",
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        item {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newText, { newText = it }, Modifier.weight(1f), placeholder = { Text("Добавить в список…") }, singleLine = true)
                IconButton(onClick = { if (newText.isNotBlank()) { onAdd(newText.trim()); newText = "" } }) { Icon(Icons.Filled.Add, "Добавить") }
            }
        }
        if (active.isNotEmpty()) item { BasketCard(b) }
        items(active, key = { it.id }) { item -> ListRow(cat, item, withClub, onToggleDone, onEdit) }
        if (active.isEmpty()) item {
            Text("Список пуст. Добавь товар сверху или отметь нужное во вкладке «Мои товары».",
                color = Muted, modifier = Modifier.padding(16.dp))
        }
        if (done.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Куплено (${done.size})", color = Muted, modifier = Modifier.weight(1f))
                    TextButton(onClick = onClearDone) { Text("Убрать купленное") }
                }
            }
            items(done, key = { it.id }) { item -> ListRow(cat, item, withClub, onToggleDone, onEdit) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun BasketCard(b: Basket) {
    CardBox {
        Text("Сколько выйдет корзина", fontWeight = FontWeight.SemiBold, color = Ink)
        val counted = b.perStore.values.maxOfOrNull { it.second } ?: 0
        Stores.order.forEach { s ->
            val (sum, n) = b.perStore[s] ?: (0.0 to 0)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Text(Stores.name(s), Modifier.weight(1f), color = Ink)
                Text(if (n == 0) "—" else "${fmt(Math.round(sum * 100) / 100.0)} ₪" + if (n < counted) "  (есть $n из $counted)" else "",
                    color = if (n == counted && n > 0 && sum == b.perStore.values.filter { it.second == counted }.minOf { it.first }) Good else Ink)
            }
        }
        if (b.splitStores.size > 1) {
            HorizontalDivider(Modifier.padding(vertical = 6.dp))
            Text("Если брать каждое там, где дешевле: ${fmt(Math.round(b.splitTotal * 100) / 100.0)} ₪ — " +
                b.splitStores.entries.joinToString { "${Stores.name(it.key)} ${it.value}" }, fontSize = 13.sp, color = Muted)
        }
        if (b.unlinked > 0) Text("Не привязано к товару в магазине: ${b.unlinked} — нажми на строку → «Найти товар»",
            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun ListRow(cat: Catalog, item: MyItem, withClub: Boolean, onToggleDone: (Long) -> Unit, onEdit: (Long) -> Unit) {
    val off = remember(cat, item, withClub) { offers(cat, item, withClub) }
    val best = off.values.minByOrNull { it.best }
    val promos = remember(cat, item, withClub) { promosFor(cat, item, withClub) }
    CardBox(onClick = { onEdit(item.id) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(item.done, { onToggleDone(item.id) })
            Column(Modifier.weight(1f)) {
                Text(item.title, fontWeight = FontWeight.Medium, color = if (item.done) Muted else Ink,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null)
                when {
                    item.codes.isEmpty() -> Text("не привязан к товару — нажми, чтобы найти", fontSize = 12.sp, color = Muted)
                    best == null -> Text("нет в этих магазинах", fontSize = 12.sp, color = Muted)
                    else -> Text("${fmt(best.best)} ₪ · ${Stores.name(best.store)}" +
                        (if (off.size > 1) "  (дороже: " + off.values.filter { it != best }.sortedBy { it.best }
                            .joinToString { "${Stores.name(it.store)} ${fmt(it.best)}" } + ")" else ""),
                        fontSize = 12.sp, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (promos.isNotEmpty()) Badge("акция", Sale)
            else if (item.onlyPromo) Badge("ждём акцию", Muted)
        }
    }
}

// ---------- Экран «Мои товары» (постоянный список) ----------

@Composable
fun MyItemsScreen(cat: Catalog, items: List<MyItem>, withClub: Boolean, onToggleList: (Long) -> Unit, onPaste: (String) -> Unit, onEdit: (Long) -> Unit) {
    var paste by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val regular = items.filter { it.regular && (filter.isBlank() || it.title.contains(filter, true)) }
        .sortedWith(compareBy<MyItem> { promosFor(cat, it, withClub).isEmpty() }.thenBy { it.title.lowercase() })
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Мои товары", "что беру регулярно · ${items.count { it.regular }} шт.") {
                TextButton(onClick = { paste = true }) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(4.dp)); Text("Вставить список") }
            }
        }
        item {
            Text("Отметь галочкой, что нужно купить, — товар попадёт в «Список». Сверху — то, на что сейчас есть акция.",
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text("Найти в моих товарах") }, singleLine = true)
        }
        items(regular, key = { it.id }) { item ->
            val promos = remember(cat, item, withClub) { promosFor(cat, item, withClub) }
            val best = remember(cat, item, withClub) { offers(cat, item, withClub).values.minByOrNull { it.best } }
            CardBox(onClick = { onEdit(item.id) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(item.inList && !item.done, { onToggleList(item.id) })
                    Column(Modifier.weight(1f)) {
                        Text(item.title, color = Ink, fontWeight = FontWeight.Medium)
                        val sub = when {
                            item.codes.isEmpty() -> "не привязан"
                            best == null -> "нет в магазинах"
                            else -> "${fmt(best.best)} ₪ · ${Stores.name(best.store)}"
                        }
                        Text(sub + (promos.firstOrNull()?.let { " · " + it.text } ?: ""), fontSize = 12.sp, color = Muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (promos.isNotEmpty()) Badge("акция", Sale)
                    if (item.target != null) { Spacer(Modifier.width(4.dp)); Badge("≤${fmt(item.target)}", Good) }
                }
            }
        }
        if (regular.isEmpty()) item {
            Text("Пока пусто. Нажми «Вставить список» и вставь свой список из заметок — строки с [ ] попадут в «Список», с [X] — только в «Мои товары».",
                color = Muted, modifier = Modifier.padding(16.dp))
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    if (paste) {
        var text by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { paste = false },
            title = { Text("Вставить список") },
            text = {
                OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 400.dp),
                    placeholder = { Text("[ ] Молоко\n[ ] Яйца\n[X] Сыр") })
            },
            confirmButton = { TextButton(onClick = { onPaste(text); paste = false }) { Text("Добавить") } },
            dismissButton = { TextButton(onClick = { paste = false }) { Text("Отмена") } })
    }
}

// ---------- Экран «Акции» ----------

@Composable
fun PromosScreen(cat: Catalog, items: List<MyItem>, withClub: Boolean, onClub: (Boolean) -> Unit, onOpen: (String) -> Unit) {
    var store by rememberSaveable { mutableStateOf("all") }
    var mine by rememberSaveable { mutableStateOf(false) }
    var q by rememberSaveable { mutableStateOf("") }
    val myCodes = remember(items) { items.flatMap { it.codes }.toSet() }
    val list = remember(cat, store, mine, q, withClub, myCodes) {
        if (store == "M") emptyList() else cat.promos.asSequence()
            .filter { store == "all" || it.store == store }
            .filter { withClub || !it.club }
            .filter { !mine || it.items.any { c -> c in myCodes } }
            .filter { q.isBlank() || it.text.contains(q, true) || it.he.contains(q) ||
                it.items.any { c -> cat.products[c]?.name?.contains(q, true) == true } }
            .sortedWith(compareBy<Promo> { p -> !p.items.any { it in myCodes } }.thenBy { it.to ?: "9999" })
            .take(400).toList()
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Header("Акции", "${cat.promos.size} действующих · ${builtRu(cat.built)}") }
        item {
            FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf("all" to "Все") + (Stores.order + "M").map { it to Stores.name(it) }).forEach { (k, n) ->
                    FilterChip(selected = store == k, onClick = { store = k }, label = { Text(n) })
                }
                FilterChip(selected = mine, onClick = { mine = !mine }, label = { Text("Только мои") })
            }
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Клубные акции (нужна карта клуба)", Modifier.weight(1f), fontSize = 13.sp, color = Muted)
                Switch(withClub, onClub)
            }
            OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text("Поиск по акциям") }, singleLine = true)
        }
        if (store == "M") {
            item {
                Text("Merkaza не публикует файлы цен, поэтому здесь акции из её Telegram-канала.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(16.dp))
            }
            val deals = cat.merkaza.filter { q.isBlank() || it.ru.contains(q, true) }
            items(deals) { d ->
                CardBox {
                    Text(d.ru, color = Ink, fontWeight = FontWeight.Medium)
                    Row {
                        Text(d.price, color = Sale, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text(d.until?.takeIf { it.length >= 10 }?.let { "до ${it.substring(8, 10)}.${it.substring(5, 7)}" } ?: "", color = Muted, fontSize = 12.sp)
                    }
                }
            }
            if (deals.isEmpty()) item {
                Text("Пока нет разобранных акций Merkaza (нужен ключ Claude API в сборщике).", color = Muted, modifier = Modifier.padding(16.dp))
            }
        } else {
            items(list, key = { it.store + it.id }) { p ->
                val first = p.items.firstOrNull { cat.products.containsKey(it) }
                val isMine = p.items.any { it in myCodes }
                CardBox(onClick = first?.let { c -> { onOpen(c) } }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Stores.name(p.store), fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
                        if (isMine) { Badge("мой товар", Good); Spacer(Modifier.width(4.dp)) }
                        if (p.club) Badge("клуб", Club)
                    }
                    Text(p.text, color = Ink, fontWeight = FontWeight.Medium)
                    if (p.ru != null) Text(p.he, fontSize = 11.sp, color = Muted)
                    Row(Modifier.padding(top = 2.dp)) {
                        val reg = first?.let { cat.products[it]?.price?.get(p.store) }
                        Text(buildString {
                            p.unitDeal?.let { append("${fmt(Math.round(it * 100) / 100.0)} ₪/шт") }
                            if (reg != null && p.unitDeal != null && reg > p.unitDeal!!) append("  вместо ${fmt(reg)} ₪")
                            if (p.allCount > 1) append("  · товаров: ${p.allCount}")
                        }, color = Sale, fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(p.untilRu, color = Muted, fontSize = 12.sp)
                    }
                }
            }
            if (list.isEmpty()) item { Text("Ничего не найдено", color = Muted, modifier = Modifier.padding(16.dp)) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------- Экран «Поиск» ----------

@Composable
fun SearchScreen(cat: Catalog, query: String, onQuery: (String) -> Unit, linkingTitle: String?, onScan: () -> Unit, onCancelLink: () -> Unit, onPick: (String) -> Unit) {
    val results = remember(cat, query) { cat.search(query) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Поиск", "${cat.products.size} товаров в 3 магазинах") {
                IconButton(onClick = onScan) { Icon(Icons.Filled.QrCodeScanner, "Сканер штрихкода") }
            }
        }
        if (linkingTitle != null) item {
            Row(Modifier.fillMaxWidth().background(Color(0xFFE8F5EC)).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Выбери товар для «$linkingTitle». Можно несколько.", Modifier.weight(1f), fontSize = 13.sp, color = Ink)
                TextButton(onClick = onCancelLink) { Text("Готово") }
            }
        }
        item {
            OutlinedTextField(query, onQuery, Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                placeholder = { Text("Название по-русски или на иврите, штрихкод") },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, null) } })
            if (query.length >= 2 && results.isEmpty())
                Text("Ничего не нашлось. Попробуй короче (одно слово) или на иврите. Пока названия переводятся, по-русски находится не всё.",
                    color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp))
        }
        items(results, key = { it.code }) { p ->
            val promo = cat.promosByCode[p.code].orEmpty().isNotEmpty()
            val bestStore = Stores.order.mapNotNull { s -> cat.bestIn(p.code, s)?.let { s to it } }.minByOrNull { it.second }
            CardBox(onClick = { onPick(p.code) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = Ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (p.hasRu) Text(p.he, fontSize = 11.sp, color = Muted, maxLines = 1)
                        Text(Stores.order.filter { it in p.price }.joinToString("  ") { "${Stores.name(it)} ${fmt(p.price[it]!!)}" },
                            fontSize = 12.sp, color = Muted)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        bestStore?.let { Text("${fmt(Math.round(it.second * 100) / 100.0)} ₪", fontWeight = FontWeight.Bold, color = Ink) }
                        if (promo) Badge("акция", Sale)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

// ---------- Карточка товара ----------

@Composable
fun ProductDialog(cat: Catalog, code: String, withClub: Boolean, linkingTitle: String?, onClose: () -> Unit,
                  onAddMine: (Product) -> Unit, onLink: (Product) -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val p = cat.products[code] ?: run { onClose(); return }
    var hist by remember(code) { mutableStateOf<Map<String, List<Pair<String, Double>>>>(emptyMap()) }
    LaunchedEffect(code) { hist = Repo.history(ctx, code) }
    val similar = remember(cat, code) { cat.cheaperSimilar(p) }
    val promos = cat.promosByCode[code].orEmpty()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ground) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth().background(Color.White).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Закрыть") }
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Ink)
                        Text(p.he + (if (p.maker.isNotBlank()) " · ${p.maker}" else ""), fontSize = 12.sp, color = Muted)
                    }
                }
                CardBox {
                    Text("Цены", fontWeight = FontWeight.SemiBold, color = Ink)
                    val min = Stores.order.mapNotNull { cat.bestIn(code, it, withClub) }.minOrNull()
                    Stores.order.forEach { s ->
                        val reg = p.price[s]
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(Stores.full[s] ?: s, Modifier.weight(1f), fontSize = 14.sp, color = Ink)
                            if (reg == null) Text("нет", color = Muted)
                            else Column(horizontalAlignment = Alignment.End) {
                                val best = cat.bestIn(code, s, withClub)
                                Text("${fmt(Math.round(best!! * 100) / 100.0)} ₪", fontWeight = FontWeight.Bold,
                                    color = if (best == min) Good else Ink)
                                if (best < reg) Text("обычно ${fmt(reg)} ₪", fontSize = 11.sp, color = Muted, textDecoration = TextDecoration.LineThrough)
                                p.unitPrice[s]?.let { Text("${fmt(it)} ₪ ${p.uomRu}", fontSize = 11.sp, color = Muted) }
                            }
                        }
                    }
                }
                if (promos.isNotEmpty()) CardBox {
                    Text("Акции", fontWeight = FontWeight.SemiBold, color = Ink)
                    promos.forEach { pr ->
                        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(Stores.name(pr.store), Modifier.width(80.dp), fontSize = 12.sp, color = Muted)
                            Text(pr.text + " " + pr.untilRu, Modifier.weight(1f), fontSize = 13.sp, color = Sale)
                            if (pr.club) Badge("клуб", Club)
                        }
                    }
                }
                if (hist.values.any { it.size > 1 }) CardBox {
                    Text("История цены", fontWeight = FontWeight.SemiBold, color = Ink)
                    hist.filter { it.value.size > 1 }.forEach { (s, pts) ->
                        Text("${Stores.name(s)}: " + pts.takeLast(6).joinToString(" → ") { "${fmt(it.second)} (${it.first.substring(8, 10)}.${it.first.substring(5, 7)})" },
                            fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                    }
                } else CardBox {
                    Text("История цены", fontWeight = FontWeight.SemiBold, color = Ink)
                    Text("Пока цена не менялась с начала наблюдений (с 05.12.2026).", fontSize = 12.sp, color = Muted)
                }
                if (similar.isNotEmpty()) CardBox {
                    Text("Похожие подешевле (${p.uomRu})", fontWeight = FontWeight.SemiBold, color = Ink)
                    similar.forEach { (o, up) ->
                        Row(Modifier.fillMaxWidth().clickable { onOpen(o.code) }.padding(top = 6.dp)) {
                            Text(o.name, Modifier.weight(1f), fontSize = 13.sp, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${fmt(up)} ₪", fontSize = 13.sp, color = Good)
                        }
                    }
                }
                Column(Modifier.padding(12.dp)) {
                    if (linkingTitle != null) Button(onClick = { onLink(p) }, Modifier.fillMaxWidth()) { Text("Привязать к «$linkingTitle»") }
                    else Button(onClick = { onAddMine(p) }, Modifier.fillMaxWidth()) { Text("Добавить в список и мои товары") }
                    Text("Штрихкод: $code", fontSize = 11.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

// ---------- Настройка моего товара ----------

@Composable
fun ItemDialog(cat: Catalog, item: MyItem, withClub: Boolean, onClose: () -> Unit, onSave: (MyItem) -> Unit,
               onDelete: () -> Unit, onFind: () -> Unit, onOpen: (String) -> Unit) {
    var title by remember(item.id) { mutableStateOf(item.title) }
    var target by remember(item.id) { mutableStateOf(item.target?.let { fmt(it) } ?: "") }
    var onlyPromo by remember(item.id) { mutableStateOf(item.onlyPromo) }
    var regular by remember(item.id) { mutableStateOf(item.regular) }
    var codes by remember(item.id) { mutableStateOf(item.codes) }
    fun result() = item.copy(title = title.trim().ifBlank { item.title }, target = target.replace(',', '.').toDoubleOrNull(),
        onlyPromo = onlyPromo, regular = regular, codes = codes)
    Dialog(onDismissRequest = { onSave(result()); onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f), shape = RoundedCornerShape(18.dp), color = Color.White) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
                Text("Товар в магазинах", fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.padding(top = 12.dp))
                if (codes.isEmpty()) Text("Не привязан. Без привязки нельзя сравнить цены и прислать акцию.", fontSize = 12.sp, color = Muted)
                codes.forEach { c ->
                    val p = cat.products[c]
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p?.name ?: "штрихкод $c", Modifier.weight(1f).clickable { onOpen(c) }, fontSize = 13.sp, color = Ink, maxLines = 2)
                        IconButton(onClick = { codes = codes - c }) { Icon(Icons.Filled.Delete, "Отвязать", tint = Muted) }
                    }
                }
                if (codes.size > 1) Text("Несколько товаров = «любой, самый дешёвый»", fontSize = 11.sp, color = Muted)
                OutlinedButton(onClick = { onSave(result()); onFind() }, Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Icon(Icons.Filled.Search, null); Spacer(Modifier.width(6.dp)); Text("Найти товар в магазинах")
                }
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Брать только по акции", Modifier.weight(1f), color = Ink); Switch(onlyPromo, { onlyPromo = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("В «Мои товары» (покупаю регулярно)", Modifier.weight(1f), color = Ink); Switch(regular, { regular = it })
                }
                OutlinedTextField(target, { target = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Сообщить, если цена ≤ (₪)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                val off = offers(cat, item.copy(codes = codes), withClub)
                if (off.isNotEmpty()) {
                    Text("Сейчас: " + off.values.sortedBy { it.best }.joinToString { "${Stores.name(it.store)} ${fmt(Math.round(it.best * 100) / 100.0)} ₪" },
                        fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 8.dp))
                }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    TextButton(onClick = onDelete) { Text("Удалить", color = Sale) }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { onSave(result()); onClose() }) { Text("Готово") }
                }
            }
        }
    }
}
