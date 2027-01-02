package com.zahid.voice

/**
 * Tiny on-device word suggestions for the LtsEBD keyboard.
 *
 * Three curated frequency-ordered vocabularies (common Bengali words incl.
 * verb forms, common English words, and common German words). Suggestions are prefix completions first, then
 * one-edit-distance neighbours (substitution / insertion / deletion /
 * adjacent transposition) — computed on UTF-16 units, which is exact for
 * the BMP Bengali block these words use.
 *
 * The strip in [VoiceKeyboardService] reads the word before the cursor,
 * shows up to 3 candidates; tapping one replaces that word. Autocorrect
 * (on Space) only fires for length >= 4 words with a one-edit neighbour
 * that is not already a dictionary word.
 */
object SuggestionEngine {

    private const val BENGALI_RAW =
        "আমি আপনি তিনি সে তারা আমরা তুমি তোমরা ও উনি ইনি এরা ওরা আমার আপনার তার তাদের আমাদের তোমার তোমাদের এর ওর এই সেই কোন কোনো সব সবাই সবার অন্য আর এবং কিন্তু অথবা যদি তবে কারণ তাই জন্য সাথে সঙ্গে থেকে পর্যন্ত মধ্যে ভিতরে উপর নিচে সামনে পিছনে আজ কাল আজকে কালকে গত আগামী এখন তখন পরে আগে সবসময় প্রায় অনেক কিছু কেউ কাউকে না হ্যাঁ কেন কবে কোথায় কখন কী কিসের কার কীভাবে কেমন কত এটা ওটা এগুলো ওগুলো যেটা সেটা যারা যেখানে সেখানে এখানে ওখানে বাইরে কাছে দূরে বেশি কম খুব ভালোভাবে আস্তে ধীরে দ্রুত তাড়াতাড়ি আবার আবারও মাত্র শুধু কেবল এমন তেমন যেমন যখন যদিও তবুও যাতে যেন পর্যন্ত ছাড়া ছাড়াই আগে পরে মধ্যে দিয়ে মাধ্যমে অনুযায়ী অনুসারে হিসাবে হিসেবে বরাবর কাছাকাছি বিপরীতে পক্ষে বিরুদ্ধে ব্যতীত ব্যতিরেকে সহ সমেত যুক্ত বিহীন মুক্ত বাংলাদেশ ঢাকা কলকাতা গ্রাম শহর বাড়ি ঘর স্কুল কলেজ বিশ্ববিদ্যালয় শিক্ষক শিক্ষার্থী ছাত্র ছাত্রী বন্ধু পরিবার বাবা মা ভাই বোন দাদা দিদি চাচা চাচি মামা মামি খালা খালু দাদু দাদি নানু নানি ছেলে মেয়ে মানুষ লোক লোকজন জনগণ সরকার দেশ জাতি সমাজ ভাষা বাংলা ইংরেজি বই খাতা কলম পেন্সিল মোবাইল ফোন কম্পিউটার ল্যাপটপ ইন্টারনেট অ্যাপ মেসেজ বার্তা চিঠি কাগজ ছবি ভিডিও গান সিনেমা খেলা ক্রিকেট ফুটবল রাস্তা গাড়ি বাস ট্রেন রিকশা বিমান নৌকা নদী সাগর সমুদ্র পাহাড় পর্বত বাজার দোকান হাট মসজিদ মন্দির হাসপাতাল ডাক্তার ওষুধ রোগী রোগ খাবার ভাত ডাল মাছ মাংস সবজি ফল আম কাঁঠাল কলা লিচু পানি চা কফি দুধ ডিম রুটি বিস্কুট মিষ্টি টাকা পয়সা দাম দোকানদার ক্রেতা বিক্রেতা কাজ চাকরি ব্যবসা অফিস কারখানা শ্রমিক কৃষক কৃষি জমি ধান গরু ছাগল মুরগি হাঁস মাছ পুকুর মাঠ বাগান ফুল গাছ মাটি আকাশ সূর্য চাঁদ তারা মেঘ বৃষ্টি বন্যা ঝড় বাতাস রোদ ছায়া সকাল বিকাল সন্ধ্যা দুপুর রাত মধ্যরাত ভোর দিন সপ্তাহ মাস বছর যুগ ঘণ্টা মিনিট সেকেন্ড সময় সময়ের মুহূর্ত জন্মদিন ছুটি উৎসব ঈদ পূজা বিয়ে জন্ম মৃত্যু জীবন মানুষের শিশু শিশুর যুবক যুবতী বৃদ্ধ বৃদ্ধা মহিলা পুরুষ নারী মেয়ে ছেলেরা মেয়েরা সবাই ভালো খারাপ বড় ছোট নতুন পুরানো পুরনো সুন্দর অসুন্দর সহজ কঠিন শক্ত নরম গরম ঠান্ডা ভারী হালকা দ্রুত ধীর লম্বা খাটো মোটা চিকন পরিষ্কার ময়লা শক্তিশালী দুর্বল সুস্থ অসুস্থ ব্যস্ত মুক্ত একা একলা সত্য মিথ্যা আসল নকল দামি দামী সস্তা প্রথম দ্বিতীয় তৃতীয় শেষ প্রধান বিশেষ সাধারণ গুরুত্বপূর্ণ প্রয়োজনীয় সম্ভব অসম্ভব নিশ্চিত খুশি দুঃখিত রাগী ক্লান্ত ক্ষুধার্ত প্রস্তুত তৈরি সতর্ক সাবধান সচেতন পরিচিত অপরিচিত আপন পর কাছের দূরের নিজের অন্যের সবার সকল প্রতিটি প্রত্যেক সমস্ত পুরো অংশ খণ্ড টুকরা স্তূপ সারি দল দলেরা দলবল কথা কথোপকথন আলোচনা আলাপ বক্তব্য ভাষণ বক্তৃতা প্রশ্ন উত্তর সমস্যা সমাধান ঘটনা খবর সংবাদ তথ্য ইতিহাস ভূগোল বিজ্ঞান সাহিত্য কবিতা গল্প উপন্যাস নাটক প্রবন্ধ রচনা পত্রিকা পত্র পত্রের সংবাদপত্র টিভি টেলিভিশন রেডিও পত্রপত্রিকা আছে আছি আছো আছেন ছিল ছিলাম ছিলে ছিলেন হয় হব হবে হচ্ছি হচ্ছে হন হই হয়েছি হয়েছে হয়েছিলেন করেন করে করছি করছে করলাম করলে করলেন করল করা করব করবে করেছি করেছে করতে দিয়ে দিই দিচ্ছি দিচ্ছে দেও দাও দিলাম দিলে দিলেন দিল দিতে দেওয়া দেব দেবে নিই নিচ্ছি নিচ্ছে নিলাম নিলে নিলেন নিয়ে নিতে নেওয়া নেব নেবে যাই যাচ্ছি যাচ্ছে যাচ্ছ যান যাবে গেলাম গেলে গেলেন গিয়ে যাওয়া গেল গেছে আসি আসছি আসছে আসো আসুন আসবে এলাম এলে এলেন এসে আসতে আসা দেখি দেখছি দেখছে দেখো দেখুন দেখলাম দেখলে দেখলেন দেখে দেখতে দেখা শুনি শুনছি শুনছে শোনো শুনুন শুনলাম শুনলে শুনলেন শুনে শুনতে শোনা জানি জানছি জানছে জানো জানুন জানলাম জানলে জানলেন জেনে জানতে জানা বুঝি বুঝছি বুঝছে বোঝো বুঝুন বুঝলাম বুঝলে বুঝলেন বুঝে বুঝতে বোঝা বলি বলছি বলছে বলো বলুন বললাম বললে বললেন বলে বলতে বলা পারি পারছি পারছে পারো পারেন পারলাম পারলে পারলেন পেরে পারতে চাই চাচ্ছি চাচ্ছে চাও চান চাইলাম চাইলে চাইলেন চেয়ে চাইতে লিখি লিখছি লিখছে লেখো লিখুন লিখলাম লিখলে লিখলেন লিখে লিখতে লেখা পড়ি পড়ছি পড়ছে পড়ো পড়ুন পড়লাম পড়লে পড়লেন পড়ে পড়তে পড়া খাই খাচ্ছি খাচ্ছে খাও খান খেলাম খেলে খেলেন খেয়ে খেতে খাওয়া ঘুমাই ঘুমাচ্ছি ঘুমাচ্ছে ঘুমাও ঘুমান ঘুমালাম ঘুমিয়ে ঘুমাতে ঘুমানো উঠি উঠছি উঠছে ওঠো উঠুন উঠলাম উঠে উঠতে ওঠা বসি বসছি বসছে বসো বসুন বসলাম বসে বসতে বসা দাঁড়াই দাঁড়াচ্ছি দাঁড়িয়ে দাঁড়াতে হাঁটি হাঁটছি হাঁটছে হাঁটো হাঁটুন হাঁটলাম হেঁটে হাঁটতে হাঁটা দৌড়াই দৌড়াচ্ছি দৌড়িয়ে ছুটি ছুটছি ছুটছে ছুটলাম ছুটে কাঁদি কাঁদছি কাঁদছে কাঁদো কাঁদুন কাঁদলাম কেঁদে কাঁদতে কান্না হাসি হাসছি হাসছে হাসো হাসুন হাসলাম হেসে হাসতে হাসা ভালোবাসি ভালোবাসে ভালোবাসো ভালোবাসুন ভালোবাসলাম ভালোবেসে ঘৃণা করি লাগে লাগল লাগবে লাগছে লাগানো মনে পড়ে মনে হচ্ছে ভুলে গেছি ভুলেছি ভুলে ভুলতে পাঠাই পাঠাচ্ছি পাঠালাম পাঠিয়ে পাঠাতে পাঠানো পাঠান পাঠিয়ে দিই নিয়ে আসি নিয়ে যাই রাখি রাখছি রাখছে রাখো রাখুন রাখলাম রেখে রাখতে কেনা কিনি কিনছি কিনছে কেনো কিনুন কিনলাম কিনে কিনতে বিক্রি করি বিক্রি করে বেচি বেচছে বেচলাম বেচে টাকা দিই টাকা নিই ধার দিই ঋণ পরিশোধ করি অপেক্ষা করি অপেক্ষা করছি অপেক্ষা করো অপেক্ষা করুন অপেক্ষা করলাম অপেক্ষা করে শুরু করি শুরু করছি শুরু করেছে শুরু করলাম শুরু করে শুরুতে শেষ করি শেষ করছি শেষ করেছে শেষ করলাম শেষ করে ধন্যবাদ স্বাগতম শুভেচ্ছা অভিনন্দন দুঃখিত ক্ষমা করবেন অনুগ্রহ করে দয়া করে নমস্কার সালাম আসসালামু আলাইকুম কেমন আছেন কেমন আছে ভালো আছি ভালো আছে ভালো থাকুন ভালো থাকবেন সুস্থ থাকুন বাড়ির মানুষের লোকের কাজের সময়ের দিনের রাতের সকালের বিকালের সন্ধ্যার আজকের কালকের টাকার পানির খাবারের বইয়ের স্কুলের বাড়িতে ঘরে ঘরেই বাইরে ভিতরে কাছে গিয়ে এসে থেকে পর্যন্ত মধ্যে উপর নিচে সামনে পেছনে ডানে বামে উত্তরে দক্ষিণে পূর্বে পশ্চিমে সেখানে এখানে ওখানে যেখানে কখনো কখনও প্রায়ই সবসময় মাঝে মাঝে মাঝেমাঝে হঠাৎ হঠাৎই আবার আবারো পুনরায় প্রথমে প্রথমত দ্বিতীয়ত শেষে শেষপর্যন্ত অবশেষে অবশ্যই নিশ্চয়ই হয়ত হয়তো সম্ভবত আসলে মূলত সাধারণত বিশেষত স্বাভাবিকভাবে সত্যিই সত্যিকারের সত্যিকার অর্থে"

