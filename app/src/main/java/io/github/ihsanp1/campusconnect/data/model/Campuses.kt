package io.github.ihsanp1.campusconnect.data.model

/**
 * A campus the app knows about. [id] is what gets written to Firestore as
 * `universityId`, so it must stay stable — renaming one orphans every post and
 * group already stored under the old value.
 */
data class Campus(
    val id: String,
    val displayName: String,
    val emoji: String
) {
    /** Combined form for pickers, e.g. "🎓 Universitas Indonesia". */
    val label: String get() = "$emoji $displayName"
}

/**
 * The single source of truth for the campus list.
 *
 * The registration form and the feed each used to keep their own copy, and they had
 * drifted: the feed listed eleven campuses, the form only nine. Students at the two
 * missing campuses could browse a feed they could never sign up for.
 */
object Campuses {

    val ALL: List<Campus> = listOf(
        Campus("UI", "Universitas Indonesia", "🎓"),
        Campus("ITB", "Institut Teknologi Bandung", "🏗️"),
        Campus("UGM", "Universitas Gadjah Mada", "⚡"),
        Campus("IPB", "IPB University", "🌾"),
        Campus("UNAIR", "Universitas Airlangga", "🏥"),
        Campus("ITS", "Institut Teknologi Sepuluh Nopember", "🚀"),
        Campus("UNDIP", "Universitas Diponegoro", "📚"),
        Campus("UNPAD", "Universitas Padjadjaran", "🌟"),
        Campus("TELKOMU", "Telkom University", "📡"),
        Campus("PU", "President University", "🏛️"),
        Campus("UNSRI", "Universitas Sriwijaya", "🌊")
    )

    /** Campus ids only, for the feed's campus switcher. */
    val IDS: List<String> = ALL.map { it.id }

    fun findById(id: String): Campus? = ALL.firstOrNull { it.id == id }

    /** Matches on either the code or the display name, for the searchable picker. */
    fun search(query: String): List<Campus> =
        if (query.isBlank()) {
            ALL
        } else {
            ALL.filter {
                it.displayName.contains(query, ignoreCase = true) ||
                    it.id.contains(query, ignoreCase = true)
            }
        }
}
