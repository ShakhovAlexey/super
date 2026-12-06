package com.printix.supermarket

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Каждые 6 часов: скачать свежие цены и акции, проверить мои товары, прислать уведомление. */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (!Repo.refresh(applicationContext)) return Result.retry()
        Alerts.check(applicationContext)
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<CheckWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("check", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

object Alerts {
    private const val CHANNEL = "deals"

    suspend fun check(ctx: Context) {
        val cat = Repo.catalog(ctx)?.withSeen(ReceiptStore(ctx).seen()) ?: return
        val prefs = Prefs(ctx)
        val withClub = prefs.withClub
        val lines = mutableListOf<String>()

        prefs.items = prefs.items.map { item ->
            if (item.codes.isEmpty()) return@map item
            val off = offers(cat, item, withClub)
            val best = off.values.minByOrNull { it.best }
            val seen = item.notified.toMutableList()
            val watching = item.inList && !item.done || item.onlyPromo || item.target != null

            // 1. Новая акция на мой товар
            if (watching) {
                for (p in promosFor(cat, item, withClub)) {
                    val key = "p:${p.store}:${p.id}"
                    if (key !in seen) {
                        lines += "${item.title}: акция в ${Stores.name(p.store)} — ${p.text} ${p.untilRu}".trim()
                        seen += key
                    }
                }
            }
            // 2. Цена дошла до цели
            if (item.target != null && best != null && best.best <= item.target) {
                val key = "t:${fmt(best.best)}"
                if (key !in seen) {
                    lines += "${item.title}: ${fmt(best.best)} ₪ в ${Stores.name(best.store)} (цель ${fmt(item.target)} ₪)"
                    seen += key
                }
            }
            // 3. Подешевело
            if (best != null && item.lastBest != null && best.best < item.lastBest - 0.009 && item.regular) {
                lines += "${item.title}: подешевело ${fmt(item.lastBest)} → ${fmt(best.best)} ₪ (${Stores.name(best.store)})"
            }
            item.copy(notified = seen, lastBest = best?.best ?: item.lastBest)
        }

        // 4. Merkaza: новые посты с акциями на мои товары (совпадение по слову)
        val myWords = prefs.items.filter { it.regular || it.inList }
            .map { it.title.lowercase().split(" ").first().take(5) }.filter { it.length >= 4 }.toSet()
        val fresh = cat.merkaza.filter { it.post > prefs.seenMerkaza }
        fresh.filter { d -> myWords.any { w -> w in d.ru.lowercase() } }.take(3)
            .forEach { lines += "Merkaza: ${it.ru} — ${it.price}" }
        cat.merkaza.maxOfOrNull { it.post }?.let { if (it > prefs.seenMerkaza) prefs.seenMerkaza = it }

        // 5. Пора купить — не чаще раза в день
        val sp = ctx.getSharedPreferences("super", Context.MODE_PRIVATE)
        val today = java.time.LocalDate.now().toString()
        if (sp.getString("dueDay", "") != today) {
            val due = dueItems(prefs.items, ReceiptStore(ctx).receipts).filter { !(it.item.inList && !it.item.done) }
            if (due.isNotEmpty()) {
                lines += "Пора купить: " + due.take(6).joinToString { it.item.title } + (if (due.size > 6) " и ещё ${due.size - 6}" else "")
                sp.edit().putString("dueDay", today).apply()
            }
        }

        if (lines.isNotEmpty()) notify(ctx, lines)
    }

    private fun notify(ctx: Context, lines: List<String>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Акции и цены", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val style = NotificationCompat.InboxStyle()
        lines.take(6).forEach { style.addLine(it) }
        if (lines.size > 6) style.setSummaryText("и ещё ${lines.size - 6}")
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (lines.size == 1) "Акция на твой товар" else "Акции и цены: ${lines.size}")
            .setContentText(lines.first())
            .setStyle(style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(1, n)
    }
}
