package com.eggleader.home.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkTest {
    @Test
    fun acceptsTmdbAndNormalizesAbsoluteUrl() {
        assertEquals(ArtworkSource.Tmdb("/poster.jpg"), resolveArtworkSource("/poster.jpg"))
        assertEquals(
            ArtworkSource.Tmdb("/poster.webp"),
            resolveArtworkSource("https://image.tmdb.org/t/p/w342/poster.webp"),
        )
    }

    @Test
    fun acceptsMusicCoverAndFamilyProxyPaths() {
        assertEquals(
            ArtworkSource.MusicCover("/api/v1/music/servers/12/covers/34"),
            resolveArtworkSource("/api/v1/music/servers/12/covers/34"),
        )
        for (path in
            listOf(
                "/api/v1/media-library/items/1/poster",
                "/api/v1/media-discovery/media/movie/9/poster.jpg",
                "/api/v1/emby/1/items/2/image?type=Primary",
                "/api/v1/plex/3/items/4/thumb",
                "/api/v1/images/abc.png",
            ))
            assertEquals(ArtworkSource.FamilyProxy(path), resolveArtworkSource(path))
    }

    @Test
    fun rejectsTraversalAndForeignOrigins() {
        for (path in
            listOf(
                "",
                "../secret.jpg",
                "/api/v1/images/../../etc/passwd",
                "/api/v1/images/%2e%2e/secret",
                "/api/v1/images/a//b",
                "/api/v1/images/./a",
                "https://evil.example/a.jpg",
                "http://image.tmdb.org/t/p/w342/poster.jpg",
                "https://image.tmdb.org/t/p/w342/../poster.jpg",
                "/api/v1/other/a.jpg",
                "/poster.svg",
            ))
            assertNull(path, resolveArtworkSource(path))
    }
}
