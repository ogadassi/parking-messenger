package com.ogadassi.parkingmessenger.util

import android.content.Context
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Logcat plus a small file, so background events can be checked later in the app. */
object AppLog {
    private const val TAG = "ParkingMessenger"
    private const val MAX_BYTES = 200_000L

    private fun file(ctx: Context) = File(ctx.filesDir, "events.log")

    fun i(ctx: Context, msg: String) { Log.i(TAG, msg); write(ctx, msg) }

    fun e(ctx: Context, msg: String, t: Throwable? = null) {
        Log.e(TAG, msg, t)
        write(ctx, "ERROR $msg${t?.let { ": ${it.message}" }.orEmpty()}")
    }

    private fun write(ctx: Context, msg: String) = runCatching {
        val f = file(ctx)
        if (f.length() > MAX_BYTES) f.writeText(f.readText().takeLast((MAX_BYTES / 2).toInt()))
        f.appendText("${SimpleDateFormat("dd.MM HH:mm:ss", Locale.US).format(Date())}  $msg\n")
    }

    fun tail(ctx: Context, lines: Int = 80): String =
        runCatching { file(ctx).readLines().takeLast(lines).joinToString("\n") }.getOrDefault("")
}
