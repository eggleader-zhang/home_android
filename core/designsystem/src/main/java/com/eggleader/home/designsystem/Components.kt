package com.eggleader.home.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 标记当前页面是否已由外层 HomeBackdrop 绘制背景，避免嵌套重复绘制。 */
private val LocalBackdropActive = staticCompositionLocalOf { false }

/**
 * 双主题背景：Cyberpunk 绘制低对比静态技术网格，Liquid Glass 绘制柔和径向光晕壁纸。
 * 兼容 API 26+，不依赖 RenderEffect；嵌套使用时自动复用外层背景。
 */
@Composable
fun HomeBackdrop(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val tokens = LocalHomeTokens.current
    val active = LocalBackdropActive.current
    if (active) {
        Box(modifier, content = content)
        return
    }
    Box(modifier.fillMaxSize().background(tokens.bgApp)) {
        Canvas(Modifier.matchParentSize()) {
            if (tokens.isLiquid) {
                // Liquid Glass：四组低饱和柔和径向光晕，深浅模式分别配色。
                val glows =
                    if (tokens.isDark)
                        listOf(
                            Triple(
                                Offset(size.width * 0.12f, size.height * 0.16f),
                                size.maxDimension * 0.64f,
                                Color(0xFF3F6FD8).copy(alpha = 0.34f),
                            ),
                            Triple(
                                Offset(size.width * 0.90f, size.height * 0.12f),
                                size.maxDimension * 0.56f,
                                Color(0xFF2BA6B8).copy(alpha = 0.26f),
                            ),
                            Triple(
                                Offset(size.width * 0.80f, size.height * 0.84f),
                                size.maxDimension * 0.68f,
                                Color(0xFF7B5BD6).copy(alpha = 0.28f),
                            ),
                            Triple(
                                Offset(size.width * 0.14f, size.height * 0.88f),
                                size.maxDimension * 0.58f,
                                Color(0xFF2E86A8).copy(alpha = 0.22f),
                            ),
                        )
                    else
                        listOf(
                            Triple(
                                Offset(size.width * 0.10f, size.height * 0.14f),
                                size.maxDimension * 0.62f,
                                Color(0xFF9DBDF5).copy(alpha = 0.38f),
                            ),
                            Triple(
                                Offset(size.width * 0.90f, size.height * 0.10f),
                                size.maxDimension * 0.54f,
                                Color(0xFF9FE1E8).copy(alpha = 0.32f),
                            ),
                            Triple(
                                Offset(size.width * 0.82f, size.height * 0.86f),
                                size.maxDimension * 0.64f,
                                Color(0xFFC4B5F5).copy(alpha = 0.30f),
                            ),
                            Triple(
                                Offset(size.width * 0.12f, size.height * 0.90f),
                                size.maxDimension * 0.56f,
                                Color(0xFFA6D2F0).copy(alpha = 0.28f),
                            ),
                        )
                glows.forEach { (center, radius, color) ->
                    drawRect(
                        brush =
                            Brush.radialGradient(
                                colors = listOf(color, Color.Transparent),
                                center = center,
                                radius = radius.coerceAtLeast(1f),
                            )
                    )
                }
            } else {
                // Cyberpunk：40dp 间距的静态技术网格。
                val step = 40.dp.toPx()
                val stroke = 1.dp.toPx()
                var x = 0f
                while (x <= size.width) {
                    drawLine(
                        tokens.gridColor,
                        Offset(x, 0f),
                        Offset(x, size.height),
                        strokeWidth = stroke,
                    )
                    x += step
                }
                var y = 0f
                while (y <= size.height) {
                    drawLine(
                        tokens.gridColor,
                        Offset(0f, y),
                        Offset(size.width, y),
                        strokeWidth = stroke,
                    )
                    y += step
                }
            }
        }
        CompositionLocalProvider(LocalBackdropActive provides true) { content() }
    }
}

/**
 * 焦点框：Cyberpunk 为 1dp 主色边框加左上/右下 L 型角标；
 * Liquid Glass 退化为圆角高光内描边玻璃框。
 */
