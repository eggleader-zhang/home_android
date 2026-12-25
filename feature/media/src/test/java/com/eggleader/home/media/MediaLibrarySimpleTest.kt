package com.eggleader.home.media

import com.eggleader.home.domain.bytes
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaLibrarySimpleTest {
    @Test
    fun mapsFourStatesStrictlyWithFallback() {
        assertEquals(MediaLibraryState.IN_LIBRARY, parseMediaLibraryState("in_library"))
        assertEquals(MediaLibraryState.UNORGANIZED, parseMediaLibraryState("downloaded_unorganized"))
        assertEquals(MediaLibraryState.UNORGANIZED, parseMediaLibraryState("unorganized"))
        assertEquals(MediaLibraryState.UNORGANIZED, parseMediaLibraryState("pending_organize"))
        assertEquals(MediaLibraryState.SUBSCRIBED, parseMediaLibraryState("subscribed"))
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, parseMediaLibraryState("not_subscribed"))
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, parseMediaLibraryState("unsubscribed"))
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, parseMediaLibraryState("unknown_state"))
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, parseMediaLibraryState(""))
        assertEquals("已入库", MediaLibraryState.IN_LIBRARY.label)
        assertEquals("未入库", MediaLibraryState.UNORGANIZED.label)
        assertEquals("已订阅", MediaLibraryState.SUBSCRIBED.label)
        assertEquals("未订阅", MediaLibraryState.NOT_SUBSCRIBED.label)
        assertEquals("🟢", MediaLibraryState.IN_LIBRARY.emoji)
    }

    @Test
    fun picksSingleSubBadgeByPriorityAndFiltersInternalTerms() {
        // 异常 > 缺集 > 缺元数据 > 来源 > 后端直出标签。
        assertEquals(
            "整理失败",
            pickMediaSubBadge(true, 3, true, "平台入库", "待核验"),
        )
        assertEquals(
            "缺 3 集",
            pickMediaSubBadge(false, 3, true, "平台入库", "待核验"),
        )
        assertEquals(
            "缺元数据",
            pickMediaSubBadge(false, 0, true, "平台入库", "待核验"),
        )
        assertEquals(
            "平台入库",
            pickMediaSubBadge(false, 0, false, "平台入库", "待核验"),
        )
        assertEquals(
            "原有媒体",
            pickMediaSubBadge(false, 0, false, "原有媒体", "reconcile"),
        )
        assertNull(pickMediaSubBadge(false, 0, false, null, "待核验"))
        assertNull(pickMediaSubBadge(false, 0, false, null, "灰色核验"))
        assertNull(pickMediaSubBadge(false, 0, false, null, "reconcile_required"))
        assertNull(pickMediaSubBadge(false, 0, false, null, "   "))
        assertEquals(
            "直白标签",
            pickMediaSubBadge(false, 0, false, null, " 直白标签 "),
        )
    }

    @Test
    fun parsesListSnapshotWithFieldVariantsCountsAndTimestamps() {
        val raw =
            JSONObject(
                """
                {
                  "last_synced_at": 1700000000,
                  "counts": {"all": 4, "in_library": 1, "summary_nested": {"count": 2}},
                  "items": [
                    {
                      "id": 11,
                      "tmdb_id": "100",
                      "media_type": "tv",
                      "name": "深海观测",
                      "release_year": 2024,
                      "poster_url": "https://image.tmdb.org/t/p/w500/abc.jpg",
                      "sources": ["emby", "plex"],
                      "primary_status": "in_library",
                      "origin": "platform",
                      "missing_episodes": 2
                    },
                    {
                      "id": 12,
                      "tmdb_id": 200,
                      "media_type": "movie",
                      "title": "测试短片",
                      "year": "2023-05-01",
                      "state": "downloaded_unorganized",
                      "source_type": "legacy",
                      "metadata_missing": true,
                      "organize_failed": false
                    },
                    {
                      "id": 13,
                      "tmdb_id": 300,
                      "media_type": "movie",
                      "title": "订阅新片",
                      "status": "subscribed",
                      "sub_badge": "待核验"
                    },
                    {
                      "id": 14,
                      "tmdb_id": 400,
                      "media_type": "movie",
                      "title": "默认兜底",
                      "origin": "existing"
                    }
                  ]
                }
                """
            )
        val snapshot = parseMediaLibrarySnapshot(raw)
        assertEquals(1700000000000L, snapshot.lastSyncedAt)
        assertEquals(4, snapshot.items.size)
        assertEquals(4, snapshot.counts["all"])
        assertEquals(1, snapshot.counts["in_library"])
        assertEquals(2, snapshot.counts["summary_nested"])

        val tv = snapshot.items[0]
        assertEquals("11", tv.id)
        assertEquals(100L, tv.tmdbId)
        assertEquals("tv", tv.mediaType)
        assertEquals("深海观测", tv.title)
        assertEquals("2024", tv.year)
        assertEquals("https://image.tmdb.org/t/p/w500/abc.jpg", tv.poster)
        assertEquals(listOf("Emby", "Plex"), tv.servers)
        assertEquals(MediaLibraryState.IN_LIBRARY, tv.state)
        assertEquals("缺 2 集", tv.subBadge)
        assertTrue(tv.platformManaged)
        assertEquals(2, tv.missingEpisodes)

        val movie = snapshot.items[1]
        assertEquals("2023", movie.year)
        assertEquals(MediaLibraryState.UNORGANIZED, movie.state)
        assertEquals("缺元数据", movie.subBadge)
        assertTrue(movie.metadataMissing)
        assertFalse(movie.organizeFailed)

        val subscribed = snapshot.items[2]
        assertEquals(MediaLibraryState.SUBSCRIBED, subscribed.state)
        // 内部核验术语被过滤，不展示任何副标签。
        assertNull(subscribed.subBadge)

        val fallback = snapshot.items[3]
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, fallback.state)
        assertEquals("原有媒体", fallback.subBadge)
    }

    @Test
    fun parsesNestedDataAndAlternativeSyncTimestamp() {
        val nested =
            parseMediaLibrarySnapshot(
                JSONObject(
                    """
                    {
                      "data": {
                        "synced_at": "2024-01-02T03:04:05Z",
                        "items": [{"id": 1, "tmdb_id": 9, "title": "嵌套作品"}]
                      }
                    }
                    """
                )
            )
        assertEquals(1, nested.items.size)
        assertEquals("嵌套作品", nested.items.single().title)
        assertTrue(nested.lastSyncedAt > 0L)
        assertEquals(1700000000000L, parseMediaTimestamp(1700000000L))
        assertEquals(1700000000000L, parseMediaTimestamp(1700000000000L))
        assertEquals(0L, parseMediaTimestamp(null))
    }

    @Test
    fun filtersLocallyEvenIfBackendIgnoresFilter() {
        val items =
            parseMediaLibrarySnapshot(
                JSONObject(
                    """
                    {
                      "items": [
                        {"id":"a","title":"在库","primary_status":"in_library","metadata_missing":true},
                        {"id":"b","title":"未入库","primary_status":"downloaded_unorganized"},
                        {"id":"c","title":"已订阅","primary_status":"subscribed"},
                        {"id":"d","title":"缺集","primary_status":"in_library","missing_episodes_count":2},
                        {"id":"e","title":"缺元数据","primary_status":"in_library","missing_metadata":true}
                      ]
                    }
                    """
                )
            ).items
        assertEquals(
            listOf("a", "d", "e"),
            filterMediaLibraryItems(items, "in_library").map { it.id },
        )
        assertEquals(listOf("b"), filterMediaLibraryItems(items, "downloaded_unorganized").map { it.id })
        assertEquals(listOf("c"), filterMediaLibraryItems(items, "subscribed").map { it.id })
        assertEquals(
            listOf("d"),
            filterMediaLibraryItems(items, "episodes_missing").map { it.id },
        )
        assertEquals(
            listOf("a", "e"),
            filterMediaLibraryItems(items, "metadata_missing").map { it.id },
        )
        assertEquals(5, filterMediaLibraryItems(items, "all").size)
    }

    @Test
    fun parsesDetailWithBlockerFilesMetadataAndTvComparison() {
        val raw =
            JSONObject(
                """
                {
                  "id": 11,
                  "tmdb_id": 100,
                  "media_type": "tv",
                  "title": "深海观测",
                  "year": 2024,
                  "poster_path": "/abc.jpg",
                  "servers": ["Emby", "Plex"],
                  "primary_status": "in_library",
                  "origin": "platform",
                  "is_platform_managed": true,
                  "blocker": {
                    "message": "跨文件系统无法创建硬链",
                    "can_retry": true,
                    "can_copy_fallback": true,
                    "retry_endpoint": "/api/v1/media-library/simple/by-tmdb/tv/100/retry-custom"
                  },
                  "files": [
                    {"role": "download", "exists": true, "size_bytes": 4509715660, "path": "/downloads/a.mkv"},
                    {"role": "library", "exists": true, "size_bytes": 4509715660, "path": "/media/a.mkv", "is_hardlink": true}
                  ],
                  "metadata": {"complete": false, "missing": ["nfo", "poster", "backdrop", "subtitle", "episode_nfo"]},
                  "episodes": [
                    {"season_number": 1, "episode_number": 1, "status": "in_library"},
                    {"season_number": 1, "episode_number": 2, "status": "missing_nfo"},
                    {"season_number": 1, "episode_number": 3, "status": "downloaded"},
                    {"season_number": 1, "episode_number": 5, "status": "missing"}
                  ],
                  "subscription_id": 77
                }
                """
            )
        val detail = parseMediaLibraryDetail(raw)
        assertEquals("深海观测", detail.title)
        assertEquals("2024", detail.year)
        assertEquals("/abc.jpg", detail.poster)
        assertEquals(listOf("Emby", "Plex"), detail.servers)
        assertEquals(MediaLibraryState.IN_LIBRARY, detail.state)
        assertEquals("平台下载入库", detail.originLabel)
        assertTrue(detail.platformManaged)
        assertEquals(77L, detail.subscriptionId)

        val blocker = detail.blocker
        assertNotNull(blocker)
        assertEquals("跨文件系统无法创建硬链", blocker!!.message)
        assertTrue(blocker.suggestion.contains("复制"))
        assertTrue(blocker.canRetry)
        assertTrue(blocker.canCopyFallback)
        assertEquals("media-library/simple/by-tmdb/tv/100/retry-custom", detail.retryEndpoint)
        assertEquals(
            "media-library/simple/by-tmdb/tv/100/scrape-missing",
            detail.scrapeEndpoint,
        )

        val download = detail.downloadFile
        assertNotNull(download)
        assertTrue(download!!.exists)
        assertEquals("4.2 GB", download.sizeText)
        assertEquals("/downloads/a.mkv", download.path)
        val library = detail.libraryFile
        assertNotNull(library)
        assertEquals("硬链接", library!!.linkLabel)
        assertEquals("/media/a.mkv", library.path)

        assertFalse(detail.metadata.complete)
        assertEquals(5, detail.metadata.missingCount)
        assertEquals(
            listOf("NFO", "海报", "背景图", "字幕", "剧集 NFO"),
            detail.metadata.missingItems,
        )

        val tv = detail.tv
        assertNotNull(tv)
        assertEquals(4, tv!!.airedCount)
        assertEquals(2, tv.inLibraryCount)
        assertEquals(listOf("S01E05"), tv.missingKeys)
        assertEquals(1, tv.missingCount)
        assertFalse(tv.allInLibrary)
        assertEquals("缺 1 集：S01E05", tvMissingSummary(tv))
        assertEquals(EpisodeStatus.IN_LIBRARY, tv.episodes[0].status)
        assertEquals(EpisodeStatus.MISSING_NFO, tv.episodes[1].status)
        assertEquals(EpisodeStatus.DOWNLOADING, tv.episodes[2].status)
        assertEquals(EpisodeStatus.MISSING, tv.episodes[3].status)
    }

    @Test
    fun parsesDetailFallbackStructuresAndCompleteTv() {
        val directFiles =
            parseMediaLibraryDetail(
                JSONObject(
                    """
                    {
                      "tmdb_id": 200,
                      "media_type": "movie",
                      "title": "测试短片",
                      "origin": "existing",
                      "blocker": "权限不足，无法写入媒体库",
                      "download_file": {"exists": true, "size_display": "1.5 GB", "path": "/dl/b.mkv"},
                      "library_file": {"exists": false, "path": "/media/b.mkv", "is_hardlink": false},
                      "metadata_missing": true,
                      "missing_metadata_items": ["NFO"]
                    }
                    """
                )
            )
        assertEquals("媒体库已有", directFiles.originLabel)
        assertFalse(directFiles.platformManaged)
        assertEquals("media-library/simple/by-tmdb/movie/200/retry-organize", directFiles.retryEndpoint)
        assertEquals("权限不足，无法写入媒体库", directFiles.blocker?.message)
        assertTrue(directFiles.blocker?.suggestion.orEmpty().contains("权限"))
        assertEquals("1.5 GB", directFiles.downloadFile?.sizeText)
        assertTrue(directFiles.downloadFile?.exists == true)
        assertEquals("独立文件", directFiles.libraryFile?.linkLabel)
        assertFalse(directFiles.libraryFile?.exists == true)
        assertFalse(directFiles.metadata.complete)
        assertEquals(listOf("NFO"), directFiles.metadata.missingItems)
        assertEquals(1, directFiles.metadata.missingCount)
        assertNull(directFiles.tv)

        val nestedFiles =
            parseMediaLibraryDetail(
                JSONObject(
                    """
                    {
                      "item": {
                        "tmdb_id": 300,
                        "media_type": "tv",
                        "title": "全入库剧集",
                        "primary_status": "in_library",
                        "metadata_complete": true,
                        "file_locations": {
                          "download": "/dl/c.mkv",
                          "library": {"path": "/media/c.mkv", "link_type": "copy", "size": 1073741824}
                        },
                        "episode_comparison": {
                          "aired_episodes": 2,
                          "episodes": [
                            {"season": 1, "episode": 1, "status": "complete"},
                            {"season": 1, "episode": 2, "status": "complete"}
                          ]
                        }
                      }
                    }
                    """
                )
            )
        assertEquals("全入库剧集", nestedFiles.title)
        assertEquals("/dl/c.mkv", nestedFiles.downloadFile?.path)
        assertEquals("独立文件", nestedFiles.libraryFile?.linkLabel)
        assertEquals("1.0 GB", nestedFiles.libraryFile?.sizeText)
        assertTrue(nestedFiles.metadata.complete)
        assertEquals(0, nestedFiles.metadata.missingCount)
        val tv = nestedFiles.tv
        assertNotNull(tv)
        assertEquals(2, tv!!.airedCount)
        assertEquals(2, tv.inLibraryCount)
        assertTrue(tv.allInLibrary)
        assertEquals("已播剧集全部入库", tvMissingSummary(tv))
    }

    @Test
    fun normalizesBackendEndpointSafely() {
        val fallback = "media-library/simple/by-tmdb/movie/1/retry-organize"
        assertEquals(
            "media-library/simple/by-tmdb/movie/1/retry-organize",
            normalizeLibraryEndpoint(
                "/api/v1/media-library/simple/by-tmdb/movie/1/retry-organize",
                fallback,
            ),
        )
        assertEquals(
            "media-library/simple/by-tmdb/movie/1/scrape-missing?force=1",
            normalizeLibraryEndpoint(
                "https://home.example/api/v1/media-library/simple/by-tmdb/movie/1/scrape-missing?force=1",
                fallback,
            ),
        )
        // 非媒体库接口、路径穿越与相对动作名均回退默认地址。
        assertEquals(
            fallback,
            normalizeLibraryEndpoint("https://evil.example/steal", fallback),
        )
        assertEquals(
            fallback,
            normalizeLibraryEndpoint("media-library/simple/../../admin", fallback),
        )
        assertEquals(fallback, normalizeLibraryEndpoint("retry-organize", fallback))
        assertEquals(fallback, normalizeLibraryEndpoint("", fallback))
    }

    @Test
    fun buildsSimpleMediaLibraryPathWithStatusAndIssueContract() {
        // 缺元数据/缺集必须走 issue 参数并固定 status=all，避免 FastAPI 422。
        assertEquals(
            "media-library/simple?status=all&issue=metadata_missing",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("metadata_missing", "缺元数据")),
        )
        assertEquals(
            "media-library/simple?status=all&issue=episodes_missing",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("episodes_missing", "缺集")),
        )
        assertEquals(
            "media-library/simple?status=all",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("all", "全部")),
        )
        assertEquals(
            "media-library/simple?status=in_library",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("in_library", "已入库")),
        )
        assertEquals(
            "media-library/simple?status=downloaded_unorganized",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("downloaded_unorganized", "未入库")),
        )
        assertEquals(
            "media-library/simple?status=subscribed",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("subscribed", "已订阅")),
        )
        assertEquals(
            "media-library/simple?status=unsubscribed",
            buildSimpleMediaLibraryPath(MediaLibraryFilter("unsubscribed", "未订阅")),
        )
        // 非法状态值兜底为 all，且绝不出现 filter= 或把 issue 值写进 status。
        val illegal = buildSimpleMediaLibraryPath(MediaLibraryFilter("bad", "非法", "bad_status"))
        assertEquals("media-library/simple?status=all", illegal)
        assertFalse(illegal.contains("filter="))
        assertFalse(illegal.contains("status=metadata_missing"))
        // 筛选胶囊映射到对应查询路径。
        assertEquals(
            "media-library/simple?status=all&issue=metadata_missing",
            buildSimpleMediaLibraryPath(mediaLibraryFilterByKey("metadata_missing")),
        )
        assertEquals(
            "media-library/simple?status=in_library",
            buildSimpleMediaLibraryPath(mediaLibraryFilterByKey("in_library")),
        )
    }

    @Test
    fun buildsRetryOrganizeBodyWithTransferModeField() {
        val hardlink = buildRetryOrganizeBody("hardlink")
        assertTrue(hardlink.has("transfer_mode"))
        assertFalse(hardlink.has("mode"))
        assertEquals("hardlink", hardlink.getString("transfer_mode"))
        val copy = buildRetryOrganizeBody("copy")
        assertTrue(copy.has("transfer_mode"))
        assertFalse(copy.has("mode"))
        assertEquals("copy", copy.getString("transfer_mode"))
    }

    @Test
    fun keepsServerReportedMetadataGapsInTheLocalFilter() {
        val snapshot = parseMediaLibrarySnapshot(
            JSONObject(
                """
                {"items":[
                  {"tmdb_id":11,"lifecycle_status":"in_library","metadata_missing_count":2},
                  {"tmdb_id":12,"lifecycle_status":"in_library","metadata_missing_count":0}
                ]}
                """
            )
        )
        val filtered = filterMediaLibraryItems(snapshot.items, "metadata_missing")
        assertEquals(listOf(11L), filtered.map { it.tmdbId })
        assertEquals("缺元数据", filtered.single().subBadge)
        val detail = parseMediaMetadata(JSONObject("""{"metadata_missing_count":2}"""))
        assertFalse(detail.complete)
        assertEquals(2, detail.missingCount)
    }

    @Test
    fun respectsZeroMissingCountInEpisodeDetailOverListEstimate() {
        val comparison = parseTvComparison(
            JSONObject(
                """
                {"missing_episode_count":1,"episodes":{
                  "missing_count":0,"aired_count":2,"in_library_count":1,
                  "missing_codes":[],"seasons":[{"season_number":1,"episodes":[
                    {"code":"S01E01","status":"in_library"},
                    {"code":"S01E02","status":"downloading"}
                  ]}]
                }}
                """
            )
        )
        assertEquals(0, comparison.missingCount)
        assertFalse(comparison.allInLibrary)
        assertEquals("已入库 1 / 已播 2 集", tvMissingSummary(comparison))
    }

    @Test
    fun distinguishesMissingNfoFromMissingEpisodeAndUnknownNfo() {
        val comparison = parseTvComparison(
            JSONObject(
                """
                {"episodes":[
                  {"code":"S01E01","status":"in_library","has_nfo":false},
                  {"code":"S01E02","status":"in_library","has_nfo":null},
                  {"code":"S01E03","status":"downloading","has_nfo":false},
                  {"code":"S01E04","status":"missing","has_nfo":false}
                ]}
                """
            )
        )
        assertEquals(
            listOf(EpisodeStatus.MISSING_NFO, EpisodeStatus.IN_LIBRARY,
                EpisodeStatus.DOWNLOADING, EpisodeStatus.MISSING),
            comparison.episodes.map { it.status },
        )
        assertEquals(2, comparison.inLibraryCount)
        assertEquals(listOf("S01E04"), comparison.missingKeys)
    }

    @Test
    fun parsesRealBackendListResponseContract() {
        val snapshot =
            parseMediaSummary(
                JSONObject(
                    """
                    {
                      "last_synced_at": "2026-01-02T03:04:05Z",
                      "items": [
                        {
                          "id": 202250,
                          "tmdb_id": 202250,
                          "media_type": "tv",
                          "title": "示例剧集",
                          "year": 2024,
                          "poster_url": "https://image.tmdb.org/t/p/w500/abc.jpg",
                          "servers": ["Emby", "Plex"],
                          "lifecycle_status": "in_library",
                          "managed_by_platform": true,
                          "source_label": "平台下载入库",
                          "metadata": {"missing": ["NFO"]},
                          "missing_episodes_count": 2
                        },
                        {
                          "id": 2,
                          "tmdb_id": 2,
                          "media_type": "movie",
                          "title": "旧片",
                          "year": 2020,
                          "lifecycle_status": "unsubscribed",
                          "managed_by_platform": false,
                          "source_label": "媒体库已有"
                        }
                      ]
                    }
                    """
                )
            )
        assertEquals(2, snapshot.items.size)
        assertTrue(snapshot.lastSyncedAt > 0L)
        val tv = snapshot.items[0]
        assertEquals(MediaLibraryState.IN_LIBRARY, tv.state)
        assertTrue(tv.platformManaged)
        assertTrue(tv.metadataMissing)
        assertEquals("缺 2 集", tv.subBadge)
        assertEquals(listOf("Emby", "Plex"), tv.servers)
        val movie = snapshot.items[1]
        assertEquals(MediaLibraryState.NOT_SUBSCRIBED, movie.state)
        assertFalse(movie.platformManaged)
        assertEquals("原有媒体", movie.subBadge)
    }

    @Test
    fun parsesRealBackendTvDetailContract() {
        val raw =
            JSONObject(
                """
                {
                  "id": 202250,
                  "tmdb_id": 202250,
                  "media_type": "tv",
                  "title": "示例剧集",
                  "year": 2024,
                  "poster_url": "https://image.tmdb.org/t/p/w500/abc.jpg",
                  "servers": ["Emby", "Plex"],
                  "managed_by_platform": true,
                  "source_label": "平台下载入库",
                  "lifecycle_status": "downloaded_unorganized",
                  "blocker": {
                    "title": "无法创建硬链接",
                    "detail": "下载目录与媒体库不在同一文件系统，请改用复制模式。",
                    "tone": "warning",
                    "actions": ["retry_copy"]
                  },
                  "files": {
                    "has_source_file": true,
                    "source_path": "/downloads/tv/202250/Season 1",
                    "source_size_bytes": 153115582464,
                    "source_file_count": 28,
                    "seeding": true,
                    "has_target_file": true,
                    "target_path": "/media/tv/202250",
                    "target_remote_path": "/data/tv/202250",
                    "target_size_bytes": 153115582464,
                    "target_file_count": 28,
                    "link_type": "standalone"
                  },
                  "metadata": {
                    "complete": false,
                    "missing": ["NFO", "海报"]
                  },
                  "episodes": {
                    "in_library_count": 27,
                    "aired_count": 30,
                    "missing_count": 3,
                    "missing_codes": ["S01E29", "S01E30", "S01E28"],
                    "seasons": [
                      {
                        "season_number": 1,
                        "episodes": [
                          {"code": "S01E01", "status": "in_library"},
                          {"code": "S01E29", "status": "missing"},
                          {"code": "S01E30", "status": "missing"}
                        ]
                      }
                    ]
                  },
                  "retry_endpoint": "/api/v1/media-library/simple/by-tmdb/tv/202250/retry-organize",
                  "scrape_endpoint": "/api/v1/media-library/simple/by-tmdb/tv/202250/scrape-missing"
                }
                """
            )
        val detail = parseMediaDetail(raw)
        assertEquals("示例剧集", detail.title)
        assertEquals("tv", detail.mediaType)
        assertEquals(MediaLibraryState.UNORGANIZED, detail.state)
        assertTrue(detail.platformManaged)
        assertEquals("平台下载入库", detail.originLabel)

        val blocker = detail.blocker
        assertNotNull(blocker)
        assertEquals("无法创建硬链接", blocker!!.message)
        assertEquals("下载目录与媒体库不在同一文件系统，请改用复制模式。", blocker.suggestion)
        // actions 存在时严格按数组内容决定按钮可用性。
        assertFalse(blocker.canRetry)
        assertTrue(blocker.canCopyFallback)

        val download = detail.downloadFile
        assertNotNull(download)
        assertTrue(download!!.exists)
        assertEquals("/downloads/tv/202250/Season 1", download.path)
        assertEquals(153115582464L, download.sizeBytes)
        assertEquals(28, download.fileCount)
        assertEquals(bytes(153115582464L), download.sizeText)
        assertNull(download.linkLabel)

        val library = detail.libraryFile
        assertNotNull(library)
        assertTrue(library!!.exists)
        assertEquals("/media/tv/202250", library.path)
        assertEquals(153115582464L, library.sizeBytes)
        assertEquals(28, library.fileCount)
        assertEquals("独立文件", library.linkLabel)
        assertEquals("独立文件", library.linkType)

        assertFalse(detail.metadata.complete)
        assertEquals(listOf("NFO", "海报"), detail.metadata.missingItems)
        assertEquals(2, detail.metadata.missingCount)

        val tv = detail.tv
        assertNotNull(tv)
        assertEquals(27, tv!!.inLibraryCount)
        assertEquals(30, tv.airedCount)
        assertEquals(3, tv.missingCount)
        assertEquals(listOf("S01E29", "S01E30", "S01E28"), tv.missingKeys)
        assertTrue(tvMissingSummary(tv).startsWith("缺 3 集：S01E29、S01E30、S01E28"))
        assertFalse(tv.allInLibrary)
        assertEquals(3, tv.episodes.size)
        assertEquals("S01E01", tv.episodes.first().key)
        assertEquals(EpisodeStatus.IN_LIBRARY, tv.episodes.first().status)
        assertEquals(EpisodeStatus.MISSING, tv.episodes[1].status)
        assertEquals("E01", episodeCellLabel(tv.episodes.first()))
        assertEquals("E29", episodeCellLabel(tv.episodes[1]))

        assertEquals(
            "media-library/simple/by-tmdb/tv/202250/retry-organize",
            detail.retryEndpoint,
        )
        assertEquals(
            "media-library/simple/by-tmdb/tv/202250/scrape-missing",
            detail.scrapeEndpoint,
        )
    }

    @Test
    fun parsesFlatFilesHardlinkAndObjectArrayMetadataMissing() {
        val hardlink =
            parseMediaFiles(
                JSONObject(
                    """
                    {
                      "files": {
                        "has_source_file": true,
                        "source_path": "/downloads/movie.mkv",
                        "source_size_bytes": 1073741824,
                        "has_target_file": true,
                        "target_path": "/media/movie.mkv",
                        "target_size_bytes": 1073741824,
                        "link_type": "hardlink"
                      }
                    }
                    """
                )
            )
        assertEquals("硬链接", hardlink.second?.linkLabel)
        assertEquals("/media/movie.mkv", hardlink.second?.path)
        assertTrue(hardlink.second?.exists == true)

        val detail =
            parseMediaDetail(
                JSONObject(
                    """
                    {
                      "tmdb_id": 1,
                      "media_type": "movie",
                      "title": "对象缺失",
                      "metadata": {
                        "missing": [
                          {"code": "NFO"},
                          {"label": "海报"},
                          {"name": "backdrop"}
                        ]
                      }
                    }
                    """
                )
            )
        assertFalse(detail.metadata.complete)
        assertEquals(listOf("NFO", "海报", "背景图"), detail.metadata.missingItems)
        assertEquals(3, detail.metadata.missingCount)
    }

    @Test
    fun parsesBlockerActionsBothAndFallbackBooleanFields() {
        val both =
            parseMediaDetail(
                JSONObject(
                    """
                    {
                      "tmdb_id": 1,
                      "media_type": "movie",
                      "title": "动作解析",
                      "blocker": {
                        "title": "标题消息",
                        "message": "旧消息",
                        "detail": "后端真实详情建议",
                        "tone": "danger",
                        "actions": ["retry_organize", "retry_copy"]
                      }
                    }
                    """
                )
            ).blocker
        assertNotNull(both)
        assertEquals("标题消息", both!!.message)
        assertEquals("后端真实详情建议", both.suggestion)
        assertTrue(both.canRetry)
        assertTrue(both.canCopyFallback)

        val emptyActions =
            parseMediaDetail(
                JSONObject(
                    """
                    {
                      "tmdb_id": 2,
                      "media_type": "movie",
                      "title": "空动作",
                      "blocker": {
                        "title": "无可执行动作",
                        "detail": "请稍后重试",
                        "actions": []
                      }
                    }
                    """
                )
            ).blocker
        assertNotNull(emptyActions)
        assertFalse(emptyActions!!.canRetry)
        assertFalse(emptyActions.canCopyFallback)

        val booleanFallback =
            parseMediaDetail(
                JSONObject(
                    """
                    {
                      "tmdb_id": 3,
                      "media_type": "movie",
                      "title": "布尔兜底",
                      "blocker": {
                        "message": "旧格式卡点",
                        "can_retry": false,
                        "can_copy_fallback": true
                      }
                    }
                    """
                )
            ).blocker
        assertNotNull(booleanFallback)
        assertEquals("旧格式卡点", booleanFallback!!.message)
        assertFalse(booleanFallback.canRetry)
        assertTrue(booleanFallback.canCopyFallback)
    }
}