    private const val ENGLISH_RAW =
        "the of and a an to in is are was were be been being am do does did have has had will would shall should can could may might must i you he she it we they me him her us them my your his its our their this that these those there here where when why how what which who whom whose whatever whoever whenever wherever however therefore moreover nevertheless otherwise instead also too very quite rather just only even still already yet ever never always often sometimes usually generally really actually finally recently probably perhaps maybe almost nearly mainly mainly mostly especially particularly certainly definitely surely probably perhaps yes no not okay ok please thank thanks sorry hello hi good morning afternoon evening night welcome goodbye bye see you later tomorrow today yesterday now then later soon early late before after above below under over between among through during without within along across behind beyond plus except but or nor for so yet both either neither each every all any some none one two three first second third new old big small long short high low great little own other same different young early hard easy important public private strong weak free full sure certain clear special able ready fine happy sad angry tired hungry busy safe healthy sick dead alive beautiful pretty poor rich kind friendly serious funny true false right wrong correct sure ready available hello phone message call text email whatsapp facebook internet photo video song movie music book school college university teacher student friend family father mother brother sister son daughter child baby man woman boy girl people person human country city village home house room door window table chair bed kitchen garden market shop store road street car bus train rickshaw bicycle boat plane ship river sea mountain rain cloud sun moon star sky earth water food rice fish meat vegetable fruit mango banana milk tea coffee bread egg money price cost price work job business office factory farmer doctor engineer lawyer teacher driver worker service help support question answer problem story news information history language bangla english word words sentence letter letters paper pen pencil mobile computer laptop app application picture image picture name number address phone number time day days week month months year years hour hours minute minutes second today tomorrow yesterday morning afternoon evening night time weather hot cold warm cool heavy light fast slow easy difficult hard simple strong weak happy sad good bad great small big long short high low young old new different same important public private main special common general first last next previous other another more most less least many much few little some any every each all both few several own certain sure available ready able free full true false real right wrong correct wrong good morning please thank thanks sorry yes no ok hello hi welcome goodbye"

