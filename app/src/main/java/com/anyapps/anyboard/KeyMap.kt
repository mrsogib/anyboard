package com.anyapps.anyboard

/** glyph = what you get, example = a word using it, how = what to press. ⇧ = Shift, G = the hasant key. */
class KmRow(val glyph: String, val example: String, val how: String)

object KeyMap {
    const val avroTip = "Type the English letters in order. A small \"o\" between two letters stops them from joining. Capital letters matter (T, D, N, Sh…)."
    const val bijoyTip = "Press the keys in order. G is the hasant (্) key. ⇧ means hold Shift for that key. Hold a key for more letters."

    val avroMarks = listOf(
        KmRow("ং", "বাংলা", "type ng"),
        KmRow("ঁ", "চাঁদ", "hold N and slide to ঁ  (type ca, hold N, then d)"),
        KmRow("ঃ", "দুঃখ", "hold N and slide to ঃ"),
        KmRow("ৎ", "উৎস", "hold T and slide to ৎ"),
        KmRow("ঋ  ৃ", "কৃষ্ণ", "type rri   (or hold R)"),
        KmRow("ড়  ঢ়", "বড়", "type R  /  Rh   (or hold R)"),
        KmRow("য়", "দয়া", "type y   (or hold Y)"),
        KmRow("ঙ  ঞ", "অঙ্ক", "type Ng  /  NG   (capital N)"),
        KmRow("ট ঠ ড ঢ ণ", "টাকা", "type T  Th  D  Dh  N"),
        KmRow("ষ  শ", "ষষ্ঠ", "type Sh  /  sh (or S)"),
        KmRow("ঈ  ঊ  ও  ঐ  ঔ", "ঈদ", "type I  U  O  OI  OU"),
        KmRow("।", "বাক্য।", "the dot key in Avro mode")
    )

    val avroJoint = listOf(
        KmRow("ক্ষ", "রক্ষা", "rokkha   (kkh)"),
        KmRow("জ্ঞ", "বিজ্ঞান", "biggan   (gg)"),
        KmRow("ঞ্চ", "পঞ্চ", "poNGco"),
        KmRow("ঞ্জ", "অঞ্জন", "oNGjon"),
        KmRow("ঙ্ক", "অঙ্ক", "oNgko"),
        KmRow("ঙ্গ", "সঙ্গ", "soNggo"),
        KmRow("ক্ত", "শক্ত", "shokto"),
        KmRow("ন্ত  ন্ত্র", "শান্তি  মন্ত্র", "shanti   montro"),
        KmRow("ন্দ  ন্ধ", "ছন্দ  বন্ধু", "chondo   bondhu"),
        KmRow("ম্ব", "লম্বা", "lomba"),
        KmRow("দ্ধ", "বুদ্ধ", "buddho"),
        KmRow("স্থ  স্ক", "স্থান  স্কুল", "sthan   skul"),
        KmRow("শ্ব  দ্ব", "বিশ্বাস  দ্বার", "bishwas   dwar   (w after a letter makes ্ব)"),
        KmRow("হ্ম", "ব্রাহ্মণ", "brahmoN   (o stops ম+ণ from joining)"),
        KmRow("ত্ম", "আত্মা", "atma"),
        KmRow("ত্য", "সত্য", "sotzo   (z after a letter makes ্য)"),
        KmRow("ক্র", "ক্রম", "krom   (r after a letter makes ্র)"),
        KmRow("র্ম", "ধর্ম", "dhormo   (r before a letter makes the top र्)"),
        KmRow("ষ্ণ", "কৃষ্ণ", "krriShNo"),
        KmRow("হ্ন", "চিহ্ন", "cihno"),
        KmRow("শ্র  শ্ন", "শ্রী  প্রশ্ন", "shrI   proshno"),
        KmRow("ষ্ট  ণ্ড", "কষ্ট  দণ্ড", "koShto   doNDo")
    )

    val bijoyMarks = listOf(
        KmRow("ং", "বাংলা", "⇧Q"),
        KmRow("ঁ  ঃ  ৎ", "চাঁদ  দুঃখ  উৎস", "ঁ: Shift, then hold ন (ণ) or hold 7 (&).  ঃ: hold ঙ.  ৎ: hold ত"),
        KmRow("্ then a vowel key", "ইট", "tap ্ once: the vowel keys show the full vowels (আ ই ঈ উ ঊ ঋ এ ঐ), ও shows ো"),
        KmRow("আ  অ", "আম", "hold F (া) for আ,  ⇧F for অ"),
        KmRow("ই  ঈ", "ইট", "hold D (ি)"),
        KmRow("উ  ঊ", "উট", "hold S (ু)"),
        KmRow("ঋ  এ  ঐ  ঔ", "ঋণ", "hold A (ৃ)"),
        KmRow("ড়  ঢ়", "বড়", "P  /  ⇧P"),
        KmRow("য়", "দয়া", "⇧W"),
        KmRow("র্ (top)", "ধর্ম", "⇧A, then the letter"),
        KmRow("্র  ্য", "ক্র  ত্য", "Z  /  ⇧Z  (after a letter)"),
        KmRow("্ (hasant)", "—", "G"),
        KmRow("।", "বাক্য।", "⇧G")
    )

    val bijoyJoint = listOf(
        KmRow("ক্ষ", "রক্ষা", "J  G  ⇧N"),
        KmRow("জ্ঞ", "বিজ্ঞান", "U  G  ⇧I"),
        KmRow("ঞ্চ", "পঞ্চ", "⇧I  G  Y"),
        KmRow("ঞ্জ", "অঞ্জন", "⇧I  G  U"),
        KmRow("ঙ্ক", "অঙ্ক", "Q  G  J"),
        KmRow("ঙ্গ", "সঙ্গ", "Q  G  O"),
        KmRow("ক্ত", "শক্ত", "J  G  K"),
        KmRow("ন্ত  ন্ত্র", "শান্তি  মন্ত্র", "B  G  K     B  G  K  G  V"),
        KmRow("ন্দ  ন্ধ", "ছন্দ  বন্ধু", "B  G  L     B  G  ⇧L"),
        KmRow("ম্ব", "লম্বা", "M  G  H"),
        KmRow("দ্ধ  দ্ব", "বুদ্ধ  দ্বার", "L  G  ⇧L     L  G  H"),
        KmRow("স্থ  স্ক", "স্থান  স্কুল", "N  G  ⇧K     N  G  J"),
        KmRow("শ্ব", "বিশ্বাস", "⇧M  G  H"),
        KmRow("হ্ম", "ব্রাহ্মণ", "H G V F I G M ⇧B   (full word ব্রাহ্মণ)"),
        KmRow("ত্ম", "আত্মা", "K  G  M"),
        KmRow("ত্য", "সত্য", "K  ⇧Z"),
        KmRow("ক্র", "ক্রম", "J  Z"),
        KmRow("শ্র", "শ্রী", "⇧M  Z"),
        KmRow("র্ম", "ধর্ম", "⇧L  ⇧A  M"),
        KmRow("ষ্ণ", "কৃষ্ণ", "J  A  ⇧N  G  ⇧B"),
        KmRow("হ্ন", "চিহ্ন", "Y  D  I  G  B"),
        KmRow("ষ্ট  ণ্ড", "কষ্ট  দণ্ড", "J ⇧N G T     ⇧B G E"),
        KmRow("প্র  শ্ন", "প্রশ্ন", "R  Z  ⇧M  G  B")
    )
}
