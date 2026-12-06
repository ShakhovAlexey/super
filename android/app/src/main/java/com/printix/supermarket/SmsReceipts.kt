package com.printix.supermarket

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Telephony
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray

/**
 * Ссылка на электронный чек в тексте SMS (или null).
 * Берём только ссылки Pairzon — через него приходят чеки Merkaza и Кешет Теамим.
 * Всё остальное (аптеки, связь, реклама) не трогаем.
 */
fun findReceiptLink(text: String): String? =
    Regex("https?://public\\.pairzon\\.com/[^\\s\"'<>]+").find(text)?.value?.trimEnd('.', ',', ')')

/** Номер сети в ссылке Pairzon -> наш код магазина */
private val PAIRZON_CHAINS = mapOf("1246" to "M", "1331" to "S")

fun storeFromLink(link: String): String? {
    val id = Regex("pairzon\\.com/(\\d+)/").find(link)?.groupValues?.get(1)
        ?: Regex("[?&]p=(\\d+)").find(link)?.groupValues?.get(1)
    return id?.let { PAIRZON_CHAINS[it] }
}

/** Очередь чеков из SMS: ещё не прочитанные и уже обработанные ссылки */
class SmsQueue(ctx: Context) {
    private val sp = ctx.getSharedPreferences("sms_receipts", Context.MODE_PRIVATE)

    private fun list(k: String): List<String> = runCatching {
        val a = JSONArray(sp.getString(k, "[]")); (0 until a.length()).map { a.getString(it) }
    }.getOrDefault(emptyList())
    private fun put(k: String, v: List<String>) { sp.edit().putString(k, JSONArray(v).toString()).apply() }

    val pending: List<String> get() = list("pending")
    val done: Set<String> get() = list("done").toSet()
    val failed: List<String> get() = list("failed")

    var auto: Boolean
        get() = sp.getBoolean("auto", false)
        set(v) { sp.edit().putBoolean("auto", v).apply() }

    /** Добавить ссылки, которых ещё не было. Возвращает, сколько новых. */
    fun add(links: List<String>): Int {
        val known = done + pending + failed
        val fresh = links.distinct().filter { it !in known }
        if (fresh.isNotEmpty()) put("pending", pending + fresh)
        return fresh.size
    }

    fun markDone(link: String) {
        put("pending", pending - link)
        put("failed", failed - link)
        put("done", (list("done") + link).takeLast(1000))
    }

    /** Не прочиталось — откладываем в «не прочитались», чтобы можно было повторить */
    fun markFailed(link: String) {
        put("pending", pending - link)
        put("failed", (failed + link).distinct())
    }

    fun retryFailed() { put("pending", (pending + failed).distinct()); put("failed", emptyList()) }

    /** Забыть всё: можно заново искать и читать все чеки */
    fun reset() { put("pending", emptyList()); put("failed", emptyList()); put("done", emptyList()) }

    /** Ссылки на чеки во входящих SMS за последние [days] дней */
    fun scanInbox(ctx: Context, days: Int = 60): List<String> {
        if (ctx.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return emptyList()
        val since = System.currentTimeMillis() - days * 86_400_000L
        val out = mutableListOf<Pair<Long, String>>()
        ctx.contentResolver.query(Uri.parse("content://sms/inbox"), arrayOf("body", "date"),
            "date > ? AND body LIKE ?", arrayOf(since.toString(), "%http%"), "date ASC")?.use { c ->
            while (c.moveToNext()) {
                val body = c.getString(0) ?: continue
                findReceiptLink(body)?.let { out += c.getLong(1) to it }
            }
        }
        return out.sortedBy { it.first }.map { it.second }
    }
}

/** Ловит входящие SMS со ссылкой на чек и присылает уведомление «нажми, чтобы добавить» */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val q = SmsQueue(ctx)
        if (!q.auto) return
        val body = Telephony.Sms.Intents.getMessagesFromIntent(intent)?.joinToString("") { it.messageBody ?: "" } ?: return
        val link = findReceiptLink(body) ?: return
        if (q.add(listOf(link)) == 0) return
        notifyNew(ctx, q.pending.size)
    }

    companion object {
        const val EXTRA_READ = "read_sms_receipts"

        fun notifyNew(ctx: Context, n: Int) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel("receipts") == null)
                nm.createNotificationChannel(NotificationChannel("receipts", "Новые чеки", NotificationManager.IMPORTANCE_HIGH))
            val open = PendingIntent.getActivity(ctx, 2,
                Intent(ctx, MainActivity::class.java).putExtra(EXTRA_READ, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            NotificationManagerCompat.from(ctx).notify(2, NotificationCompat.Builder(ctx, "receipts")
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(if (n == 1) "Пришёл чек" else "Новых чеков: $n")
                .setContentText("Нажми — прочитаю и добавлю покупки")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }
}