@Composable
fun Modifier.cyberFocusFrame(accent: Color, cornerColor: Color): Modifier {
    val tokens = LocalHomeTokens.current
    return if (tokens.isLiquid) {
        val radius = tokens.cardRadius
        drawWithContent {
            drawContent()
            val stroke = 1.dp.toPx()
            val corner = CornerRadius(radius.toPx(), radius.toPx())
            drawRoundRect(
                color = tokens.borderLight,
                style = Stroke(width = stroke),
                cornerRadius = corner,
            )
            // 内侧高光描边，增强玻璃质感。
            if (size.width > stroke * 5f && size.height > stroke * 5f) {
                val inset = stroke * 1.8f
                drawRoundRect(
                    color = Color.White.copy(alpha = if (tokens.isDark) 0.24f else 0.55f),
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2f, size.height - inset * 2f),
                    cornerRadius =
                        CornerRadius(
                            (radius.toPx() - inset).coerceAtLeast(0f),
                            (radius.toPx() - inset).coerceAtLeast(0f),
                        ),
                    style = Stroke(width = stroke * 0.7f),
                )
            }
        }
    } else {
        drawWithContent {
            drawContent()
            val stroke = 1.dp.toPx()
            drawRect(color = accent, style = Stroke(width = stroke))
            val arm = 12.dp.toPx()
            val cornerStroke = 2.dp.toPx()
            // 左上角 L 型角标。
            drawLine(
                cornerColor,
                Offset(0f, cornerStroke / 2f),
                Offset(arm, cornerStroke / 2f),
                strokeWidth = cornerStroke,
                cap = StrokeCap.Square,
            )
            drawLine(
                cornerColor,
                Offset(cornerStroke / 2f, 0f),
                Offset(cornerStroke / 2f, arm),
                strokeWidth = cornerStroke,
                cap = StrokeCap.Square,
            )
            // 右下角 L 型角标。
            drawLine(
                cornerColor,
                Offset(size.width - arm, size.height - cornerStroke / 2f),
                Offset(size.width, size.height - cornerStroke / 2f),
                strokeWidth = cornerStroke,
                cap = StrokeCap.Square,
            )
            drawLine(
                cornerColor,
                Offset(size.width - cornerStroke / 2f, size.height - arm),
                Offset(size.width - cornerStroke / 2f, size.height),
                strokeWidth = cornerStroke,
                cap = StrokeCap.Square,
            )
        }
    }
}

/** 页面标题区：Cyberpunk 展示大写 Mono 眉标与 52×2dp 青色短线；Liquid 使用柔和排版。 */
@Composable
fun HomePageHeader(
    eyebrow: String,
    title: String,
    modifier: Modifier = Modifier,
    rightContent: (@Composable RowScope.() -> Unit)? = null,
) {
    val tokens = LocalHomeTokens.current
    Row(
        modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (eyebrow.isNotBlank()) {
                Text(
                    eyebrow.uppercase(),
                    style =
                        MaterialTheme.typography.labelMedium.copy(
                            fontFamily = HomeMonoFont,
                            letterSpacing = MaterialTheme.typography.labelMedium.letterSpacing,
                        ),
                    color = if (tokens.isLiquid) tokens.textTertiary else tokens.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!tokens.isLiquid) {
                Box(Modifier.width(52.dp).height(2.dp).background(tokens.accent))
            }
        }
        if (rightContent != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = rightContent,
            )
        }
    }
}

