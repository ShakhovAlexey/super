@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.printix.supermarket

import android.Manifest
import kotlinx.coroutines.delay
import kotlin.coroutines.resume
import android.os.Build
import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.ui.viewinterop.AndroidView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.clipToBounds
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
    companion object {
        val sharedUrl = mutableStateOf<String?>(null)
        val readSms = mutableStateOf(false)
    }

    private fun readShare(i: Intent?) = Share.read(i)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readShare(intent)
        if (intent.getBooleanExtra(SmsReceiver.EXTRA_READ, false)) readSms.value = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        readShare(intent)
        if (intent?.getBooleanExtra(SmsReceiver.EXTRA_READ, false) == true) readSms.value = true
        if (Build.VERSION.SDK_INT >= 33) {
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        CheckWorker.schedule(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = Good, secondary = Sale, background = Ground, surface = CardBg)) {
                Box(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scope = rememberCoroutineScope()
    val rs = remember { ReceiptStore(ctx) }
    var error by remember { mutableStateOf<String?>(null) }
    var receipts by remember { mutableStateOf(rs.receipts) }
    var baseCat by remember { mutableStateOf<Catalog?>(null) }
    val cat = remember(baseCat, receipts) { baseCat?.withSeen(rs.seen()) }
    var items by remember { mutableStateOf(prefs.items) }
    var loading by remember { mutableStateOf(false) }
    var withClub by remember { mutableStateOf(prefs.withClub) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openCode by remember { mutableStateOf<String?>(null) }
    var editId by remember { mutableStateOf<Long?>(null) }
    var linkFor by remember { mutableStateOf<Long?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    var classifying by remember { mutableStateOf(false) }
    fun save(new: List<MyItem>) { val clean = mergeDuplicates(new); prefs.items = clean; items = clean }
    // при запуске склеиваем дубли, если они уже есть
    LaunchedEffect(Unit) { if (mergeDuplicates(items).size != items.size) save(items) }
    fun classify(all: Boolean = false) = scope.launch {
        val key = ReceiptStore(ctx).apiKey
        if (key.isBlank() || classifying) return@launch
        val todo = items.filter { all || it.cat == null }
        if (todo.isEmpty()) return@launch
        classifying = true
        try {
            val c = baseCat
            val got = Categories.classify(key, todo.associate { it.id to (it.title + (it.codes.firstNotNullOfOrNull { cd -> c?.products?.get(cd)?.he }?.let { h -> " ($h)" } ?: "")) })
            save(items.map { got[it.id]?.let { k -> it.copy(cat = k) } ?: it })
        } catch (e: Exception) {
            Toast.makeText(ctx, "Не удалось разложить по категориям: ${e.message}", Toast.LENGTH_LONG).show()
        } finally { classifying = false }
    }
    LaunchedEffect(items.count { it.cat == null }) { if (items.any { it.cat == null }) classify() }
    fun upd(id: Long, f: (MyItem) -> MyItem) = save(items.map { if (it.id == id) f(it) else it })
    fun nextId() = (items.maxOfOrNull { it.id } ?: 0L) + 1
    fun refresh() = scope.launch {
        loading = true
        val ok = Repo.refresh(ctx)
        baseCat = Repo.catalog(ctx)
        loading = false
        if (!ok) Toast.makeText(ctx, "Не удалось обновить — нет интернета?", Toast.LENGTH_SHORT).show()
    }

    LaunchedEffect(Unit) {
        baseCat = Repo.catalog(ctx)
        refresh()
    }

    // ---- обновление приложения ----
    var newBuild by remember { mutableStateOf<Long?>(null) }
    var updProgress by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        val latest = Updater.latestBuild()
        if (latest != null && latest > Updater.currentBuild(ctx)) newBuild = latest
    }
    fun doUpdate() = scope.launch {
        if (!Updater.canInstall(ctx)) {
            Toast.makeText(ctx, "Разреши «Супер» устанавливать приложения и нажми «Обновить» ещё раз", Toast.LENGTH_LONG).show()
            Updater.askInstallPermission(ctx); return@launch
        }
        updProgress = 0
        try {
            val f = Updater.download(ctx) { updProgress = it }
            Updater.install(ctx, f)
        } catch (e: Exception) {
            error = "Не удалось скачать обновление: ${e.message}"
        } finally { updProgress = null }
    }

    // ---- чеки ----
    /** Сохранить чек и добавить в «Мои товары» то, чего там ещё нет. Возвращает, сколько добавлено. */
    fun addReceipt(r: Receipt, chosen: List<ReceiptLine>): Int {
        val c = cat
        val all = rs.receipts + r
        rs.receipts = all; receipts = all
        var id = nextId()
        val have = items.flatMap { it.codes }.toSet()
        val add = chosen.filter { l -> (l.matched ?: l.code)?.let { it !in have } ?: true }.map { l ->
            val code = l.matched ?: l.code
            MyItem(id++, code?.let { c?.products?.get(it)?.ru } ?: l.ru, codes = listOfNotNull(code), regular = true)
        }
        save(items + add)
        return add.size
    }
    var reading by remember { mutableStateOf(false) }
    var newReceipt by remember { mutableStateOf<Receipt?>(null) }
    var showReceipt by remember { mutableStateOf<Receipt?>(null) }
    var photos by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var keyDialog by remember { mutableStateOf(false) }
    var webUrl by remember { mutableStateOf<String?>(null) }
    var pasteJson by remember { mutableStateOf(false) }
    fun readWith(block: suspend (String) -> org.json.JSONObject) = scope.launch {
        val key = rs.apiKey
        if (key.isBlank()) { keyDialog = true; return@launch }
        val c = cat ?: return@launch
        reading = true
        try {
            val o = block(key)
            val r = ReceiptReader.toReceipt(o, c, System.currentTimeMillis())
            if (r.lines.isEmpty()) error = "В чеке не нашлось товаров. Если это электронный чек — дождись, пока он полностью откроется, и нажми «Прочитать» ещё раз."
            else newReceipt = r
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        } finally { reading = false }
    }
    val smsQ = remember { SmsQueue(ctx) }
    var smsPending by remember { mutableStateOf(smsQ.pending) }
    var smsAuto by remember { mutableStateOf(smsQ.auto) }
    var autoLinks by remember { mutableStateOf<List<String>>(emptyList()) }
    var autoIndex by remember { mutableIntStateOf(0) }      // какую страницу открываем
    var autoAdded by remember { mutableIntStateOf(0) }
    var autoOk by remember { mutableIntStateOf(0) }
    var autoDone by remember { mutableIntStateOf(0) }        // сколько чеков обработано полностью
    val claudeSlots = remember { kotlinx.coroutines.sync.Semaphore(3) }
    fun startAuto() {
        smsPending = smsQ.pending
        if (smsPending.isEmpty() || autoLinks.isNotEmpty()) return
        if (rs.apiKey.isBlank()) { keyDialog = true; return }
        autoAdded = 0; autoOk = 0; autoDone = 0; autoIndex = 0; autoLinks = smsPending
    }
    var smsFailed by remember { mutableStateOf(smsQ.failed.size) }
    fun oneDone(link: String, ok: Boolean = true) {
        if (ok) smsQ.markDone(link) else smsQ.markFailed(link)
        smsPending = smsQ.pending; smsFailed = smsQ.failed.size
        autoDone++
        if (autoDone >= autoLinks.size && autoLinks.isNotEmpty()) {
            Toast.makeText(ctx, "Прочитано чеков: $autoOk из ${autoLinks.size}, новых товаров: $autoAdded", Toast.LENGTH_LONG).show()
            autoLinks = emptyList(); autoIndex = 0; autoDone = 0
        }
    }
    fun onAutoText(link: String, text: String?) {
        autoIndex++ // сразу открываем следующую страницу, не дожидаясь Claude
        val c = cat
        if (text == null || c == null) { oneDone(link, ok = false); return }
        scope.launch {
            claudeSlots.acquire()
            var ok = false
            try {
                var r = ReceiptReader.toReceipt(ReceiptReader.fromText(rs.apiKey, text), c, System.currentTimeMillis())
                storeFromLink(link)?.let { st -> r = r.copy(store = st, storeName = Stores.full[st] ?: r.storeName) }
                if (r.store == "?") ok = true // не наш магазин — просто пропускаем
                else if (r.lines.isNotEmpty() && rs.receipts.none { it.store == r.store && it.date == r.date && Math.abs(it.total - r.total) < 0.01 }) {
                    autoAdded += addReceipt(r, r.lines); autoOk++; ok = true
                } else ok = r.lines.isNotEmpty() // такой чек уже есть
            } catch (e: Exception) {
                if (e.message?.contains("Ключ") == true) { error = e.message; autoLinks = emptyList() }
            } finally { claudeSlots.release() }
            if (autoLinks.isNotEmpty()) oneDone(link, ok)
        }
    }
    val readSmsFlag by MainActivity.readSms
    LaunchedEffect(readSmsFlag, cat != null) {
        if (cat == null) return@LaunchedEffect
        if (readSmsFlag) { MainActivity.readSms.value = false; tab = 4 }
        if (readSmsFlag || smsQ.pending.isNotEmpty()) startAuto()
    }
    var scanDays by remember { mutableIntStateOf(60) }
    fun scanSms(days: Int) {
        val n = smsQ.add(smsQ.scanInbox(ctx, days))
        val period = when { days >= 3650 -> "за всё время"; days >= 365 -> "за год"; days >= 180 -> "за полгода"; else -> "за 2 месяца" }
        Toast.makeText(ctx, if (n > 0) "Нашёл новых чеков $period: $n — читаю" else "Новых чеков $period не нашёл", Toast.LENGTH_LONG).show()
        startAuto()
    }
    val smsPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) {
            smsQ.auto = true; smsAuto = true
            scanSms(scanDays)
        } else Toast.makeText(ctx, "Без доступа к SMS чеки придётся добавлять через «Поделиться»", Toast.LENGTH_LONG).show()
    }
    fun smsScanOrAsk(days: Int) {
        scanDays = days
        val granted = listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS)
            .all { ctx.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (granted) { smsQ.auto = true; smsAuto = true; scanSms(days) }
        else smsPerms.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
    }

    val shared by MainActivity.sharedUrl
    LaunchedEffect(shared, cat != null) {
        val url = shared ?: return@LaunchedEffect
        if (cat == null) return@LaunchedEffect
        MainActivity.sharedUrl.value = null
        tab = 4
        val link = Regex("https?://[^\\s\"'<>]+").find(url)?.value
            ?: Regex("(?:www\\.)?[a-z0-9.-]+\\.[a-z]{2,}/[^\\s\"'<>]*", RegexOption.IGNORE_CASE).find(url)?.value?.let { "https://$it" }
        if (link == null) {
            error = "В «Поделиться» не пришла ссылка. Вот что пришло:\n\n${url.take(500)}\n\nСделай скриншот этого окна и пришли Claude."
            return@LaunchedEffect
        }
        Toast.makeText(ctx, "Открываю чек…", Toast.LENGTH_SHORT).show()
        if (rs.apiKey.isBlank()) keyDialog = true
        webUrl = link
    }
    var camUri by remember { mutableStateOf<Uri?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) camUri?.let { photos = photos + it }
    }
    fun shoot() {
        val f = File(ctx.cacheDir, "receipt_${System.currentTimeMillis()}.jpg")
        val u = FileProvider.getUriForFile(ctx, "com.printix.supermarket.files", f)
        camUri = u
        takePhoto.launch(u)
    }
    val pickPhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(5)) { uris ->
        if (uris.isNotEmpty()) photos = photos + uris
    }

    BackHandler(enabled = tab == 5 && openCode == null && editId == null) { tab = if (linkFor != null) 2 else 0 }

    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val code = r.contents?.trim()?.trimStart('0') ?: return@rememberLauncherForActivityResult
        if (cat?.products?.containsKey(code) == true) openCode = code
        else Toast.makeText(ctx, "Товар $code не найден в этих магазинах", Toast.LENGTH_LONG).show()
    }
    fun startScan() = scan.launch(ScanOptions().setPrompt("Наведи на штрихкод").setBeepEnabled(false).setOrientationLocked(false))

    Scaffold(
        containerColor = Ground,
        topBar = {
            newBuild?.let { b ->
                Row(Modifier.fillMaxWidth().background(Good).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(updProgress?.let { "Скачиваю обновление… $it%" } ?: "Есть новая версия (сборка $b)",
                        Modifier.weight(1f), color = Color.White, fontWeight = FontWeight.SemiBold)
                    if (updProgress == null) TextButton(onClick = { doUpdate() }) { Text("Обновить", color = Color.White, fontWeight = FontWeight.Bold) }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                listOf(
                    Triple("Сегодня", Icons.Filled.Today, 0),
                    Triple("Список", Icons.Filled.ShoppingCart, 1),
                    Triple("Мои товары", Icons.Filled.Checklist, 2),
                    Triple("Акции", Icons.Filled.LocalOffer, 3),
                    Triple("Чеки", Icons.Filled.Receipt, 4),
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
                0 -> TodayScreen(c, items, receipts, withClub, loading, onRefresh = { refresh() }, onSearch = { tab = 5 },
                    onAddToList = { ids -> save(items.map { if (it.id in ids) it.copy(inList = true, done = false) else it })
                        Toast.makeText(ctx, "Добавлено в список: ${ids.size}", Toast.LENGTH_SHORT).show() },
                    onGoList = { tab = 1 }, onGoReceipts = { tab = 4 }, onGoPromos = { tab = 3 }, onOpen = { openCode = it })
                1 -> ListScreen(c, items, withClub, loading, onRefresh = { refresh() },
                    onAdd = { t -> save(items + MyItem(nextId(), t, inList = true)) },
                    onToggleDone = { id -> upd(id) { it.copy(done = !it.done) } },
                    onClearDone = { save(items.map { if (it.done) it.copy(done = false, inList = false) else it }) },
                    onEdit = { editId = it }, onSearch = { tab = 5 })
                2 -> MyItemsScreen(c, items, withClub,
                    onToggleList = { id -> upd(id) { it.copy(inList = !it.inList, done = false) } },
                    onPaste = { text -> save(items + parsePastedList(text, nextId())) },
                    onEdit = { editId = it },
                    onDeleteAll = { save(emptyList()); Toast.makeText(ctx, "Все товары удалены", Toast.LENGTH_SHORT).show() },
                    classifying = classifying, onReclassify = { classify(all = true) })
                3 -> PromosScreen(c, items, withClub, onClub = { withClub = it; prefs.withClub = it }, onOpen = { openCode = it })
                5 -> SearchScreen(c, query, onQuery = { query = it }, linkingTitle = items.firstOrNull { it.id == linkFor }?.title,
                    onScan = { startScan() }, onCancelLink = { linkFor = null },
                    onPick = { code ->
                        val lf = linkFor
                        if (lf != null) {
                            upd(lf) { it.copy(codes = (it.codes + code).distinct()) }
                            Toast.makeText(ctx, "Привязано. Можно выбрать ещё — тогда будет «любой, самый дешёвый»", Toast.LENGTH_SHORT).show()
                        } else openCode = code
                    })
                else -> ReceiptsScreen(c, receipts, photos, reading,
                    smsAuto = smsAuto, smsPending = smsPending.size,
                    onSmsOn = { smsScanOrAsk(60) }, onSmsScan = { smsScanOrAsk(it) },
                    onSmsOff = { smsQ.auto = false; smsAuto = false },
                    onSmsRead = { startAuto() },
                    smsFailed = smsFailed,
                    onSmsRetry = { smsQ.retryFailed(); smsFailed = 0; startAuto() },
                    onDeleteAllReceipts = {
                        rs.receipts = emptyList(); receipts = emptyList(); smsQ.reset(); smsPending = emptyList(); smsFailed = 0
                        Toast.makeText(ctx, "Чеки удалены. Теперь можно нажать «за всё время»", Toast.LENGTH_LONG).show()
                    },
                    onKey = { keyDialog = true }, onShoot = { shoot() },
                    onGallery = { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onClearPhotos = { photos = emptyList() },
                    onReadPhotos = { val ps = photos; readWith { key -> ReceiptReader.fromPhotos(ctx, key, ps) } },
                    onOpen = { showReceipt = it }, onLink = { webUrl = it }, onPasteJson = { pasteJson = true })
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

    if (reading) AlertDialog(onDismissRequest = {}, confirmButton = {},
        title = { Text("Читаю чек…") },
        text = { Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Spacer(Modifier.width(12.dp)); Text("Обычно 10–30 секунд") } })

    webUrl?.let { url ->
        WebReceiptDialog(url, onClose = { webUrl = null }, onText = { text ->
            webUrl = null
            smsQ.add(listOf(url)); smsQ.markDone(url); smsPending = smsQ.pending
            readWith { key -> ReceiptReader.fromText(key, text) }
        })
    }

    if (autoLinks.isNotEmpty()) {
        AutoReceiptRunner(autoLinks.getOrNull(autoIndex), autoDone, autoLinks.size, autoAdded,
            onText = { link, t -> onAutoText(link, t) },
            onStop = { autoLinks = emptyList(); autoIndex = 0; autoDone = 0 })
    }

    if (pasteJson) {
        var t by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { pasteJson = false },
            title = { Text("Вставить чек текстом") },
            text = {
                Column {
                    Text("Пришли фото чека Claude в чат — он даст текст, начинающийся с {\"store\". Скопируй его целиком и вставь сюда.",
                        fontSize = 13.sp, color = Muted)
                    OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp).padding(top = 8.dp),
                        placeholder = { Text("{\"store\": …}") })
                }
            },
            confirmButton = { TextButton(onClick = {
                val c = cat
                try {
                    val js = t.substring(t.indexOf('{'), t.lastIndexOf('}') + 1)
                    newReceipt = ReceiptReader.toReceipt(org.json.JSONObject(js), c ?: return@TextButton, System.currentTimeMillis())
                    pasteJson = false
                } catch (e: Exception) { error = "Не получилось разобрать текст. Скопируй его целиком, от { до }." }
            }) { Text("Добавить") } },
            dismissButton = { TextButton(onClick = { pasteJson = false }) { Text("Отмена") } })
    }

    error?.let { msg ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text("Не получилось прочитать чек") },
            text = { Text(msg) }, confirmButton = { TextButton(onClick = { error = null }) { Text("Понятно") } })
    }

    if (keyDialog) {
        var k by remember { mutableStateOf(rs.apiKey) }
        AlertDialog(onDismissRequest = { keyDialog = false },
            title = { Text("Ключ Claude API") },
            text = {
                Column {
                    Text("Нужен, чтобы читать чеки. Тот же ключ, что в переводчике (начинается с sk-ant-). Хранится только на телефоне.",
                        fontSize = 13.sp, color = Muted)
                    OutlinedTextField(k, { k = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, placeholder = { Text("sk-ant-…") })
                }
            },
            confirmButton = { TextButton(onClick = { rs.apiKey = k; keyDialog = false }) { Text("Сохранить") } },
            dismissButton = { TextButton(onClick = { keyDialog = false }) { Text("Отмена") } })
    }

    newReceipt?.let { r ->
        val c = cat ?: return@let
        ReceiptDialog(c, r, isNew = true, existingCodes = items.flatMap { it.codes }.toSet(),
            onClose = { newReceipt = null },
            onSave = { chosen ->
                val n = addReceipt(r, chosen)
                photos = emptyList(); newReceipt = null
                Toast.makeText(ctx, "Чек сохранён, в «Мои товары» добавлено: $n", Toast.LENGTH_LONG).show()
            })
    }
    showReceipt?.let { r ->
        val c = cat ?: return@let
        ReceiptDialog(c, r, isNew = false, existingCodes = items.flatMap { it.codes }.toSet(),
            onClose = { showReceipt = null },
            onSave = { chosen ->
                var id = nextId()
                val have = items.flatMap { it.codes }.toSet()
                val add = chosen.filter { l -> (l.matched ?: l.code)?.let { it !in have } ?: true }.map { l ->
                    val code = l.matched ?: l.code
                    MyItem(id++, code?.let { c.products[it]?.ru } ?: l.ru, codes = listOfNotNull(code), regular = true)
                }
                save(items + add); showReceipt = null
                Toast.makeText(ctx, "Добавлено в «Мои товары»: ${add.size}", Toast.LENGTH_SHORT).show()
            },
            onDelete = { val all = rs.receipts.filter { it.id != r.id }; rs.receipts = all; receipts = all; showReceipt = null },
            onOpen = { openCode = it })
    }

    // Редактирование моего товара
    editId?.let { id ->
        val item = items.firstOrNull { it.id == id } ?: run { editId = null; return@let }
        val c = cat ?: return@let
        ItemDialog(c, item, withClub, onClose = { editId = null }, onSave = { upd(id) { _ -> it } },
            onDelete = { save(items.filter { it.id != id }); editId = null },
            onFind = { linkFor = id; query = item.title; tab = 5; editId = null },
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
    onSearch: () -> Unit = {},
) {
    val active = items.filter { it.inList && !it.done }
    val done = items.filter { it.inList && it.done }
    var newText by remember { mutableStateOf("") }
    val b = remember(cat, items, withClub) { basket(cat, items, withClub) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Список покупок", builtRu(cat.built)) {
                IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Поиск") }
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
        b.perStore.keys.forEach { s ->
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
fun MyItemsScreen(cat: Catalog, items: List<MyItem>, withClub: Boolean, onToggleList: (Long) -> Unit, onPaste: (String) -> Unit, onEdit: (Long) -> Unit,
                  onDeleteAll: () -> Unit, classifying: Boolean, onReclassify: () -> Unit) {
    var collapsed by rememberSaveable { mutableStateOf(listOf<String>()) }
    var paste by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val regular = items.filter { it.regular && (filter.isBlank() || it.title.contains(filter, true)) }
        .sortedWith(compareBy<MyItem> { promosFor(cat, it, withClub).isEmpty() }.thenBy { it.title.lowercase() })
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Мои товары", "что беру регулярно · ${items.count { it.regular }} шт.") {
                if (classifying) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onReclassify) { Icon(Icons.Filled.Category, "Разложить по категориям заново") }
                IconButton(onClick = { paste = true }) { Icon(Icons.Filled.ContentPaste, "Вставить список") }
                if (items.isNotEmpty()) IconButton(onClick = { askDelete = true }) { Icon(Icons.Filled.DeleteSweep, "Удалить все") }
            }
        }
        item {
            Text("Отметь галочкой, что нужно купить, — товар попадёт в «Список». Нажми на категорию, чтобы свернуть её. Категорию товара можно поменять в его карточке.",
                fontSize = 12.sp, color = Muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                placeholder = { Text("Найти в моих товарах") }, singleLine = true)
        }
        val groups = regular.groupBy { it.cat ?: Categories.NONE }
        val order = Categories.all + Categories.NONE
        order.filter { it in groups }.forEach { g ->
            val list = groups[g]!!
            val open = filter.isNotBlank() || g !in collapsed
            item(key = "h:$g") {
                Row(Modifier.fillMaxWidth().clickable { collapsed = if (g in collapsed) collapsed - g else collapsed + g }
                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text((Categories.icon[g] ?: "•") + "  " + g, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = Ink, fontSize = 15.sp)
                    val promoN = list.count { promosFor(cat, it, withClub).isNotEmpty() }
                    if (promoN > 0) { Badge("акций $promoN", Sale); Spacer(Modifier.width(6.dp)) }
                    Text("${list.size}", color = Muted, fontSize = 13.sp)
                    Icon(if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null, tint = Muted)
                }
            }
            if (open) items(list, key = { it.id }) { item ->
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
        }
        if (regular.isEmpty()) item {
            Text("Пока пусто. Нажми «Вставить список» и вставь свой список из заметок — строки с [ ] попадут в «Список», с [X] — только в «Мои товары».",
                color = Muted, modifier = Modifier.padding(16.dp))
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    if (askDelete) {
        AlertDialog(onDismissRequest = { askDelete = false },
            title = { Text("Удалить все мои товары?") },
            text = { Text("Удалятся все ${items.size} товаров и список покупок. Вернуть их будет нельзя. Чеки и цены из чеков останутся — из них можно добавить товары заново.") },
            confirmButton = { TextButton(onClick = { onDeleteAll(); askDelete = false }) { Text("Удалить все", color = Sale) } },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Отмена") } })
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
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    val myCodes = remember(items) { items.flatMap { it.codes }.toSet() }
    // сколько акций в каждой категории — с учётом выбранного магазина, «моих» и клуба
    val base = remember(cat, store, mine, withClub, myCodes) {
        if (store == "M") emptyList() else cat.promos.filter { (store == "all" || it.store == store) && (withClub || !it.club) &&
            (!mine || it.items.any { c -> c in myCodes }) }
    }
    val counts = remember(base, store, cat) {
        if (store == "M") cat.merkaza.groupingBy { it.cat ?: "Другое" }.eachCount()
        else base.groupingBy { it.cat ?: "Другое" }.eachCount()
    }
    val list = remember(cat, store, mine, q, withClub, myCodes, category) {
        if (store == "M") emptyList() else base.asSequence()
            .filter { category == null || (it.cat ?: "Другое") == category }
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
            Text("Категории", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { FilterChip(selected = category == null, onClick = { category = null }, label = { Text("Все ${counts.values.sum()}") }) }
                items(Categories.all.filter { (counts[it] ?: 0) > 0 }) { c ->
                    FilterChip(selected = category == c, onClick = { category = if (category == c) null else c },
                        label = { Text("${Categories.icon[c] ?: ""} $c ${counts[c]}") })
                }
            }
        }
        if (store == "M") {
            item {
                Text("Merkaza не публикует файлы цен, поэтому здесь акции из её Telegram-канала.",
                    fontSize = 12.sp, color = Muted, modifier = Modifier.padding(16.dp))
            }
            val deals = cat.merkaza.filter { (q.isBlank() || it.ru.contains(q, true)) && (category == null || (it.cat ?: "Другое") == category) }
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
                        Text((p.cat?.let { (Categories.icon[it] ?: "") + " " } ?: "") + Stores.name(p.store), fontSize = 12.sp, color = Muted, modifier = Modifier.weight(1f))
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
            val bestStore = cat.storeOrder.mapNotNull { s -> cat.bestIn(p.code, s)?.let { s to it } }.minByOrNull { it.second }
            CardBox(onClick = { onPick(p.code) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, color = Ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (p.hasRu) Text(p.he, fontSize = 11.sp, color = Muted, maxLines = 1)
                        Text(cat.storeOrder.filter { it in p.price }.joinToString("  ") { "${Stores.name(it)} ${fmt(p.price[it]!!)}" },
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
    FullScreen(onClose) {
        Box(Modifier.fillMaxSize().background(Ground)) {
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
                    val min = cat.storeOrder.mapNotNull { cat.bestIn(code, it, withClub) }.minOrNull()
                    cat.storeOrder.forEach { s ->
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
                                cat.seenDates[code]?.get(s)?.let { Text("по чеку ${it.substring(8, 10)}.${it.substring(5, 7)}", fontSize = 11.sp, color = Muted) }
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
    var category by remember(item.id) { mutableStateOf(item.cat) }
    fun result() = item.copy(title = title.trim().ifBlank { item.title }, target = target.replace(',', '.').toDoubleOrNull(),
        onlyPromo = onlyPromo, regular = regular, codes = codes, cat = category)
    Dialog(onDismissRequest = { onSave(result()); onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.94f), shape = RoundedCornerShape(18.dp), color = Color.White) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
                Text("Категория", fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.padding(top = 12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Categories.all.forEach { c ->
                        FilterChip(selected = category == c, onClick = { category = c },
                            label = { Text((Categories.icon[c] ?: "") + " " + c, fontSize = 12.sp) })
                    }
                }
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

// ---------- Экран «Чеки» ----------

@Composable
fun ReceiptsScreen(cat: Catalog, receipts: List<Receipt>, photos: List<Uri>, reading: Boolean,
                   smsAuto: Boolean, smsPending: Int, onSmsOn: () -> Unit, onSmsOff: () -> Unit, onSmsRead: () -> Unit,
                   onSmsScan: (Int) -> Unit, smsFailed: Int, onSmsRetry: () -> Unit, onDeleteAllReceipts: () -> Unit,
                   onKey: () -> Unit, onShoot: () -> Unit,
                   onGallery: () -> Unit, onClearPhotos: () -> Unit, onReadPhotos: () -> Unit, onOpen: (Receipt) -> Unit,
                   onLink: (String) -> Unit, onPasteJson: () -> Unit = {}) {
    var link by remember { mutableStateOf("") }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Чеки", "покупки и цены из чеков") {
                IconButton(onClick = onKey) { Icon(Icons.Filled.Settings, "Ключ Claude API") }
            }
        }
        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Чеки из SMS — автоматически", fontWeight = FontWeight.SemiBold, color = Ink)
                        Text(if (smsAuto) "Пришла SMS с чеком — пришлю уведомление, нажмёшь — всё добавится само."
                             else "Включи — найду чеки в SMS за 2 месяца и буду ловить новые.", fontSize = 13.sp, color = Muted)
                    }
                    Switch(smsAuto, { on -> if (on) onSmsOn() else onSmsOff() })
                }
                if (smsAuto) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (smsPending > 0) "Ждут чтения: $smsPending" else "Новых чеков нет", Modifier.weight(1f), color = Ink, fontSize = 14.sp)
                    if (smsPending > 0) Button(onClick = onSmsRead) { Text("Прочитать") }
                }
                if (smsFailed > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Не прочитались: $smsFailed", Modifier.weight(1f), color = Sale, fontSize = 14.sp)
                    TextButton(onClick = onSmsRetry) { Text("Повторить") }
                }
                if (smsAuto) {
                    Text("Найти чеки в SMS:", fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("2 месяца" to 60, "полгода" to 182, "год" to 365, "всё время" to 3650).forEach { (label, d) ->
                            AssistChip(onClick = { onSmsScan(d) }, label = { Text("за $label") })
                        }
                    }
                }
            }
        }
        item {
            CardBox {
                Text("Электронный чек", fontWeight = FontWeight.SemiBold, color = Ink)
                Text("Открой чек по ссылке из SMS → «Поделиться» → «Супер». Или вставь ссылку сюда:",
                    fontSize = 13.sp, color = Muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(link, { link = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("https://…") })
                    TextButton(onClick = {
                        Regex("https?://\\S+").find(link)?.value?.let { onLink(it); link = "" }
                    }) { Text("Открыть") }
                }
            }
            CardBox {
                Text("Бумажный чек", fontWeight = FontWeight.SemiBold, color = Ink)
                Text("Сфотографируй ровно, при хорошем свете. Длинный чек — несколькими фото сверху вниз.", fontSize = 13.sp, color = Muted)
                TextButton(onClick = onPasteJson) { Icon(Icons.Filled.ContentPaste, null); Spacer(Modifier.width(6.dp)); Text("Вставить чек текстом (от Claude)") }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onShoot) { Icon(Icons.Filled.PhotoCamera, null); Spacer(Modifier.width(6.dp)); Text(if (photos.isEmpty()) "Снять" else "Ещё фото") }
                    OutlinedButton(onClick = onGallery) { Icon(Icons.Filled.Image, null); Spacer(Modifier.width(6.dp)); Text("Из галереи") }
                }
                if (photos.isNotEmpty()) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Фото: ${photos.size}", Modifier.weight(1f), color = Ink)
                    TextButton(onClick = onClearPhotos) { Text("Сбросить") }
                    Button(onClick = onReadPhotos, enabled = !reading) { Text("Прочитать") }
                }
            }
        }
        if (receipts.isNotEmpty()) {
            item {
                var ask by remember { mutableStateOf(false) }
                TextButton(onClick = { ask = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Icon(Icons.Filled.DeleteSweep, null, tint = Sale); Spacer(Modifier.width(6.dp)); Text("Удалить все чеки и начать заново", color = Sale)
                }
                if (ask) AlertDialog(onDismissRequest = { ask = false },
                    title = { Text("Удалить все чеки?") },
                    text = { Text("Удалятся все ${receipts.size} чеков и цены из них. Приложение забудет, какие SMS уже читало, — потом нажми «за всё время», и чеки прочитаются заново. «Мои товары» не трогаются (их можно очистить отдельно).") },
                    confirmButton = { TextButton(onClick = { onDeleteAllReceipts(); ask = false }) { Text("Удалить", color = Sale) } },
                    dismissButton = { TextButton(onClick = { ask = false }) { Text("Отмена") } })
            }
            item {
                val month = receipts.filter { it.date.take(7) == receipts.maxOf { r -> r.date }.take(7) }
                Text("Чеков: ${receipts.size} · за последний месяц ${fmt(Math.round(month.sumOf { it.total } * 100) / 100.0)} ₪",
                    color = Muted, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
            items(receipts.sortedByDescending { it.date + it.id }, key = { it.id }) { r ->
                CardBox(onClick = { onOpen(r) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(if (r.store == "?") r.storeName.ifBlank { "Магазин?" } else Stores.name(r.store), fontWeight = FontWeight.Medium, color = Ink)
                            Text("${r.date.substring(8, 10)}.${r.date.substring(5, 7)}.${r.date.substring(0, 4)} · товаров ${r.lines.size}, " +
                                "найдено ${r.lines.count { it.matched != null && cat.products.containsKey(it.matched) }}", fontSize = 12.sp, color = Muted)
                        }
                        Text("${fmt(r.total)} ₪", fontWeight = FontWeight.Bold, color = Ink)
                    }
                }
            }
        } else item {
            Text("Пока нет чеков. Каждый чек добавляет твои покупки в «Мои товары» уже привязанными, " +
                "а цены Merkaza и Лаава из чеков попадают в сравнение.", color = Muted, modifier = Modifier.padding(16.dp))
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
fun ReceiptDialog(cat: Catalog, r: Receipt, isNew: Boolean, existingCodes: Set<String>, onClose: () -> Unit,
                  onSave: (List<ReceiptLine>) -> Unit, onDelete: (() -> Unit)? = null, onOpen: ((String) -> Unit)? = null) {
    // по умолчанию отмечаем то, чего ещё нет в «Моих товарах»
    var checked by remember(r.id) { mutableStateOf(r.lines.indices.filter { i -> (r.lines[i].matched ?: r.lines[i].code)?.let { it !in existingCodes } ?: true }.toSet()) }
    FullScreen(onClose) {
        Box(Modifier.fillMaxSize().background(Ground)) {
            Column {
                Row(Modifier.fillMaxWidth().background(Color.White).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Закрыть") }
                    Column(Modifier.weight(1f)) {
                        Text((if (r.store == "?") r.storeName else Stores.full[r.store] ?: r.storeName), fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Ink)
                        Text("${r.date} · итого ${fmt(r.total)} ₪" + (if (r.discounts > 0) " · скидки ${fmt(r.discounts)} ₪" else ""), fontSize = 12.sp, color = Muted)
                    }
                    if (onDelete != null) IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Удалить чек", tint = Muted) }
                }
                if (r.store == "?") Text("Не понял, какой это магазин — цены из чека не пойдут в сравнение, но товары добавить можно.",
                    fontSize = 12.sp, color = Sale, modifier = Modifier.padding(12.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(r.lines.indices.toList()) { i ->
                        val l = r.lines[i]
                        val p = l.matched?.let { cat.products[it] }
                        val code = l.matched ?: l.code
                        val have = code != null && code in existingCodes
                        CardBox(onClick = if (p != null && onOpen != null) { { onOpen(p.code) } } else null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(i in checked, { on -> checked = if (on) checked + i else checked - i })
                                Column(Modifier.weight(1f)) {
                                    Text(p?.ru ?: l.ru, color = Ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(l.name, fontSize = 11.sp, color = Muted, maxLines = 1)
                                    val cmp = p?.let { pr ->
                                        cat.storeOrder.filter { it != r.store }.mapNotNull { s -> cat.bestIn(pr.code, s)?.let { s to it } }
                                            .minByOrNull { it.second }
                                    }
                                    Text(buildString {
                                        append(if (l.weighted) "${fmt(l.qty)} кг × ${fmt(l.unit)}" else "${fmt(l.qty)} × ${fmt(l.unit)}")
                                        append(" = ${fmt(l.sum)} ₪")
                                        if (cmp != null && cmp.second < l.unit - 0.009) append(" · в ${Stores.name(cmp.first)} ${fmt(Math.round(cmp.second * 100) / 100.0)}")
                                    }, fontSize = 12.sp, color = if (cmp != null && cmp.second < l.unit - 0.009) Sale else Muted)
                                }
                                when {
                                    have -> Badge("уже есть", Muted)
                                    p != null -> Badge("найден", Good)
                                    else -> Badge("без привязки", Muted)
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().background(Color.White).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Выбрано: ${checked.size}", Modifier.weight(1f), color = Muted)
                    Button(onClick = { onSave(checked.sorted().map { r.lines[it] }) }) {
                        Text(if (isNew) "Сохранить чек и добавить" else "Добавить в мои товары")
                    }
                }
            }
        }
    }
}


// ---------- Электронный чек: показываем страницу и забираем готовый текст ----------

@Composable
fun WebReceiptDialog(url: String, onClose: () -> Unit, onText: (String) -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    FullScreen(onClose) {
        Box(Modifier.fillMaxSize().background(Color.White)) {
            Column {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Закрыть") }
                    Text(if (loaded) "Чек открыт" else "Открываю чек…", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, color = Ink)
                }
                AndroidView(
                    factory = { c ->
                        WebView(c).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, u: String?) { loaded = true }
                            }
                            loadUrl(url)
                            web = this
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Button(
                    onClick = {
                        web?.evaluateJavascript("(function(){return document.body ? document.body.innerText : ''})()") { res ->
                            val text = runCatching { org.json.JSONArray("[" + (res ?: "\"\"") + "]").getString(0) }.getOrDefault("")
                            onText(text)
                        }
                    },
                    enabled = loaded,
                    modifier = Modifier.fillMaxWidth().padding(12.dp).height(56.dp),
                ) { Text("Прочитать этот чек", fontSize = 17.sp) }
            }
        }
    }
}


/** Полноэкранное окно внутри приложения (не отдельное окно Android) — так оно точно не заходит под системные панели */
@Composable
fun FullScreen(onClose: () -> Unit, content: @Composable () -> Unit) {
    BackHandler(onBack = onClose)
    // перехватываем нажатия, чтобы они не проходили на экран под окном
    Box(Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
        .background(Ground).systemBarsPadding().imePadding()) { content() }
}


/** Разбор «Поделиться» — общий для MainActivity и ShareActivity */
object Share {
    /** Достать ссылку из «Поделиться»: браузеры кладут её в разные места */
    fun read(i: Intent?) {
        if (i == null || i.action !in setOf(Intent.ACTION_SEND, Intent.ACTION_VIEW, Intent.ACTION_PROCESS_TEXT)) return
        val parts = mutableListOf<String>()
        i.getStringExtra(Intent.EXTRA_TEXT)?.let { parts += it }
        i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let { parts += it }
        i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.let { parts += it }
        i.getStringExtra(Intent.EXTRA_SUBJECT)?.let { parts += it }
        i.dataString?.let { parts += it }
        i.clipData?.let { c -> for (k in 0 until c.itemCount) { c.getItemAt(k).let { it.text?.toString()?.let(parts::add); it.uri?.toString()?.let(parts::add) } } }
        val all = parts.joinToString(" ")
        MainActivity.sharedUrl.value = all.ifBlank { "(пусто: ${i.action}, ${i.type})" }
    }

}


// ---------- Экран «Сегодня» ----------

@Composable
fun TodayScreen(
    cat: Catalog, items: List<MyItem>, receipts: List<Receipt>, withClub: Boolean, loading: Boolean,
    onRefresh: () -> Unit, onSearch: () -> Unit, onAddToList: (Set<Long>) -> Unit,
    onGoList: () -> Unit, onGoReceipts: () -> Unit, onGoPromos: () -> Unit, onOpen: (String) -> Unit,
) {
    val due = remember(items, receipts) { dueItems(items, receipts).filter { !(it.item.inList && !it.item.done) } }
    val active = items.filter { it.inList && !it.done }
    val b = remember(cat, items, withClub) { basket(cat, items, withClub) }
    val promoMine = remember(cat, items, withClub) {
        items.filter { it.regular || it.inList }.mapNotNull { i ->
            val best = offers(cat, i, withClub).values.filter { it.promo != null }.minByOrNull { it.best }
            best?.let { i to it }
        }.sortedByDescending { (_, o) -> (o.regular - o.best) / o.regular }
    }
    val days = remember(receipts) { receiptDays(receipts) }
    val today = java.time.LocalDate.now()
    val dayName = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")[today.dayOfWeek.value - 1]

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Header("Сегодня", "$dayName, ${today.dayOfMonth}.${"%02d".format(today.monthValue)} · ${builtRu(cat.built)}") {
                IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Поиск") }
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Обновить") }
            }
        }

        // 1. Куда ехать — честное сравнение по товарам, известным в нескольких магазинах
        item {
            val cmp = remember(cat, items, withClub) { compareStores(cat, items, withClub) }
            CardBox(onClick = onGoList) {
                Text("🛒 Где дешевле мой список", fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                when {
                    active.isEmpty() -> Text("Список пуст. Добавь, что нужно, — ниже есть «Пора купить», или отметь в «Моих товарах».",
                        fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                    cmp.common == 0 -> Text("Пока не с чем сравнить: цены товаров из списка я знаю только в одном магазине. " +
                        "Привяжи товары к магазинам (нажми на товар → «Найти товар») — тогда сравню.",
                        fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp))
                    else -> {
                        Text("Сравниваю ${cmp.common} из ${active.size} товаров — тех, что есть в нескольких магазинах:",
                            fontSize = 13.sp, color = Muted, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
                        cmp.perStore.entries.sortedBy { if (it.value.second == cmp.common) it.value.first else Double.MAX_VALUE }.forEach { (s, v) ->
                            val isBest = s == cmp.best
                            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text((if (isBest) "✓ " else "") + (Stores.full[s] ?: Stores.name(s)), Modifier.weight(1f),
                                    color = if (isBest) Good else Ink, fontWeight = if (isBest) FontWeight.Bold else FontWeight.Normal)
                                Text("${fmt(Math.round(v.first * 10) / 10.0)} ₪" + (if (v.second < cmp.common) " (есть ${v.second} из ${cmp.common})" else ""),
                                    color = if (isBest) Good else Ink, fontWeight = if (isBest) FontWeight.Bold else FontWeight.Normal, fontSize = 14.sp)
                            }
                        }
                        if (cmp.best != null && cmp.bestSave >= 1 && cmp.worst != null)
                            Text("${Stores.name(cmp.best)} дешевле, чем ${Stores.name(cmp.worst)}, на ${fmt(Math.round(cmp.bestSave * 10) / 10.0)} ₪",
                                fontSize = 13.sp, color = Good, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                if (active.isNotEmpty() && cmp.onlyIn.isNotEmpty())
                    Text("Есть только в одном магазине: " + cmp.onlyIn.entries.joinToString { "${Stores.name(it.key)} ${it.value}" },
                        fontSize = 12.sp, color = Muted, modifier = Modifier.padding(top = 6.dp))
                if (active.isNotEmpty() && cmp.unknown > 0)
                    Text("Цену не знаю (не привязаны): ${cmp.unknown}", fontSize = 12.sp, color = Muted)
            }
        }

        // 2. Пора купить
        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("⏰ Пора купить", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                    if (due.size > 1) TextButton(onClick = { onAddToList(due.map { it.item.id }.toSet()) }) { Text("Добавить всё") }
                }
                when {
                    days < 2 -> {
                        Text("Пока мало чеков (${days}). Скинь чеки за 2–3 недели — я пойму, как часто ты что покупаешь, и буду подсказывать сам.",
                            fontSize = 13.sp, color = Muted)
                        TextButton(onClick = onGoReceipts) { Text("Как добавить чек") }
                    }
                    due.isEmpty() -> Text("Сейчас ничего не заканчивается 👍", fontSize = 13.sp, color = Muted)
                    else -> due.take(12).forEach { d ->
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.item.title, color = Ink, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("обычно раз в ${d.everyDays} дн. · последний раз ${d.daysSince} дн. назад", fontSize = 12.sp, color = Muted)
                            }
                            IconButton(onClick = { onAddToList(setOf(d.item.id)) }) { Icon(Icons.Filled.AddCircle, "В список", tint = Good) }
                        }
                    }
                }
            }
        }

        // 3. Акции на мои товары
        item {
            CardBox {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🔥 Акции на твои товары", Modifier.weight(1f), fontWeight = FontWeight.Bold, color = Ink, fontSize = 17.sp)
                    if (promoMine.isNotEmpty()) TextButton(onClick = onGoPromos) { Text("Все") }
                }
                if (promoMine.isEmpty()) Text(if (items.isEmpty()) "Сначала добавь свои товары — из чеков или «Моих товаров»."
                    else "Сейчас нет акций на твои товары. Как только появятся — пришлю уведомление.", fontSize = 13.sp, color = Muted)
                promoMine.take(10).forEach { (i, o) ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(o.code) }.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(i.title, color = Ink, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${Stores.name(o.store)} · ${o.promo?.text ?: ""} ${o.promo?.untilRu ?: ""}", fontSize = 12.sp, color = Sale,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("${fmt(Math.round(o.best * 100) / 100.0)} ₪", fontWeight = FontWeight.Bold, color = Ink)
                            Text("${fmt(o.regular)} ₪", fontSize = 11.sp, color = Muted, textDecoration = TextDecoration.LineThrough)
                        }
                        if (i.inList && !i.done) Spacer(Modifier.width(48.dp))
                        else IconButton(onClick = { onAddToList(setOf(i.id)) }) { Icon(Icons.Filled.AddCircle, "В список", tint = Good) }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}


// ---------- Автоматическое чтение чеков из SMS ----------

/** Полоска сверху «Читаю чеки…» + невидимый браузер, который открывает страницы чеков по одной */
@Composable
fun AutoReceiptRunner(url: String?, done: Int, total: Int, added: Int, onText: (String, String?) -> Unit, onStop: () -> Unit) {
    var web by remember { mutableStateOf<WebView?>(null) }
    var loadedUrl by remember { mutableStateOf<String?>(null) }
    val currentUrl by rememberUpdatedState(url)
    val handled = remember { mutableSetOf<String>() }
    fun emit(u: String, t: String?) { if (handled.add(u)) onText(u, t) }
    // открыть страницу; через 30 с в любом случае идём дальше (сторож от зависаний)
    LaunchedEffect(url) {
        loadedUrl = null
        val u = url ?: return@LaunchedEffect
        web?.loadUrl(u)
        delay(45000)
        emit(u, null)
    }
    // как только страница загрузилась — проверяем текст каждые 0,8 с, максимум ~12 с
    LaunchedEffect(url, loadedUrl) {
        val u = url ?: return@LaunchedEffect
        if (loadedUrl != u) return@LaunchedEffect
        repeat(25) {
            // браузер может не ответить — ждём не больше 3 с
            val text = kotlinx.coroutines.withTimeoutOrNull(3000) {
                kotlinx.coroutines.suspendCancellableCoroutine<String> { cont ->
                    web?.evaluateJavascript("(function(){return document.body ? document.body.innerText : ''})()") { res ->
                        if (cont.isActive) cont.resume(runCatching { org.json.JSONArray("[" + (res ?: "\"\"") + "]").getString(0) }.getOrDefault(""))
                    } ?: cont.resume("")
                }
            } ?: ""
            if (text.length > 150 && text.count { it.isDigit() } > 20 && ("₪" in text || "סה" in text || text.count { it == '.' } > 10)) {
                emit(u, text); return@LaunchedEffect
            }
            delay(800)
        }
        emit(u, null) // не загрузился — пропускаем
    }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0xFF1F2937)).statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                Spacer(Modifier.width(10.dp))
                Text("Читаю чеки из SMS: $done из $total" + (if (added > 0) " · новых товаров $added" else ""),
                    Modifier.weight(1f), color = Color.White, fontSize = 14.sp)
                TextButton(onClick = onStop) { Text("Стоп", color = Color.White) }
            }
            LinearProgressIndicator(progress = { if (total == 0) 0f else done.toFloat() / total }, Modifier.fillMaxWidth(),
                color = Color(0xFF4ADE80), trackColor = Color(0x33FFFFFF))
            // невидимый браузер (1×1) — страницы чеков собираются JavaScript-ом, поэтому нужен настоящий браузер
            AndroidView(
                factory = { c ->
                    WebView(c).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.blockNetworkImage = true // картинки не нужны — быстрее
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, u: String?) { loadedUrl = currentUrl }
                        }
                        currentUrl?.let { loadUrl(it) }
                        web = this
                    }
                },
                modifier = Modifier.fillMaxWidth().height(1.dp).clipToBounds(),
            )
        }
    }
}
