package com.eggleader.home.model

import java.util.UUID

/** Only public MusicBrainz identifiers may cross from discovery to subscription. */
data class MusicIdentity(val kind: String, val mbid: String) {
    init {
        require(kind in kinds && UUID.fromString(mbid).toString() == mbid)
    }

    companion object {
        val kinds = setOf("artist", "recording", "release_group", "release")
    }
}

object MusicLibraryRoutes {
    const val capabilities = "music_subscriptions"
    const val appleFeature = "music_apple"
    const val apple = "music/apple"
    val applePosts = setOf("$apple/handoff", "$apple/cancel", "$apple/decide", "$apple/disconnect")
    const val management = "media-file-management/music"
    const val catalog = "media-discovery/music"
    const val subscriptions = "music/subscriptions"
    private const val id = "[1-9][0-9]{0,17}"
    private const val plex = "[1-9][0-9]{0,15}"
    private const val mbid = "[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}"
    private val reads = Regex(
        "music/(?:access|apple/(?:state|differences)|subscriptions(?:/$id)?|reviews|runs/$id)" +
            "|music/servers(?:/$id/(?:libraries(?:/$plex/items)?|items/$plex/children|tracks/$plex/playback))?" +
            "|$catalog/(?:search|entities/(?:artist|release_group|release|recording)/$mbid(?:/related)?)" +
            "|$management/(?:directories|runs|files|write-previews(?:/$id)?)"
    )

    fun owns(base: String) =
        base.startsWith("music/") ||
            base.startsWith(catalog) || base.startsWith(management)

    fun mayRead(base: String) = reads.matches(base)

    fun preview(path: String) =
        path == "$subscriptions/preview" || path == "$management/write-previews"

    val actions = setOf("music_subscribe", "music_change", "music_decide", "music_retry", "music_scan", "music_confirm")

    fun action(path: String, method: String): String? = when {
        method == "PATCH" && path.matches(Regex("$subscriptions/$id")) -> "music_change"
        method != "POST" -> null
        path == subscriptions -> "music_subscribe"
        path.matches(Regex("music/reviews/$id/resolve")) -> "music_decide"
        path.matches(Regex("music/runs/$id/retry")) -> "music_retry"
        path == "$management/scan" -> "music_scan"
        path.matches(Regex("$management/write-previews/$id/confirm")) -> "music_confirm"
        else -> null
    }
}