    private const val GERMAN_RAW =
        "der die das und oder aber denn ich du er sie es wir ihr sie mich dich sich uns euch mein dein sein ihr unser euer kein keine ist sind war waren bin bist seid habe hast hat haben hatte wird werden kann können muss müssen soll sollen will wollen möchte möchten mag magst mögen brauche brauchst braucht brauchen weiß weißt weiß wissen denke denkst denkt denken glaube glaubt hofft hoffen hoffe warte wartet warten gehe gehst geht gehen komme kommst kommt kommen sehe siehst sieht sehen höre hörst hört hören sage sagst sagt sagen mache machst macht machen gebe gibst gibt geben nehme nimmst nimmt nehmen kaufe kaufst kauft kaufen verkaufe verkauft verkaufen arbeite arbeitest arbeitet arbeiten wohne wohnst wohnt wohnen lebe lebst lebt leben lerne lernst lernt lernen spiele spielst spielt spielen lese liest lesen schreibe schreibst schreibt schreiben fahre fährst fährt fahren laufe läufst läuft laufen esse isst essen trinke trinkst trinkt trinken schlafe schläfst schläft schlafen stehe steht stehen sitze sitzt sitzen liege liegt liegen lache lacht lachen weine weint weinen liebe liebt lieben hasse hasst hassen suche sucht suchen finde findet finden beginne beginnt beginnen ende endet enden fange fängt fangen bleibe bleibt bleiben laufe renne rennt laufen springe springt spielen rufe ruft rufen antworte antwortet antworten frage fragt fragen erzähle erzählt erzählen erkläre erklärt erklären beschreibe beschreibt beschreiben übersetze übersetzt übersetzen danke bitte ja nein nicht auch nur schon noch immer nie oft manchmal selten heute morgen gestern jetzt dann später früher bald gleich sofort gerade erst bereits endlich vielleicht wahrscheinlich sicher natürlich wirklich eigentlich besonders vor allem zum beispiel und so weiter Haus Schule Arbeit Zeit Tag Nacht Woche Monat Jahr Wasser Essen Brot Auto Zug Telefon Computer Internet Frau Mann Kind Mädchen Junge Freund Familie Vater Mutter Bruder Schwester Mensch Leute Land Stadt Dorf Straße Geschäft Markt Geld Preis Buch Brief Bild Foto Musik Film Spiel Wetter Regen Sonne Mond Sterne Himmel Berg Fluss Meer Baum Blume Garten Tier Hund Katze Vogel Fisch Arzt Krankenhaus Medikament Krankheit Schmerzen Kopf Herz Hand Auge Ohr Mund Nase Haar Körper Klasse Lehrer Schüler Universität Sprache Deutsch Englisch Wort Satz Frage Antwort Problem Geschichte Nachricht Information Beruf Firma Restaurant Hotel Bahnhof Flughafen Wetter Temperatur Sommer Winter Frühling Herbst Frühstück Mittag Abendessen Kaffee Tee Milch Zucker Salz Pfeffer Fleisch Fisch Gemüse Obst Apfel Banane Brot Kuchen gut schlecht groß klein neu alt schön schwer leicht einfach schwierig wichtig stark schwach warm kalt heiß langsam schnell lang kurz hoch tief voll leer frei sicher bereit glücklich traurig müde krank gesund hungrig durstig beschäftigt ruhig laut leise hell dunkel sauber dreckig teuer billig voll leer offen geschlossen richtig falsch wahr wichtig möglich unmöglich nötig unnötig klar deutlich genau besonders allgemein üblich erste zweite dritte letzte nächste vorherige andere weitere mehr weniger viele wenige manche jede jeder alle alles etwas nichts jemand niemand jeder einmal zweimal immer wieder zusammen allein miteinander füreinander gegeneinander ohne mit von zu bei nach vor über unter zwischen hinter neben an auf in aus durch für gegen um entlang bis seit während wegen trotz statt anstatt"

