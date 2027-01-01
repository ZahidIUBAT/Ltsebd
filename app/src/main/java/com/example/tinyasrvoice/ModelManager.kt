package com.example.tinyasrvoice

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Downloads, verifies and unpacks TinyASR model packs into
 * `filesDir/tinyasr/`:
 *
 *   HttpURLConnection download (.gz) -> SHA-256 verify -> GZIP unpack ->
 *   atomic rename `.part` -> final name
 *
 * A corrupt or truncated download therefore never reaches the native loader
 * (a native crash cannot be caught in Java). All functions here block and
 * must be called from a background thread; [VoiceSession] calls them from
 * its engine thread, and `MainActivity` prefetches on its own thread.
 *
 * Audio and transcripts never use the network: INTERNET exists solely for
 * this one-time (~104 MB) model fetch.
 */
class ModelManager(context: Context) {

    private val appContext: Context = context.applicationContext

    /** Directory holding every unpacked model file. */
    val dir: File = File(appContext.filesDir, "tinyasr").apply { mkdirs() }

    val files: LangFiles = LangFiles(dir)

    fun isReady(lang: Lang): Boolean = files.isReady(lang)

    @Throws(IOException::class)
    fun ensurePack(lang: Lang): File = ensure(ModelCatalog.PACKS.getValue(lang))

    @Throws(IOException::class)
    fun ensureVad(): File = ensure(ModelCatalog.VAD)

    /** Optional paragraph model; null when it cannot be fetched (recognition still works). */
    fun ensureParaOrNull(): File? = runCatching { ensure(ModelCatalog.PARA) }.getOrNull()

    /** Optional language-id model for Auto mode; null when unavailable (Auto falls back to English). */
    fun ensureLidOrNull(): File? = runCatching { ensure(ModelCatalog.LID) }.getOrNull()

    /**
     * Download everything on first launch (3 packs + VAD + optional aux files,
     * skipping whatever is already present) so no dictation session has to
     * wait on the network. Reports progress through [onStatus].
     */
    fun prefetch(onStatus: (String) -> Unit = {}) {
        for (lang in Lang.values()) {
            if (!files.isPackReady(lang)) {
                onStatus("Downloading ${lang.displayName} model (~${mb(ModelCatalog.PACKS.getValue(lang))} MB)…")
                ensurePack(lang)
            }
        }
        if (!files.isVadReady()) {
            onStatus("Downloading voice activity model…")
            ensureVad()
        }
        if (!files.para().isFile && ensureParaOrNull() != null) {
            onStatus("Paragraph model ready.")
        }
        if (!files.lid().isFile) {
            onStatus("Downloading auto-language detector…")
            ensureLidOrNull()
        }
        onStatus("Models ready.")
    }

    private fun mb(file: ModelFile): Int = ((file.compressedBytes + 512 * 1024) / (1024 * 1024)).toInt()

    @Throws(IOException::class)
    fun ensure(file: ModelFile): File {
        val dest = File(dir, file.localName)
        if (dest.isFile && dest.length() > 0L) return dest

        val gzFile = File(dir, file.localName + ".gz")
        val partFile = File(dir, file.localName + ".part")
        gzFile.delete()
        partFile.delete()
        try {
            download(ModelCatalog.url(file), gzFile)
            val actual = sha256Hex(gzFile)
            if (!actual.equals(file.sha256, ignoreCase = true)) {
                throw IOException(
                    "SHA-256 mismatch for ${file.remoteName}: expected ${file.sha256}, got $actual"
                )
            }
            gunzip(gzFile, partFile)
            gzFile.delete()
            if (!partFile.renameTo(dest)) {
                // renameTo can fail across some filesystems; fall back to a copy.
                partFile.copyTo(dest, overwrite = true)
                partFile.delete()
            }
            return dest
        } catch (t: Throwable) {
            gzFile.delete()
            partFile.delete()
            if (t is IOException) throw t
            throw IOException("Failed to fetch ${file.remoteName}: ${t.message}", t)
        }
    }

    @Throws(IOException::class)
    private fun download(url: String, dest: File) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 30_000
            readTimeout = 120_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "LtsebdVoice/1.0 (Android; TinyASR model fetch)")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IOException("HTTP $code while downloading $url")
            }
            val input: InputStream = connection.inputStream
            FileOutputStream(dest).use { out ->
                input.use { it.copyTo(out, DEFAULT_BUFFER_SIZE * 4) }
            }
        } finally {
            connection.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun gunzip(gzFile: File, dest: File) {
        GZIPInputStream(FileInputStream(gzFile).buffered()).use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, DEFAULT_BUFFER_SIZE * 4) }
        }
    }

    @Throws(IOException::class)
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE * 4)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
        }
    }
}
