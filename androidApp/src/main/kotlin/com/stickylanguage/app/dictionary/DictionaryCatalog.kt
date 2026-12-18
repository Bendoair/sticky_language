package com.stickylanguage.app.dictionary

import com.stickylanguage.shared.model.Language

/** A file with a fixed size and checksum, downloaded once. */
data class RemoteFile(val name: String, val url: String, val bytes: Long, val sha256: String)

/** One published dictionary archive, and which of its rows to import. */
data class DictionaryArchive(val file: RemoteFile, val entries: Boolean = true, val forms: Boolean = true)

/** The offline dictionary for a language pair. Its meanings are written in [meaningsIn]. */
data class DictionaryPack(val id: String, val meaningsIn: Language, val archives: List<DictionaryArchive>)

/**
 * Wiktionary dictionaries built by the wty project (CC BY-SA 4.0) and the Kiwi model (Apache 2.0).
 * The links are pinned to one release, so the sizes and checksums stay valid.
 */
object DictionaryCatalog {
    private const val RELEASE = "de7ed9cd558acce3423ccf6e17dc690f8a839bf2"
    private const val BASE_URL = "https://huggingface.co/datasets/daxida/wty-release/resolve/$RELEASE/latest/dict"

    val kiwiModel = RemoteFile(
        name = "kiwi_model_v0.25.0_base.tgz",
        url = "https://github.com/bab2min/Kiwi/releases/download/v0.25.0/kiwi_model_v0.25.0_base.tgz",
        bytes = 87_967_198L,
        sha256 = "2b32096ce9f48da6aaaf486db01ff46834e7e3dcb92f507879d35e3d2180a2dc",
    )