    /** Frequency-ordered vocabularies, de-duplicated preserving order. */
    val BENGALI: List<String> = dedupe(BENGALI_RAW)
    val ENGLISH: List<String> = dedupe(ENGLISH_RAW)
    val GERMAN: List<String> = dedupe(GERMAN_RAW)

    private fun dedupe(raw: String): List<String> =
        raw.split(' ').filter { it.isNotBlank() }.distinct()

    fun dictionary(lang: Lang): List<String> = when (lang) {
        Lang.BN -> BENGALI
        Lang.EN -> ENGLISH
        Lang.DE -> GERMAN
    }

    private fun normalize(word: String, lang: Lang): String =
        if (lang == Lang.BN) word.trim() else word.trim().lowercase()

    fun contains(word: String, lang: Lang): Boolean =
        dictionary(lang).contains(normalize(word, lang))

    /**
     * Up to [max] candidates for the (possibly incomplete) [word]:
     * prefix completions in frequency order, then one-edit neighbours.
     * An empty word yields the most frequent words (starter suggestions).
     */
    fun suggest(word: String, lang: Lang, max: Int = 3): List<String> {
        val dict = dictionary(lang)
        val w = normalize(word, lang)
        if (w.isEmpty()) return dict.take(max)
        val out = mutableListOf<String>()
        for (candidate in dict) {
            if (out.size >= max) break
            if (candidate != w && candidate.startsWith(w)) out.add(candidate)
        }
        if (out.size < max) {
            for (candidate in dict) {
                if (out.size >= max) break
                if (candidate != w && candidate !in out && withinOneEdit(w, candidate)) {
                    out.add(candidate)
                }
            }
        }
        return out
    }

