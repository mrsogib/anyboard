package com.anyapps.anyboard

/** Only these emojis are offered (one plain plate, no category names). */
object Emoji {
    val all: List<String> = ("😃 😁 😆 😅 🤣 😊 🙂 🙃 😉 😌 😍 😘 😙 😋 😜 😝 🤭 🤫 🤨 🤐 😐 😑 😶 😒 😬 🙄 🤥 😴 😷 😡 🤬 😤 🥱 😫 😢 😥 😓 😣 😖 😳 😎 🤓 🥶 🧐 🙁 😟 😯 😧 " +
        "👍 👎 👌 ✌\uFE0F 👈 👉 🖐\uFE0F 🤏 👊 🤜 🤲 🤝 ✍\uFE0F").split(' ').distinct()

    // ---------------------------------------------------------------- emoji suggestions
    // NEW [16 Dec 2026, owner request] OWNER REQUIREMENT [R22] (README, "Protected requirements"):
    //  WHAT: a word the user types (happy, funny, love, sad, tired, thanks ...) can bring up matching emojis in the suggestion bar.
    //        Only emojis that are in [all] (the emojis of the keyboard's own emoji plate) are ever suggested.
    //  HOW:  HINTS below is a list of "words -> emojis" lines. [suggest] looks the typed word up in an index built once from it.
    //        The words are English, Banglish (Bangla written in English letters) and Bangla, because the keyboard is used for all three
    //        (Avro / Bijoy deliver Bangla letters, so the Bangla words match there).
    //  WHY:  the owner wants feelings / situations to suggest an emoji, like Gboard, from the emojis the board already has.
    //  RULES: a word must match EXACTLY (so "hap" shows nothing, "happy" does); at most 3 emojis; the first emoji of a line is the best fit.
    //         To add a word or an emoji, add it to a line here. An emoji that is not in [all] is dropped by the code, never shown.
    //         Do not remove lines or change the matching without asking the owner.
    // Two lists. STRONG = words that name a feeling or a situation clearly (happy, funny, love, sad, tired, angry, cool, sick, scared,
    // surprised, party ...): they bring emojis while typing AND right after the space. WEAK = everyday words that only sometimes want an
    // emoji (ok, yes, no, hi, thanks, next, note, team, night ...): they bring emojis only WHILE the word is being typed, so the toolbar
    // icons are not pushed away after every "ok " or "thanks ".
    private val HINTS: List<Pair<String, String>> = listOf(
        "happy glad joy yay cheerful smile smiling pleased delighted excited wonderful khushi khusi hasi খুশি হাসি আনন্দ" to "😃 😊 😁",
        "funny lol lmao rofl haha hahaha hehe laugh laughing joke jokes hilarious comedy moja mojar মজা মজার মজাদার হাহা" to "😆 🤣 😅",
        "giggle giggles giggling chuckle sheepish" to "🤭 😆",
        "love loved loving lovely adore crush darling bhalobasha valobasha bhalobashi ভালোবাসা ভালোবাসি প্রেম" to "😍 😘",
        "beautiful pretty cute gorgeous handsome stunning sundor সুন্দর" to "😍 😊",
        "kiss kisses mwah xoxo চুমু" to "😘 😙",
        "sad unhappy cry crying tears upset depressed lonely heartbroken dukkho kosto কষ্ট দুঃখ কান্না" to "😢 😥 🙁",
        "sorry apologize apology regret sorrow দুঃখিত মাফ" to "😥 🙁",
        "tired sleepy sleep exhausted bored yawn yawning ghum klanto ঘুম ক্লান্ত" to "😴 🥱 😫",
        "angry mad furious annoyed rage irritated hate anger raag rag রাগ রাগী বিরক্ত" to "😡 🤬 😤",
        "cool awesome swag sunglasses chill boss legend fantastic" to "😎",
        "cold freezing winter frozen ঠান্ডা শীত" to "🥶",
        "sick ill fever mask covid flu cough unwell অসুস্থ জ্বর সর্দি" to "😷",
        "shy blush embarrassed embarrassing lajja লজ্জা" to "😳 😬",
        "awkward oops yikes cringe nervous" to "😬 😅",
        "secret shh shhh quiet silence silent hush whisper গোপন" to "🤫 🤐 😶",
        "wink flirt kidding naughty" to "😉 😜",
        "relieved relax relaxed calm phew peaceful শান্ত" to "😌",
        "silly crazy goofy playful tongue prank tease teasing" to "😜 😝",
        "yummy tasty delicious hungry yum খিদে ক্ষুধা" to "😋",
        "worried worry anxious concerned scared afraid fear fearful horror ভয় চিন্তা" to "😟 😧 😓",
        "surprised surprise shock shocked wow omg amazing unbelievable অবাক" to "😯 😳 😧",
        "sarcasm sarcastic irony" to "🙃",
        "pain hurt frustrated struggle struggling ouch pressure stress stressed" to "😣 😖 😫",
        "party celebrate celebration congrats congratulations birthday mubarak অভিনন্দন শুভেচ্ছা" to "😃 😁 👍"
    )

