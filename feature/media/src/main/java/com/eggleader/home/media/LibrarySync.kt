package com.eggleader.home.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class LibrarySyncResult(
    val text: String,
    val complete: Boolean = false,
    val running: Boolean = false,
    val uncertain: Boolean = false,
)

private fun JSONObject?.state() =
    this?.optString("status", optString("state"))?.uppercase().orEmpty()

private fun JSONObject?.syncIssue(): String {
    val first =
        this?.optString("error_message").orEmpty().ifBlank { this?.optString("error").orEmpty() }
            .lineSequence().first().trim().take(140)
    if (first.isBlank() || first in setOf("null", "true", "false") ||
        Regex("""[/\\<>]|https?:|token|password|authorization|secret|api[_-]?key""",
            RegexOption.IGNORE_CASE).containsMatchIn(first)
    ) return ""
    return " · $first"
}

internal fun librarySyncResult(
    response: JSONObject?,
    status: JSONObject?,
    observed: Boolean = false,
): LibrarySyncResult {
    val state = status.state().ifBlank { response.state() }
    val issue = status.syncIssue().ifBlank { response.syncIssue() }
    if (state in setOf("RUNNING", "STOPPING", "PENDING", "QUEUED", "STARTED")) {
        val progress = status?.optInt("progress", -1) ?: -1
        val title = if (state == "STOPPING") "正在停止同步" else "正在同步媒体库"
        return LibrarySyncResult(title + if (progress in 0..100) " $progress%" else "", running = true)
    }
    if (state in setOf("INTERRUPTED", "STOPPED", "CANCELLED", "CANCELED"))
        return LibrarySyncResult("同步已中断$issue")
    val incomplete = listOfNotNull(response, status).any { it.opt("complete") == false }
    if (state in setOf("FAILED", "ERROR") || listOfNotNull(response, status).any {
            it.opt("success") == false || it.optBoolean("error") || it.syncIssue().isNotBlank()
        }) {
        return LibrarySyncResult((if (incomplete) "媒体库仅部分同步" else "媒体库同步失败") + issue)
    }
    if (incomplete) return LibrarySyncResult("媒体库同步未全部完成$issue")
    if (response?.opt("complete") == true || (observed && state in setOf("SUCCESS", "COMPLETED", "DONE")))
        return LibrarySyncResult("媒体库同步完成", complete = true)
    return LibrarySyncResult("未能确认本次同步结果，请先核对同步状态", uncertain = true)
}

/** POST 只允许调用一次。响应丢失或上次仍在执行时，只读任务状态。 */
internal suspend fun synchronizeLibrary(
    read: suspend () -> JSONObject,
    submit: suspend () -> JSONObject,
    report: (String) -> Unit,
    checkOnly: Boolean,
): LibrarySyncResult = coroutineScope {
    suspend fun status(): JSONObject? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    val before = status()
    var observed = librarySyncResult(null, before).running
    if (checkOnly && !observed) {
        return@coroutineScope if (before == null) librarySyncResult(null, null)
        else if (before.state() in setOf("FAILED", "INTERRUPTED", "STOPPED", "CANCELLED"))
            librarySyncResult(null, before)
        else LibrarySyncResult("当前无进行中的同步，请核对最近记录后再决定是否同步")
    }
    var response: JSONObject? = null
    if (!checkOnly && !observed) {
        val poll = launch {
            while (isActive) {
                delay(2000)
                val current = librarySyncResult(null, status())
                if (current.running) {
                    observed = true
                    report(current.text)
                }
            }
        }
        try {
            response = submit()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A timeout does not prove that the mutation failed.
        } finally {
            poll.cancel()
            poll.join()
        }
    }
    repeat(60) {
        val latest = status()
        val started = latest?.optString("started_at").orEmpty()
        val changed = before != null && started.isNotBlank() && started != "null" &&
            started != before.optString("started_at")
        val result = librarySyncResult(response, latest, observed || changed)
        if (!result.running) return@coroutineScope result
        observed = true
        report(result.text)
        delay(2000)
    }
    LibrarySyncResult("同步仍在进行，请稍后核对状态", uncertain = true)
}
