package com.example.tinyasrvoice

import java.io.File

/**
 * The three languages this app ships: Bengali, English, German.
 *
 * TinyASR C API v10 takes exactly ONE language code per recognition session
 * ("bn" | "en" | "de"); there is no multi-language or code-switching pass.
 * Each language lives in its own INT4 model pack, and only one pack is kept
 * resident in RAM at a time (~100-120 MiB).
 */
enum class Lang(
    /** TinyASR language code, exactly as named inside the pack files. */
    val code: String,
    /** Label shown in the UI chips / keyboard. */
    val displayName: String,
    /** BCP-47 locales offered to the system voice-input picker. */
    val locales: List<String>
) {
    BN("bn", "বাংলা", listOf("bn-BD", "bn-IN")),
    EN("en", "English", listOf("en-US", "en-GB", "en-IN", "en-AU")),
    DE("de", "Deutsch", listOf("de-DE", "de-AT", "de-CH"));

    companion object {
        fun fromCode(code: String?): Lang? {
            if (code.isNullOrBlank()) return null
            val normalized = code.trim().lowercase()
            return values().firstOrNull { it.code == normalized }
        }

        /** Maps a locale tag such as "bn-BD", "en_US" or "de-DE" to a [Lang]. */
        fun fromLocaleTag(tag: String?): Lang? {
            if (tag.isNullOrBlank()) return null
            val primary = tag.trim().replace('_', '-').substringBefore('-')
            return fromCode(primary)
        }
    }
}

/** One downloadable model artifact: remote .gz name, local unpacked name, SHA-256 of the .gz. */
data class ModelFile(
    val remoteName: String,
    val localName: String,
    val sha256: String,
    val compressedBytes: Long
)

/**
 * Exact model catalog (TelegramMessenger/TinyASR on Hugging Face, Apache-2.0).
 * URLs and SHA-256 hashes verified 2027-01-01. `tinyasr_load_file` does NOT
 * decompress .gz inputs, so every pack is gunzipped by [ModelManager] before use.
 *
 * Pack choice:
 *  - bn: dedicated `bn.tzf.gz` (TZF7) with the published FLEURS numbers,
 *        not the older shared South-Asian pack.
 *  - en: `en-ru-uk.tzf.gz` (TZF3) is the benchmarked English pack.
 *  - de: `fr-de.tzf.gz` (TZF5) carries German.
 *  - `silero_vad.onnx` is required by `tinyasr_load_file`.
 */
object ModelCatalog {
    const val BASE_URL = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/"

    val VAD = ModelFile(
        remoteName = "silero_vad.onnx.gz",
        localName = "silero_vad.onnx",
        sha256 = "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        compressedBytes = 1_936_861L
    )

    val LID = ModelFile(
        remoteName = "tinylid.bin.gz",
        localName = "tinylid.bin",
        sha256 = "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
        compressedBytes = 3_877_996L
    )

    val PARA = ModelFile(
        remoteName = "tinypar.tpar.gz",
        localName = "tinypar.tpar",
        sha256 = "cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50",
        compressedBytes = 714_826L
    )

    /** Language -> its INT4 recognizer pack. One pack may name extra languages (fr, ru, uk) that this app ignores. */
    val PACKS: Map<Lang, ModelFile> = mapOf(
        Lang.BN to ModelFile(
            remoteName = "bn.tzf.gz",
            localName = "bn.tzf",
            sha256 = "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791",
            compressedBytes = 35_834_382L
        ),
        Lang.EN to ModelFile(
            remoteName = "en-ru-uk.tzf.gz",
            localName = "en-ru-uk.tzf",
            sha256 = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53",
            compressedBytes = 33_400_935L
        ),
        Lang.DE to ModelFile(
            remoteName = "fr-de.tzf.gz",
            localName = "fr-de.tzf",
            sha256 = "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226",
            compressedBytes = 32_274_593L
        )
    )

    fun url(file: ModelFile): String = BASE_URL + file.remoteName

    /** Total first-run download: 3 packs + VAD ~= 103.85 MB. */
    val coreDownloadBytes: Long =
        PACKS.values.sumOf { it.compressedBytes } + VAD.compressedBytes
}

/** Resolves unpacked model files inside the app's tinyasr/ directory. */
class LangFiles(private val root: File) {
    init {
        root.mkdirs()
    }

    fun pack(lang: Lang): File = File(root, ModelCatalog.PACKS.getValue(lang).localName)
    fun vad(): File = File(root, ModelCatalog.VAD.localName)
    fun lid(): File = File(root, ModelCatalog.LID.localName)
    fun para(): File = File(root, ModelCatalog.PARA.localName)

    fun isPackReady(lang: Lang): Boolean = pack(lang).isFile && pack(lang).length() > 0L
    fun isVadReady(): Boolean = vad().isFile && vad().length() > 0L
    fun isReady(lang: Lang): Boolean = isPackReady(lang) && isVadReady()
}
