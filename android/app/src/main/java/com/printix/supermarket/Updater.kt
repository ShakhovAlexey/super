package com.printix.supermarket

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Обновление приложения прямо из него: сборки лежат в релизе app-latest на GitHub. */
object Updater {
    private const val RELEASE = "https://api.github.com/repos/ShakhovAlexey/super/releases/tags/app-latest"
    private const val APK = "https://github.com/ShakhovAlexey/super/releases/download/app-latest/super.apk"

    fun currentBuild(ctx: Context): Long {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }

    /** Номер свежей сборки на GitHub или null, если не удалось узнать */
    suspend fun latestBuild(): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(RELEASE).openConnection() as HttpURLConnection
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.connectTimeout = 15000; c.readTimeout = 20000
            val name = JSONObject(c.inputStream.bufferedReader().readText()).optString("name")
            c.disconnect()
            Regex("(\\d+)\\)?\\s*$").find(name)?.groupValues?.get(1)?.toLong()
        }.getOrNull()
    }

    /** Скачать APK в кэш; onProgress — проценты */
    suspend fun download(ctx: Context, onProgress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        val f = File(ctx.cacheDir, "super-update.apk")
        val c = URL(APK).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true; c.connectTimeout = 20000; c.readTimeout = 120000
        val total = c.contentLengthLong
        c.inputStream.use { inp ->
            f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress((done * 100 / total).toInt())
                }
            }
        }
        c.disconnect()
        f
    }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /** Открыть настройку «Разрешить установку из этого источника» */
    fun askInstallPermission(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "com.printix.supermarket.files", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
