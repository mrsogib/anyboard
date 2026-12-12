package com.anyapps.anyboard

/** glyph = what you get, example = a word using it, how = what to press. ⇧ = Shift, G = the hasant key. */
class KmRow(val glyph: String, val example: String, val how: String)

object KeyMap {
    const val avroTip = "Type the English letters in order. Two letters in a row join; a small \"o\" between them keeps them apart (apnader / aponader). Capital letters matter (T, D, N, S, R, Y, G, J…). Tap the left word in the suggestion bar to keep the English letters."
    const val bijoyTip = "Press the keys in order. G is the hasant (্) key. ⇧ means hold Shift for that key. Hold a key for more letters."

    val avroMarks = listOf(
        KmRow("ং  ঃ  ঁ", "বাংলা  দুঃখ  চাঁদ", "type ng   :   C   (bangla, du:kh, caCd)"),
        KmRow("ৎ", "উৎস", "type t_  or  Tt   (ut_s)"),
        KmRow("ঋ  ৃ", "কৃষ্ণ", "type rri  or  q"),
        KmRow("ড়  ঢ়  য়", "বড়  দয়া", "type R   Rh   y"),
        KmRow("ঙ  ঞ", "অঙ্ক", "type Ng or G   /   NG or J"),
        KmRow("ট ঠ ড ঢ ণ", "টাকা", "type T  Th  D  Dh  N"),
        KmRow("ষ  শ  স", "ষষ্ঠ", "type S   sh   s"),
        KmRow("য", "যাই", "type z  or  Y"),
        KmRow("ফ  ভ", "ফল  ভাত", "type f or ph   /   bh or v"),
        KmRow("অ  আ  ই  ঈ", "আমি  ঈদ", "type o   a or A   i   ii or ee or I"),
        KmRow("উ  ঊ  ঋ", "উট  ঊষা", "type u   uu or U   rri or q"),
        KmRow("এ  ঐ  ও  ঔ", "ঐ  ওকে", "type e   OI or E   O or oo   OU or w"),
        KmRow("ই  উ (always the full vowel)", "ইট", "type _i  or  #i   _u  or  #u  after a letter"),
        KmRow("০-৯", "১২৩", "the number keys"),
        KmRow("।", "বাক্য।", "the dot key in Avro mode")
    )

    val avroJoint = listOf(
        KmRow("ক্ষ", "রক্ষা", "rokSa   (k + S)"),
        KmRow("ক্স", "বক্স", "box   (x = ক্স)"),
        KmRow("জ্ঞ", "বিজ্ঞান", "bijNGan   (j + NG)"),
        KmRow("ঞ্চ  ঞ্জ", "পঞ্চ  অঞ্জন", "poNGco   oNGjon"),
        KmRow("ঙ্ক  ঙ্গ", "অঙ্ক  সঙ্গ", "oNgko   soNggo"),
        KmRow("ক্ত", "শক্ত", "shokto"),
        KmRow("ন্ত  ন্ত্র", "শান্তি  মন্ত্র", "shanti   montro"),
        KmRow("ন্দ  ন্ধ", "ছন্দ  বন্ধু", "chondo   bondhu"),
        KmRow("ম্ব  দ্ব  শ্ব", "লম্বা  দ্বার  বিশ্বাস", "lomba   dbar   bishbas   (ব-ফলা is b)"),
        KmRow("ম্প  প্র", "অসাম্প্রদায়িক", "osamprodayik   (র-ফলা is r)"),
        KmRow("ব্য  ত্য", "ব্যাকরন  সত্য", "bYakoron or bzakoron   sotzo   (য-ফলা is Y or z)"),
        KmRow("র্য  র্ম", "অমর্যাদা  ধর্ম", "omorzada   dhormo   (রেফ: r before a letter)"),
        KmRow("হ্ব  হ্ম  হ্ন", "জিহ্বা  ব্রাহ্মণ  চিহ্ন", "jihba   brahmoN   cihno"),
        KmRow("স্থ  স্ক", "স্থান  স্কুল", "sthan   skul"),
        KmRow("ষ্ণ  ষ্ট  ণ্ড", "কৃষ্ণ  কষ্ট  দণ্ড", "krriSNo   koSTo   doNDo"),
        KmRow("আপ্নাদের / আপনাদের", "আপ্নাদের  আপনাদের", "apnader   aponader   (an o between two letters keeps them apart)"),
        KmRow("a long word", "কিংকর্তব্যবিমূঢ়", "kingkortobYobimuuRh")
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