    private val HINTS_WEAK: List<Pair<String, String>> = listOf(
        "night" to "😴 🥱",
        "nerd smart study studying geek exam homework school book পড়া" to "🤓 🧐",
        "hmm hmmm doubt suspicious really seriously question wondering think thinking confused" to "🤨 🧐",
        "eyeroll whatever ugh boring annoying duh" to "🙄 😒",
        "food lunch dinner breakfast khabar খাবার" to "😋",
        "lie lying liar fake pinocchio মিথ্যা" to "🤥",
        "sweat hardwork effort busy" to "😓 😅",
        "ok okay fine perfect good agree agreed yes yeah approve approved like thumbs done sure accha acha ঠিক হ্যাঁ আচ্ছা" to "👍 👌",
        "no nope bad dislike disagree boo wrong না নাহ" to "👎",
        "peace victory yo" to "✌\uFE0F 😌",
        "deal agreement partner partnership handshake welcome together team friend friends bondhu বন্ধু" to "🤝",
        "thanks thank thankyou thx thanx please pray prayer blessed grateful dua pls plz dhonnobad dhonyobad ধন্যবাদ দোয়া শুকরিয়া" to "🤲 🤝",
        "fist punch power strong bump fight respect" to "👊 🤜",
        "write writing note notes sign signature author letter" to "✍\uFE0F",
        "tiny little small bit few slightly অল্প" to "🤏",
        "hi hello hey wave hola wait সালাম হ্যালো হাই" to "🖐\uFE0F",
        "next forward onward" to "👉",
        "previous earlier" to "👈",
        "neutral blank expressionless meh indifferent straight" to "😐 😑 😶",
        "nice pleasant polite morning" to "🙂 😊"
    )

    /** word -> its emojis (best first), only emojis that exist in [all]. Built once, the first time a word is looked up. */
    private val index: Map<String, List<String>> by lazy {
        val known = all.toSet()
        val m = LinkedHashMap<String, MutableList<String>>()
        for ((words, emojis) in HINTS + HINTS_WEAK) {
            val list = emojis.split(' ').filter { it in known }   // an emoji the board does not have is dropped here
            if (list.isEmpty()) continue
            for (w in words.split(' ')) {
                if (w.isEmpty()) continue
                val dst = m.getOrPut(w) { ArrayList() }
                for (e in list) if (e !in dst) dst.add(e)
            }
        }
        m
    }

    /** The words of the STRONG list: the only ones that may suggest right after the space. */
    private val strongWords: Set<String> by lazy { HINTS.flatMap { it.first.split(' ') }.filter { it.isNotEmpty() }.toSet() }

    /**
     * The emojis (at most 3, best first) for a word, or an empty list. [word] is matched in lower case, exactly.
     * [finished] = the word is already finished (a space was typed after it): then only STRONG words suggest.
     */
    fun suggest(word: String, finished: Boolean = false): List<String> {
        val w = word.lowercase()
        if (finished && w !in strongWords) return emptyList()
        return index[w]?.take(3) ?: emptyList()
    }
}
