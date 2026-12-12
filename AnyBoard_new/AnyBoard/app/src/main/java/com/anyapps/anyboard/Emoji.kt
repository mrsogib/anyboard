package com.anyapps.anyboard

/** Only these emojis are offered (one plain plate, no category names). */
object Emoji {
    val all: List<String> = ("😃 😁 😆 😅 🤣 😊 🙂 🙃 😉 😌 😍 😘 😙 😋 😜 😝 🤭 🤫 🤨 🤐 😐 😑 😶 😒 😬 🙄 🤥 😴 😷 😡 🤬 😤 🥱 😫 😢 😥 😓 😣 😖 😳 😎 🤓 🥶 🧐 🙁 😟 😯 😧 " +
        "👍 👎 👌 ✌\uFE0F 👈 👉 🖐\uFE0F 🤏 👊 🤜 🤲 🤝 ✍\uFE0F").split(' ').distinct()
}
