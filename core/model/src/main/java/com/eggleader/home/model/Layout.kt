package com.eggleader.home.model

data class HomeCard(val id: String, val compact: Boolean = false, val hidden: Boolean = false)

data class CardLayout(val revision: Int, val cards: List<HomeCard>, val local: Boolean = false) {
    fun normalize(): CardLayout {
        val all =
            cards.distinctBy { it.id } + defaults.filter { next -> cards.none { it.id == next.id } }
        return copy(cards = all)
    }

    fun move(from: String, offset: Int): CardLayout {
        val index = cards.indexOfFirst { it.id == from }
        if (index < 0) return this
        val reordered = cards.toMutableList()
        reordered.add((index + offset).coerceIn(cards.indices), reordered.removeAt(index))
        return copy(cards = reordered)
    }

    fun edit(card: HomeCard) = copy(cards = cards.map { if (it.id == card.id) card else it })

    companion object {
        val defaults =
            listOf(
                    "attention",
                    "shortcuts",
                    "continue",
                    "downloads",
                    "recent",
                    "music",
                    "ai-hub",
                    "sites-ops",
                    "media",
                    "docker",
                    "tasks",
                )
                .map { HomeCard(it) }
        val initial = CardLayout(0, defaults)
    }
}

data class ConnectionState(
    val active: String,
    val note: String,
    val secondary: Boolean = false,
    val checked: Long = 0,
)

data class Delta(val cursor: String, val more: Boolean, val entries: List<Revision>)

data class Revision(val id: Long, val version: String, val deleted: Boolean, val card: Row? = null)
