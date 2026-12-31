package com.eggleader.home

import androidx.compose.foundation.layout.*
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.eggleader.home.designsystem.Detail
import org.json.JSONObject

/** 继续翻页依据服务端原始行数和总数，解析时丢弃无效项不会改变偏移。 */
internal data class HubPage<T>(
    val rows: List<T>,
    val more: Boolean,
    val total: Long?,
    val beforeId: Long? = null,
) : List<T> by rows

internal class HubPager(val size: Int) {
    var page by mutableIntStateOf(1)
        private set

    private val anchors = mutableMapOf<Int, Long>()

    internal fun next(data: HubPage<*>) {
        if (!data.more) return
        if (data.beforeId != null) anchors[page + 1] = data.beforeId else anchors.remove(page + 1)
        page++
    }

    fun path(route: String, numbered: Boolean = false): String {
        val join = if ('?' in route) "&" else "?"
        val args = if (numbered) "page=$page" else anchors[page]?.let { "before_id=$it&limit=$size" }
            ?: "skip=${(page - 1) * size}&limit=$size"
        return route + join + args
    }

    fun <T> parse(data: JSONObject, decode: (JSONObject) -> List<T>): HubPage<T> {
        val rows = decode(data)
        val count = data.optJSONArray("items")?.length() ?: rows.size
        val total = data.anyLong("total")?.takeIf { it >= 0 }
        val more = when {
            data.has("has_more") -> data.optBoolean("has_more")
            data.has("more") -> data.optBoolean("more")
            total != null -> page.toLong() * data.optInt("page_size", size) < total
            else -> count >= size
        }
        val last = if (data.optBoolean("cursor_supported") && count > 0)
            data.optJSONArray("items")?.optJSONObject(count - 1)?.optLong("id")?.takeIf { it > 0 }
        else null
        return HubPage(rows, more && count > 0 && (last == null || last != anchors[page]), total, last)
    }

    @Composable
    fun Controls(state: HubRemote<HubPage<*>>) {
        Controls((state as? HubRemote.Ok)?.value, state == HubRemote.Loading)
    }

    @Composable
    fun Controls(data: HubPage<*>?, loading: Boolean) {
        val more = data?.more == true
        if (page <= 1 && !more) return
        val shown = page
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ if (page == shown && shown > 1) page-- },
                enabled = page > 1 && !loading) { Text("上一页") }
            Detail("第 $shown 页" + (data?.total?.let { " · 共 $it 条" } ?: ""))
            TextButton({ if (page == shown && data != null) next(data) }, enabled = more) { Text("下一页") }
        }
    }
}

@Composable
internal fun rememberHubPager(key: Any?, size: Int = 30) =
    remember(key, size) { HubPager(size) }