    private val files: Map<String, RemoteFile> = listOf(
        wty("ko", "en", "", 7_472_324L, "2783441d710cbc0498d7f0c24fc28779d9bf107292b30da1d468700f0b0cfc73"),
        wty("en", "en", "", 110_539_099L, "0e62d0d3d6bf68c3f65906b5940601a375392f45d89a50e5dcb5068e1961436f"),
        wty("ja", "en", "", 16_677_700L, "f4ad518b5dec38a3db6cb5f6bdac78f0f00072b45a9dd5891fc2977fd420194e"),
        wty("zh", "en", "", 21_332_823L, "f055265a63269980b2315ab18a3402684105fcff98a2a75385b5e50c3c7b576f"),
        wty("es", "en", "", 21_857_656L, "967f390f19509b46ef0fd1eeef19093c027c0f91242ca57d171a8ca5bfdd658d"),
        wty("fr", "en", "", 11_171_590L, "7ce164c86d0ad613d55f1397766ca206e9898099125d13b7c14222b2a05bf8a7"),
        wty("de", "en", "", 17_318_061L, "a9af3cc38777c8ec77c5dccc85883745a0268b0a9577c5c5eded25aa9396079d"),
        wty("it", "en", "", 17_357_566L, "f7d92e821cd87f759c381f232ca1ff83151f59062b80a5d89a1323d13cddef71"),
        wty("pt", "en", "", 11_427_166L, "90c8e8fe98818163c21ea84ac4dbc8683395c8b696b312054744e5739bfe8ee8"),
        wty("nl", "en", "", 8_683_630L, "68e275d9d6bfecf32fe9e5dfda28ac6fee8e33ea9f32eefa8e49ef9c3a3d5456"),
        wty("hu", "en", "", 13_131_936L, "c0bfdb9f22de7e3316a76134b2221f148baa69a9cc34c4337a2f007b34792ee5"),
        wty("pl", "en", "", 21_982_295L, "ec819a7fe4866711a4e4887a691921fa8547d830025d8811ca3d2c4d4bdc06fc"),
        wty("tr", "en", "", 17_549_650L, "7eff34c1a3c0269d084040fd01774531c148c30922d21ff7697f300c69be1794"),
        wty("vi", "en", "", 4_376_918L, "ee0015f2ac1384f0a644c1eb12c10ff667eabedcadf889101713732ebc4d1910"),
        wty("id", "en", "", 4_036_603L, "a2570c9ecdb93f8c8a9092b90ee3d9184ccfdc0c21b1068ed61aac7e194318e1"),
        wty("hi", "en", "", 5_602_889L, "9d14968545864544611edc270c385ccfdc86f4f7daa21f5fa9a9598a60808161"),
        wty("en", "fr", "", 8_479_237L, "4cffe210c66826d201ae7b8182064c4163b743f6e8f4401293dc1dfe3e02f382"),
        wty("en", "ko", "-gloss", 1_126_763L, "1ff2245e79d8caeb597a000819c2798473ce47a6c9ff339a440efb067f122c58"),
        wty("en", "ja", "-gloss", 1_749_756L, "03a8eb32545dcf9efec61cc89e085f086c5a0159910d8cf5a1c9479635d9c265"),
        wty("en", "zh", "-gloss", 104_302L, "be8e1f209254bdd1db6be5a5cf6dce18e188c744df47a87e171c01898fa3ee57"),
        wty("en", "es", "-gloss", 2_896_357L, "141b8c6dfc3b7c82322aa76815bd1ca548f01ff7b21ca2f5a15496d59cf7f53c"),
        wty("en", "fr", "-gloss", 3_000_666L, "b78a9f70087dd5c51e4213cc66a51f1426f16ead0e986b34ddca546a25f8ada3"),
        wty("en", "de", "-gloss", 3_325_391L, "7fa65bb720cd3b846349f96891c26db7ddfa53c50d15e55d55117ef5c104345d"),
        wty("en", "it", "-gloss", 2_144_622L, "7034d86a937f7a4e1232ca398d13c358d80568116385b7293d8bcbb7dd8c586b"),
        wty("en", "pt", "-gloss", 2_337_658L, "ae110eb6173d2e149d0fd3715c7f659302e54d4dec0e18e5003dae6f7a29f8d4"),
        wty("en", "nl", "-gloss", 1_829_642L, "41275b2696087f19e9e6982a7b6350bd44eb9f5cc01ac9652ec49969ceb9bae8"),
        wty("en", "hu", "-gloss", 1_820_115L, "4db9d5542afa405dceceb2ca441ad2f7d4f9ae63e5a192e68a67f940db52a62e"),
        wty("en", "pl", "-gloss", 2_914_586L, "727c810b457dc46feeeb287ce458a8b796a512a9a36805ce8002bdda21e20dd2"),
        wty("en", "tr", "-gloss", 1_160_393L, "b2a626f7f09f5828686bcf06f47ffe82245c8f8b51c2b3c8f45ee03989f1c42c"),
        wty("en", "vi", "-gloss", 732_713L, "ce9949e5b5bc1177fe3de220983870c068185dba1ec7ea1bed27e0b226b7c9a7"),
        wty("en", "id", "-gloss", 618_402L, "95c60c099961c01c29858c99332241012962189d03b8f3ad2966e256574fb0e6"),
        wty("en", "hi", "-gloss", 816_786L, "00db0e76a85c98328d08fb57fc37fad7aa9e272b14ebcfe464dded2941231fb5"),
    ).associateBy { it.name }

    /**
     * Every language has a good dictionary with English meanings, while most other pairs are tiny. So only
     * English, which has translation lists for every language, gets its own dictionary per explanation language.
     */
    fun packFor(learned: Language, explain: Language): DictionaryPack = when {
        learned != Language.ENGLISH || explain == Language.ENGLISH -> DictionaryPack(
            id = "${learned.code}-en",
            meaningsIn = Language.ENGLISH,
            archives = listOf(DictionaryArchive(file("wty-${learned.code}-en.zip"))),
        )

        else -> DictionaryPack(
            id = "en-${explain.code}",
            meaningsIn = explain,
            archives = listOf(
                DictionaryArchive(file("wty-en-${explain.code}-gloss.zip")),
                // The translation lists have no inflected forms ("went"); the French edition lists them.
                DictionaryArchive(file("wty-en-fr.zip"), entries = false),
            ),
        )
    }

    private fun file(name: String): RemoteFile = files.getValue(name)

    private fun wty(source: String, target: String, suffix: String, bytes: Long, sha256: String): RemoteFile {
        val name = "wty-$source-$target$suffix.zip"
        return RemoteFile(name, "$BASE_URL/$source/$target/$name", bytes, sha256)
    }
}