    /** Best autocorrect candidate: first one-edit neighbour in frequency order, or null. */
    fun fuzzyBest(word: String, lang: Lang): String? {
        val w = normalize(word, lang)
        if (w.length < 4) return null
        return dictionary(lang).firstOrNull { it != w && withinOneEdit(w, it) }
    }

    /** True when [b] is [a] with one substitution, insertion, deletion, or adjacent swap. */
    fun withinOneEdit(a: String, b: String): Boolean {
        if (a == b) return true
        val la = a.length
        val lb = b.length
        if (kotlin.math.abs(la - lb) > 1) return false
        if (la == lb) {
            var diffs = 0
            var first = -1
            for (i in 0 until la) {
                if (a[i] != b[i]) {
                    diffs++
                    if (first < 0) first = i
                    if (diffs > 2) return false
                }
            }
            if (diffs == 1) return true
            // Adjacent transposition, e.g. " form" typed as "from".
            return diffs == 2 && first >= 0 && first + 1 < la &&
                a[first] == b[first + 1] && a[first + 1] == b[first]
        }
        // Lengths differ by one: a single skip in the longer string.
        val (longer, shorter) = if (la > lb) a to b else b to a
        var i = 0
        var j = 0
        var skipped = false
        while (i < longer.length && j < shorter.length) {
            if (longer[i] == shorter[j]) {
                i++
                j++
            } else {
                if (skipped) return false
                skipped = true
                i++
            }
        }
        return true
    }
}
