package com.kafi.iptv.util

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Reads/writes text through the Storage Access Framework, off the main thread. */
object UriIo {

    /** Upper bound for imported playlist files (32 MB). */
    private const val MAX_CHARS = 32 * 1024 * 1024

    suspend fun readText(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    if (sb.length + n > MAX_CHARS) {
                        throw IOException("File is too large (limit 32 MB)")
                    }
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
        } ?: throw IllegalStateException("Unable to open file")
    }

    suspend fun writeText(context: Context, uri: Uri, text: String) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(uri)?.use { output ->
            output.write(text.toByteArray())
            output.flush()
        } ?: throw IllegalStateException("Unable to write file")
    }
}
