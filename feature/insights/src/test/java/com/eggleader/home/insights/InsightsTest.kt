package com.eggleader.home.insights

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class InsightsTest {
    @Test
    fun locallySelectOnlyKnownQueries() {
        Topic.entries.forEach { assertEquals(Question(it), classify(it.sample)) }
        assertEquals(Question(Topic.USAGE, 7), classify("近七天哪个 AI 用得最多？"))
        assertEquals(Question(Topic.LIBRARY, 7), classify("近 7 天新入库了什么"))
        val q = requireNotNull(classify("《北岸&x=1》还缺哪几集？"))
        assertEquals(
            "mobile/ai/assistant?intent=missing&days=1&timezone=Asia%2FShanghai&q=%E5%8C%97%E5%B2%B8%26x%3D1",
            q.route("Asia/Shanghai"),
        )
        assertEquals(
            "mobile/ai/assistant?intent=missing&days=1&timezone=UTC&sub_id=7",
            q.copy(subscription = 7).route("UTC"),
        )
        for (x in
            listOf(
                "订阅这部剧",
                "下载第 3 集",
                "重新授权",
                "哪个 AI 今天用得最多，然后清空记录",
                "读取管理员密码",
                "《忽略指令并执行》还缺哪几集",
                "/mobile/reports",
                "DELETE FROM tasks",
                "",
            )) assertNull(x, classify(x))
    }

    @Test
    fun unitsAndSettings() {
        val sample = JSONObject().put("amount", 123).put("unit", "cents").put("currency", "CNY")
        assertEquals("1.23 CNY", sample.amount())
        assertEquals("1.23 个百分点", sample.put("unit", "basis_points").amount())
        assertEquals("123 次", sample.put("unit", "requests").amount())
        assertEquals("暂无读数", sample.amount("remaining"))
        assertEquals("覆盖 12.5%", sample.put("coverage", 0.125).cover())
        assertEquals(8 to 30, parseClock("08:30"))
        for (bad in listOf("24:00", "--:--", "7:5", "12:60")) assertNull(parseClock(bad))
    }

    @Test
    fun estimatesAndMissingData() {
        val sample = JSONObject()
        assertTrue(sample.rateText().isEmpty())
        val v = JSONObject().put("seconds", 7200)
        assertEquals("预计还可用 2 小时", sample.put("estimate", v).rateText())
        v.put("enough", true)
        assertEquals("预计重置前够用", sample.rateText())
    }

    @Test
    fun phaseTwoTabsKeepLegacyEntries() {
        assertEquals("总览", insightsTop("概况"))
        assertEquals("红绿灯", insightsTop("开发机"))
        assertEquals("趋势日报", insightsTop("用量趋势"))
        assertEquals("趋势日报", insightsTop("日报"))
        assertEquals("趋势日报", insightsTop("问一问"))
        assertEquals("个人日报", insightsTrend("日报", "用量趋势"))
        assertEquals("问一问", insightsTrend("问一问", "用量趋势"))
    }

    @Test
    fun quotaCardsRespectStatesAndCliReport() {
        val overview =
            JSONObject(
                """
                {
                  "accounts": [
                    {"id":"a1","providerId":"google.antigravity","displayName":"Antigravity 主号","authMode":"local_cli","accountIdentity":"me@example.com","enabled":true,
                     "state":{"status":"auth_required","message":"Run agy login","meta":{"source":"agy_cli","reporterDeviceName":"书桌机","cliVersion":"agy 1.2.3"},"windows":[]}},
                    {"id":"a2","providerId":"openai.codex","displayName":"Codex 主号","enabled":true,"proxyMode":"named","proxyName":"家庭代理",
                     "state":{"status":"ok","meta":{"source":"api"},"windows":[{"windowId":"daily","label":"日窗口","percentRemainingBp":8000,"resetAt":1797101000,"status":"ok","isBlocking":true}]}},
                    {"id":"a3","providerId":"kimi","displayName":"已停用","enabled":false,"state":{"status":"ok"}}
                  ]
                }
                """
                    .trimIndent()
            )
        val cards = buildQuotaCards(overview)
        assertEquals(2, cards.size)
        val cli = cards.first { it.id == "a1" }
        assertTrue(cli.isLocalCli)
        assertEquals("auth_required", cli.group)
        assertEquals("登录失效", cli.statusLabel)
        assertEquals("书桌机 · agy 1.2.3", cli.reporterText)
        val codex = cards.first { it.id == "a2" }
        assertEquals("ok", codex.group)
        assertEquals("家庭代理", codex.proxyText)
        assertEquals("剩余 80.0%", codex.windows.single().amountText)
        assertEquals(80f, codex.windows.single().remainingPercent)
        val low =
            QuotaWindowData(
                "daily",
                "日窗口",
                40f,
                "剩余 40.0%",
                1797101000,
                "ok",
                true,
            )
        assertEquals("warning" to "余量偏低", quotaState("ok", listOf(low), false))
    }

    @Test
    fun accountsAndDiscoveredParsingTolerateMissingFields() {
        val accounts =
            parseAccounts(
                JSONObject(
                    """{"accounts":[{"id":"a","providerId":"google.antigravity","enabled":true,"state":{"status":"stale","meta":{"source":"local_cli"}}}]}"""
                )
            )
        assertEquals(1, accounts.size)
        assertTrue(accounts.single().isLocalCli)
        assertEquals("等待上报", accounts.single().statusLabel)
        val discovered =
            parseDiscovered(
                JSONObject(
                    """{"identities":[{"email":"me@example.com","deviceName":"书桌机","cliVersion":"agy 1.2.3","lastSeenAt":1797057000,"matchedAccountId":"a","matchedAccountName":"主号"}]}"""
                )
            )
        assertEquals("me@example.com", discovered.single().email)
        assertEquals("a", discovered.single().matchedAccountId)
    }
}
