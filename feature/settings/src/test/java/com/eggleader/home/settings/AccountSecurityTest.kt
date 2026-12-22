package com.eggleader.home.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 6 账户安全与偏好设置纯函数单元测试（不依赖 Android/org.json 运行时）。 */
class AccountSecurityTest {
    @Test
    fun nicknamesAllowEmptyButRejectPureDigitsAndOverlongInput() {
        // 空串与空白表示清空昵称，后端接受。
        assertNull(validateNickname(""))
        assertNull(validateNickname("   "))
        assertNull(validateNickname("小明"))
        assertNull(validateNickname("小明123"))
        assertNull(validateNickname("a".repeat(50)))
        // 纯数字（含首尾空白）与超长昵称必须本地拦截。
        assertNotNull(validateNickname("123456"))
        assertNotNull(validateNickname("  13800138000  "))
        assertNotNull(validateNickname("a".repeat(51)))
    }

    @Test
    fun passwordChangeValidatesLengthUtf8BytesAndConfirmation() {
        assertNotNull(validatePasswordChange("", "abcdef", "abcdef"))
        assertNotNull(validatePasswordChange("old", "", ""))
        assertNotNull(validatePasswordChange("old", "12345", "12345"))
        // 24 个中文恰好 72 UTF-8 字节，允许；25 个中文 75 字节，拒绝。
        val cjk72 = "密".repeat(24)
        assertEquals(72, cjk72.toByteArray(Charsets.UTF_8).size)
        assertNull(validatePasswordChange("old-password", cjk72, cjk72))
        val cjk75 = "密".repeat(25)
        assertEquals(75, cjk75.toByteArray(Charsets.UTF_8).size)
        assertNotNull(validatePasswordChange("old-password", cjk75, cjk75))
        // 两次输入不一致。
        assertNotNull(validatePasswordChange("old-password", "abcdef", "abcdeg"))
        assertNull(validatePasswordChange("old-password", "abcdef", "abcdef"))
    }

    @Test
    fun apiTokenFormValidatesNameModeLimitAndExpiry() {
        assertNotNull(validateApiTokenForm("", "tracking", "5", null))
        assertNotNull(validateApiTokenForm("   ", "tracking", "5", null))
        assertNotNull(validateApiTokenForm("a".repeat(101), "tracking", "5", null))
        assertNotNull(validateApiTokenForm("muse", "invalid", "5", null))
        assertNotNull(validateApiTokenForm("muse", "tracking", "-1", null))
        assertNotNull(validateApiTokenForm("muse", "tracking", "101", null))
        assertNotNull(validateApiTokenForm("muse", "tracking", "abc", null))
        assertNotNull(validateApiTokenForm("muse", "tracking", "5", 60))
        assertNull(validateApiTokenForm("  muse  ", "tracking", "5", null))
        assertNull(validateApiTokenForm("muse", "watching", "0", 30))
        assertNull(validateApiTokenForm("muse", "automatic", "100", 365))

        val draft = apiTokenDraft("  muse-recommender  ", "tracking", " 5 ", null)
        assertNotNull(draft)
        assertEquals("muse-recommender", draft!!.name)
        assertEquals("tracking", draft.maxMode)
        assertEquals(5, draft.dailyLimit)
        assertNull(draft.expiresDays)
        assertNull(apiTokenDraft("", "tracking", "5", null))
    }

    @Test
    fun labelsAndFormattingMatchApiContract() {
        assertEquals("仅记录想看", apiModeLabel("watching"))
        assertEquals("追踪并通知", apiModeLabel("tracking"))
        assertEquals("追踪并自动下载", apiModeLabel("automatic"))
        assertEquals("未知模式", apiModeLabel(""))
        assertEquals("启用中", apiTokenStatusLabel("active"))
        assertEquals("已停用", apiTokenStatusLabel("disabled"))
        assertEquals("已过期", apiTokenStatusLabel("expired"))
        assertEquals("已吊销", apiTokenStatusLabel("revoked"))
        assertEquals("尚未使用", formatApiTime(null, "尚未使用"))
        assertEquals("永不过期", formatApiTime("", "永不过期"))
        assertEquals("not-a-time", formatApiTime("not-a-time", "永不过期"))

        val active =
            ApiTokenItem(
                id = 1,
                name = "muse",
                tokenPrefix = "hp_ext_abcd",
                scopes = listOf("media:read"),
                maxMode = "tracking",
                dailyCreateLimit = 5,
                isActive = true,
                status = "active",
                expiresAt = null,
                revokedAt = null,
                lastUsedAt = null,
                createdAt = null,
            )
        assertEquals(false, isTokenRevoked(active))
        assertTrue(isTokenRevoked(active.copy(status = "revoked")))
        assertTrue(isTokenRevoked(active.copy(revokedAt = "2026-01-01T00:00:00Z")))
    }

    @Test
    fun curlExamplesUseOriginAndExternalBasePath() {
        assertEquals(
            "https://home.example/api/v1/external",
            externalApiBase("https://home.example/", "/api/v1/external"),
        )
        assertEquals(
            "https://home.example/api/v1/external",
            externalApiBase("https://home.example", ""),
        )
        val token = "hp_ext_secret_value"
        val subscription =
            buildApiCurl(
                "https://home.example",
                "/api/v1/external",
                token,
                ApiCurlExample.Subscription,
            )
        assertTrue(subscription.contains("POST \"https://home.example/api/v1/external/subscriptions\""))
        assertTrue(subscription.contains("Authorization: Bearer $token"))
        assertTrue(subscription.contains("\"media_type\":\"movie\""))
        assertTrue(subscription.contains("\"tmdb_id\":157336"))

        val search =
            buildApiCurl(
                "https://home.example/",
                "/api/v1/external/",
                token,
                ApiCurlExample.Search,
            )
        assertTrue(
            search.contains(
                "GET \"https://home.example/api/v1/external/media/search?media_type=movie&query=星际穿越&page=1\""
            )
        )
        assertTrue(search.contains("Authorization: Bearer $token"))
    }
}
