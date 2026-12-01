package dev.youdroid.mobideck.domain.remote

/** PROTOCOL.md v1.4 profiles: the desktop's decks; the active one is global to the desktop. */
data class DeckProfileSummary(val id: String, val name: String)

data class DeckProfiles(val activeId: String, val profiles: List<DeckProfileSummary>) {
    val active: DeckProfileSummary? get() = profiles.firstOrNull { it.id == activeId }
}