/** 语义徽标：Liquid 为胶囊，Cyberpunk 为直角；可选状态圆点与等宽字体。 */
@Composable
fun HomeBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    dot: Boolean = false,
    mono: Boolean = false,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(if (tokens.isLiquid) 999.dp else tokens.controlRadius)
    Row(
        modifier
            .clip(shape)
            .background(color.copy(alpha = 0.14f))
            .border(1.dp, color.copy(alpha = 0.42f), shape)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dot) HomeStatusLamp(color = color, size = 6.dp)
        Text(
            text,
            color = color,
            style =
                MaterialTheme.typography.labelMedium.copy(
                    fontFamily = if (mono) HomeMonoFont else MaterialTheme.typography.labelMedium.fontFamily
                ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 分段式导航条：统一容器底色、选中高亮块与细边框，支持水平滚动防溢出。 */
@Composable
fun <T> HomeSectionTabs(
    items: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    itemHorizontalPadding: Dp = 12.dp,
) {
    val tokens = LocalHomeTokens.current
    val containerShape = RoundedCornerShape(tokens.controlRadius)
    Row(
        modifier
            .horizontalScroll(rememberScrollState())
            .clip(containerShape)
            .background(tokens.bgInner)
            .border(1.dp, tokens.border, containerShape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            val active = item == selected
            val itemShape = RoundedCornerShape((tokens.controlRadius - 3.dp).coerceAtLeast(0.dp))
            val itemModifier =
                Modifier
                    .clip(itemShape)
                    .background(if (active) tokens.bgActive else Color.Transparent)
                    .then(
                        if (active && !tokens.isLiquid)
                            Modifier.border(1.dp, tokens.accent.copy(alpha = 0.55f), itemShape)
                        else Modifier
                    )
                    .clickable { onSelect(item) }
                    .padding(horizontal = itemHorizontalPadding, vertical = 7.dp)
            Text(
                label(item),
                Modifier.then(itemModifier),
                color =
                    if (active) {
                        if (tokens.isLiquid) tokens.accent else tokens.textPrimary
                    } else tokens.textSecondary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
            )
        }
    }
}

/** 进度条：轨道使用 tokens.bgTrack，并按 controlRadius 自动圆角或直角。 */
@Composable
fun HomeProgressBar(
    progress: Float,
    color: Color,
    modifier: Modifier = Modifier,
    height: Dp = 6.dp,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.controlRadius)
    val fraction = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
    Box(
        modifier.fillMaxWidth().height(height).clip(shape).background(tokens.bgTrack)
    ) {
        Box(
            Modifier.fillMaxWidth(fraction)
                .fillMaxHeight()
                .clip(shape)
                .background(color)
        )
    }
}

/** 轻量 Canvas 趋势微图：兼容空列表、单点和平坦数据。 */
@Composable
fun HomeSparkline(points: List<Float>, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(36.dp)) {
        if (points.isEmpty() || size.width <= 0f || size.height <= 0f) return@Canvas
        val pad = 2.dp.toPx()
        val width = size.width - pad * 2f
        val height = size.height - pad * 2f
        if (points.size == 1 || width <= 0f || height <= 0f) {
            val y = size.height / 2f
            drawLine(
                color.copy(alpha = 0.7f),
                Offset(pad, y),
                Offset(size.width - pad, y),
                strokeWidth = 1.5.dp.toPx(),
                cap = StrokeCap.Round,
            )
            return@Canvas
        }
        val min = points.min()
        val max = points.max()
        val range = (max - min).takeIf { it > 1e-6f } ?: 1f
        val line = Path()
        points.forEachIndexed { index, value ->
            val x = pad + width * index / (points.size - 1).toFloat()
            val y = pad + height * (1f - (value - min) / range)
            if (index == 0) line.moveTo(x, y) else line.lineTo(x, y)
        }
        // 折线下方柔和渐变填充。
        val fill =
            Path().apply {
                addPath(line)
                lineTo(size.width - pad, size.height - pad)
                lineTo(pad, size.height - pad)
                close()
            }
        drawPath(
            fill,
            Brush.verticalGradient(
                colors = listOf(color.copy(alpha = 0.26f), Color.Transparent),
                startY = 0f,
                endY = size.height,
            ),
        )
        drawPath(
            line,
            color,
            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/**
 * 计算趋势图纵轴范围：安全处理空列表、单点、全 0 与全部相等的数据，
 * 确保返回有限且非零的区间，避免 Canvas 绘制时出现 NaN 或除零异常。
 */
fun homeTrendRange(values: List<Float>): Pair<Float, Float> {
    val finite = values.map { if (it.isFinite()) it else 0f }
    if (finite.isEmpty()) return 0f to 1f
    val min = finite.minOrNull() ?: 0f
    val max = finite.maxOrNull() ?: 0f
    val diff = max - min
    if (!diff.isFinite() || kotlin.math.abs(diff) <= 1e-6f) {
        // 全 0 使用 0..1 作为安全基线；其余等值数据在上下留出对称边距。
        if (kotlin.math.abs(max) <= 1e-6f) return 0f to 1f
        val pad = kotlin.math.abs(max) * 0.12f + 1f
        val lo = min - pad
        val hi = max + pad
        return if (hi > lo && lo.isFinite() && hi.isFinite()) lo to hi else 0f to 1f
    }
    return min to max
}

/**
 * 自动抽稀日期刻度索引：最多保留首、中、尾三个标签，避免窄屏下互相重叠。
 */
fun homeTrendTickIndexes(count: Int): List<Int> {
    if (count <= 0) return emptyList()
    if (count == 1) return listOf(0)
    if (count == 2) return listOf(0, 1)
    if (count <= 4) return (0 until count).toList()
    return listOf(0, count / 2, count - 1).distinct()
}

/**
 * 原生 Canvas 折线/面积趋势图：包含水平网格、渐变面积、末位/峰值高亮节点与等宽日期刻度。
 * 自动适配 Cyberpunk（硬朗折线/霓虹色）与 Liquid Glass（平滑曲线/柔光）两套主题令牌。
 */
@Composable
fun HomeTrendChart(
    points: List<Float>,
    modifier: Modifier = Modifier,
    labels: List<String> = emptyList(),
    color: Color = LocalHomeTokens.current.accent,
    height: Dp = 160.dp,
    maxText: String = "",
    currentText: String = "",
    emptyText: String = "暂无趋势数据",
    gridLines: Int = 4,
) {
    val tokens = LocalHomeTokens.current
    val finitePoints = remember(points) { points.map { if (it.isFinite()) it else 0f } }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 可选 Y 轴最大值与当前值摘要。
        if (maxText.isNotBlank() || currentText.isNotBlank()) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (maxText.isNotBlank())
                    Text(
                        "峰值 $maxText",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont
                            ),
                        color = tokens.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                if (currentText.isNotBlank())
                    Text(
                        "当前 $currentText",
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = HomeMonoFont,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
        }
        if (finitePoints.isEmpty()) {
            Box(
                Modifier.fillMaxWidth()
                    .height(height)
                    .clip(RoundedCornerShape(tokens.controlRadius))
                    .background(tokens.bgInner),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    emptyText,
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace
                        ),
                    color = tokens.textTertiary,
                )
            }
        } else {
            Canvas(Modifier.fillMaxWidth().height(height)) {
                if (size.width <= 0f || size.height <= 0f) return@Canvas
                val padX = 8.dp.toPx()
                val padTop = 10.dp.toPx()
                val padBottom = 8.dp.toPx()
                val chartW = size.width - padX * 2f
                val chartH = size.height - padTop - padBottom
                if (chartW <= 0f || chartH <= 0f) return@Canvas
                val lines = gridLines.coerceIn(2, 6)
                val gridColor =
                    if (tokens.isLiquid) tokens.border.copy(alpha = 0.55f)
                    else tokens.border.copy(alpha = 0.78f)
                // 水平网格基线：Cyberpunk 使用虚线，Liquid 使用细实线。
                val gridEffect =
                    if (tokens.isLiquid) null
                    else
                        PathEffect.dashPathEffect(
                            floatArrayOf(4.dp.toPx(), 4.dp.toPx()),
                            0f,
                        )
                for (i in 0 until lines) {
                    val y = padTop + chartH * i / (lines - 1).toFloat()
                    drawLine(
                        gridColor,
                        Offset(padX, y),
                        Offset(size.width - padX, y),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = gridEffect,
                    )
                }
                val (lo, hi) = homeTrendRange(finitePoints)
                val range = (hi - lo).takeIf { it.isFinite() && it > 1e-6f } ?: 1f
                val count = finitePoints.size
                val offsets =
                    List(count) { index ->
                        val x =
                            if (count == 1) padX + chartW / 2f
                            else padX + chartW * index / (count - 1).toFloat()
                        val value = ((finitePoints[index] - lo) / range).coerceIn(0f, 1f)
                        val y = padTop + chartH * (1f - value)
                        Offset(x, y)
                    }
                val line = Path()
                if (count == 1) {
                    // 单点：以水平短线展示并高亮节点。
                    val y = offsets[0].y
                    line.moveTo(padX, y)
                    line.lineTo(size.width - padX, y)
                } else if (tokens.isLiquid) {
                    // Liquid Glass：二次贝塞尔平滑曲线，贴合柔光主题。
                    line.moveTo(offsets[0].x, offsets[0].y)
                    for (i in 1 until count) {
                        val prev = offsets[i - 1]
                        val cur = offsets[i]
                        val midX = (prev.x + cur.x) / 2f
                        val midY = (prev.y + cur.y) / 2f
                        line.quadraticTo(prev.x, prev.y, midX, midY)
                        if (i == count - 1) line.lineTo(cur.x, cur.y)
                    }
                } else {
                    // Cyberpunk：保留硬朗折线与直角转折。
                    line.moveTo(offsets[0].x, offsets[0].y)
                    for (i in 1 until count) line.lineTo(offsets[i].x, offsets[i].y)
                }
                // 由主题强调色向下淡出的垂直渐变面积。
                val fill =
                    Path().apply {
                        addPath(line)
                        lineTo(offsets.last().x, padTop + chartH)
                        lineTo(offsets.first().x, padTop + chartH)
                        close()
                    }
                drawPath(
                    fill,
                    Brush.verticalGradient(
                        colors =
                            listOf(
                                color.copy(alpha = if (tokens.isLiquid) 0.30f else 0.22f),
                                color.copy(alpha = 0.03f),
                                Color.Transparent,
                            ),
                        startY = padTop,
                        endY = padTop + chartH,
                    ),
                )
                // 主题化描边：Liquid 柔光圆角，Cyberpunk 硬朗霓虹线。
                if (tokens.isLiquid) {
                    drawPath(
                        line,
                        color.copy(alpha = 0.18f),
                        style =
                            Stroke(
                                width = 7.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                    )
                    drawPath(
                        line,
                        color,
                        style =
                            Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                    )
                } else {
                    drawPath(
                        line,
                        color.copy(alpha = 0.16f),
                        style =
                            Stroke(
                                width = 5.dp.toPx(),
                                cap = StrokeCap.Square,
                                join = StrokeJoin.Miter,
                            ),
                    )
                    drawPath(
                        line,
                        color,
                        style =
                            Stroke(
                                width = 2.dp.toPx(),
                                cap = StrokeCap.Square,
                                join = StrokeJoin.Miter,
                            ),
                    )
                }
                // 高亮末位节点与峰值节点，便于快速定位关键数据。
                val highlight =
                    buildSet {
                        add(offsets.lastIndex)
                        val maxIndex = finitePoints.indices.maxByOrNull { finitePoints[it] }
                        if (maxIndex != null) add(maxIndex)
                    }
                highlight.forEach { index ->
                    val p = offsets[index]
                    drawCircle(color.copy(alpha = 0.22f), radius = 8.dp.toPx(), center = p)
                    drawCircle(tokens.bgCard, radius = 4.8.dp.toPx(), center = p)
                    drawCircle(color, radius = 3.2.dp.toPx(), center = p)
                }
            }
        }
        // 底部日期刻度标签：等宽字体 + 自动抽稀。
        if (labels.isNotEmpty()) {
            val indexes = homeTrendTickIndexes(labels.size)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                indexes.forEach { index ->
                    Text(
                        labels.getOrElse(index) { "" },
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                            ),
                        color = tokens.textTertiary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 状态指示灯：带微弱外圈光晕。 */
@Composable
fun HomeStatusLamp(color: Color, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val canvasSize = size * 1.9f
    Canvas(modifier.size(canvasSize)) {
        val inner = size.toPx() / 2f
        drawCircle(color.copy(alpha = 0.22f), radius = inner * 1.65f, center = center)
        drawCircle(color, radius = inner, center = center)
    }
}

/** 统一双主题卡片：自动应用卡片底色、圆角、描边、可选强调条与焦点框。 */
@Composable
fun HomeCard(
    modifier: Modifier = Modifier,
    accentBarColor: Color? = null,
    focus: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = LocalHomeTokens.current
    val shape = RoundedCornerShape(tokens.cardRadius)
    var boxModifier =
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.bgCard)
            .border(1.dp, tokens.border, shape)
    if (focus) boxModifier = boxModifier.cyberFocusFrame(tokens.accent, tokens.danger)
    if (onClick != null) boxModifier = boxModifier.clickable(onClick = onClick)
    Column(boxModifier) {
        if (accentBarColor != null) {
            Box(Modifier.fillMaxWidth().height(2.dp).background(accentBarColor))
        }
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}
