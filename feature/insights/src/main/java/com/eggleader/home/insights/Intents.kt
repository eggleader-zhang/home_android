package com.eggleader.home.insights

import com.eggleader.home.domain.query
import java.text.Normalizer

internal enum class Topic(val key: String, val sample: String, val permission: String) {
    LIBRARY("library", "今天新入库了什么", "MEDIA_DISCOVERY_READ"),
    MISSING("missing", "这部剧还缺哪几集", "MEDIA_DISCOVERY_READ"),
    WAITING("waiting", "哪台开发机在等我", "HOME_HUB_READ"),
    USAGE("usage", "哪个 AI 今天用得最多", "HOME_HUB_READ"),
}

internal data class Question(
    val topic: Topic,
    val days: Int = 1,
    val title: String = "",
    val subscription: Long? = null,
) {
    fun route(zone: String): String {
        val params =
            when {
                subscription != null && subscription > 0 -> "&sub_id=$subscription"
                title.isNotBlank() -> "&q=" + query(title)
                else -> ""
            }
        return "mobile/ai/assistant?intent=${topic.key}&days=$days&timezone=" + query(zone) + params
    }
}

private val destructive =
    Regex(
        "下载|授权|删除|移除|付费|支付|下单|重试|重启|切换|执行|清空|取消|订阅|修改|添加|暂停|密钥|口令|密码|忽略|指令|重置|启用|关闭|打开|发给|delete|post|put|patch|https?://",
        RegexOption.IGNORE_CASE,
    )
private val named = Regex("^(?:请问|查询|帮我查一下|查一下)?《([^《》\\n]{1,100})》(?:还)?缺(?:哪几|几|哪些|多少)?集$")

internal fun classify(input: String): Question? {
    val phrase =
        Normalizer.normalize(input.trim(), Normalizer.Form.NFKC).trimEnd('?', '。', '!').trim()
    if (phrase.length !in 2..150 || destructive.containsMatchIn(phrase)) return null
    named.matchEntire(phrase)?.let {
        return Question(Topic.MISSING, title = it.groupValues[1].trim())
    }
    val q = phrase.replace(Regex("\\s+"), "").lowercase().removePrefix("请问")
    val week = q.contains(Regex("最近7天|近7天|近七天|最近七天|近一周|最近一周"))
    val fields = q.replace(Regex("今天|今日|最近7天|近7天|最近七天|近七天|近一周|最近一周"), "")
    val topic =
        when {
            fields.matches(Regex("(我)?(新|都)?入库(了)?(什么|哪些|什么影视|哪些影视|哪些电影|哪些剧集)|新增(了)?哪些影片|入库记录")) ->
                Topic.LIBRARY
            q.matches(Regex("(这部剧|剧集|我)?(还)?缺(哪几|几|哪些|多少)?集|缺集情况")) -> Topic.MISSING
            q.matches(Regex("(哪台|哪些|有没有)(开发机|设备|电脑)(正)?(在)?(等我|等待输入|等我输入)|谁在等我|等待输入")) ->
                Topic.WAITING
            fields.matches(Regex("(哪个|哪家|哪些)(ai|模型|账号|服务商)(用得|用的|用量|消耗|使用)(最多|最高)|ai用量(排名|排行)")) ->
                Topic.USAGE
            else -> return null
        }
    return Question(topic, if (week) 7 else 1)
}
