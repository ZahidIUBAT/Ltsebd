package com.zahid.voice

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/**
 * Unpacks the bundled TinyASR model packs from APK assets into
 * `filesDir/tinyasr/`:
 *
 *   assets/models/<name> (aapt decompresses .gz assets) -> copy out ->
 *   GZIP unpack -> atomic rename `.part` -> final name
 *
 * The packs ship inside the APK (CI fetches them with
 * `scripts/fetch-models.sh --gz-only` at build time), so the app needs no
 * INTERNET permission and works fully offline from the first launch —
 * including on networks where the model host cannot be resolved.
 * `tinyasr_load_file` does not decompress `.gz` inputs itself, hence the
 * explicit gunzip here; a corrupt bundle never reaches the native loader
 * (a native crash cannot be caught in Java).
 *
 * All functions block; call from a background/engine thread only.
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

    /** Optional paragraph model; null when it cannot be unpacked (recognition still works). */
    fun ensureParaOrNull(): File? = runCatching { ensure(ModelCatalog.PARA) }.getOrNull()

    /** Optional language-id model for Auto mode; null when unavailable (Auto falls back to English). */
    fun ensureLidOrNull(): File? = runCatching { ensure(ModelCatalog.LID) }.getOrNull()

    /**
     * Unpack everything on first launch (3 packs + VAD + optional aux files,
     * skipping whatever is already unpacked). Reports progress via [onStatus].
     * Extraction of the ~108 MB bundle takes a few seconds once; later
     * launches find the files already in place and return immediately.
     */
    fun prefetch(onStatus: (String) -> Unit = {}) {
        for (lang in Lang.values()) {
            if (!files.isPackReady(lang)) {
                onStatus("Preparing ${lang.displayName} model…")
                ensurePack(lang)
            }
        }
        if (!files.isVadReady()) {
            onStatus("Preparing voice activity model…")
            ensureVad()
        }
        if (!files.para().isFile) {
            ensureParaOrNull()
        }
        if (!files.lid().isFile) {
            onStatus("Preparing auto-language detector…")
            ensureLidOrNull()
        }
        onStatus("Models ready — fully offline.")
    }

    @Throws(IOException::class)
    fun ensure(file: ModelFile): File {
        val dest = File(dir, file.localName)
        if (dest.isFile && dest.length() > 0L) return dest

        val gzPart = File(dir, file.localName + ".gz.part")
        val partFile = File(dir, file.localName + ".part")
        gzPart.delete()
        partFile.delete()
        try {
            // AAPT2 decompresses .gz assets at packaging time and strips the
            // suffix, so shipped APKs usually contain the UNPACKED file at
            // models/<localName>. Accept that first; fall back to a raw .gz
            // asset (verified + gunzipped here) for other packagings.
            val unpackedCopied =
                copyAssetIfPresent("models/${file.localName}", partFile) ||
                    copyAssetIfPresent(file.localName, partFile)
            if (!unpackedCopied) {
                if (copyAssetIfPresent("models/${file.remoteName}", gzPart) ||
                    copyAssetIfPresent(file.remoteName, gzPart)
                ) {
                    val actual = sha256Hex(gzPart)
                    if (!actual.equals(file.sha256, ignoreCase = true)) {
                        throw IOException(
                            "SHA-256 mismatch for bundled ${file.remoteName}: expected ${file.sha256}, got $actual"
                        )
                    }
                    gunzip(gzPart, partFile)
                } else {
                    throw missingAssetError(file)
                }
            }
            gzPart.delete()
            if (!partFile.renameTo(dest)) {
                // renameTo can fail across some filesystems; fall back to a copy.
                partFile.copyTo(dest, overwrite = true)
                partFile.delete()
            }
            return dest
        } catch (t: Throwable) {
            gzPart.delete()
            partFile.delete()
            if (t is IOException) throw t
            throw IOException("Failed to unpack bundled ${file.remoteName}: ${t.message}", t)
        }
    }

    /** Copy an asset to [dest]; false when the asset does not exist. */
    private fun copyAssetIfPresent(assetPath: String, dest: File): Boolean {
        return try {
            val input: InputStream = appContext.assets.open(assetPath)
            FileOutputStream(dest).use { out ->
                input.use { it.copyTo(out, DEFAULT_BUFFER_SIZE * 4) }
            }
            dest.isFile && dest.length() > 0L
        } catch (t: Throwable) {
            dest.delete()
            false
        }
    }

    private fun missingAssetError(file: ModelFile): IOException {
        // Diagnostic: report what the APK actually contains so a packaging
        // problem is obvious from the error alone.
        val listing = mutableListOf<String>()
        try {
            appContext.assets.list("")?.forEach { listing.add(it) }
        } catch (t: Throwable) {
            listing.add("<assets.list(\"\") failed: ${t.message}>")
        }
        try {
            appContext.assets.list("models")?.forEach { listing.add("models/$it") }
        } catch (t: Throwable) {
            listing.add("<assets.list(\"models\") failed: ${t.message}>")
        }
        return IOException(
            "Bundled model missing from APK assets (${file.remoteName} / ${file.localName}). " +
                "APK assets contain: ${listing.joinToString(", ").take(500)}. " +
                "Rebuild after running scripts/fetch-models.sh --gz-only."
        )
    }

    @Throws(IOException::class)
    private fun gunzip(gzFile: File, dest: File) {
        GZIPInputStream(FileInputStream(gzFile).buffered()).use { input ->
            FileOutputStream(dest).use { out -> input.copyTo(out, DEFAULT_BUFFER_SIZE * 4) }
        }
    }

    @Throws(IOException::class
    )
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
