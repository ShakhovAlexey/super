package com.printix.supermarket

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * Невидимый экран для «Поделиться»: забирает ссылку на чек и открывает главное окно.
 * Нужен потому, что HyperOS, когда приложение уже открыто, просто выводит его вперёд
 * и не передаёт, чем с ним поделились.
 */
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Share.read(intent)
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
