package com.example.a3dcompare.ui.product

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.a3dcompare.data.commerce.CommercePlatform
import com.example.a3dcompare.data.commerce.CommerceRules
import com.example.a3dcompare.data.commerce.Product
import com.example.a3dcompare.data.commerce.StockStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 商品模块的公共视觉组件。
 *
 * 统一放这里的理由：列表卡片、详情页、编辑页都要展示「平台徽标 / 价格 / 标签 / 图片」，
 * 三处各写一遍很容易出现圆角、字重、配色不一致，正是需求里要避免的「视觉粗糙」。
 */

/** 卡片/图片统一圆角，和模型库的 14dp 保持一致。 */
internal val ProductCardShape = RoundedCornerShape(14.dp)

/** 本地图片展示：线程外采样解码 + 失败时退化为占位图标。 */
@Composable
fun LocalProductImage(
    path: String?,
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = ProductCardShape,
    fallback: ImageVector = Icons.Filled.ShoppingCart,
    contentScale: ContentScale = ContentScale.Crop,
    maxDecodeSizePx: Int = 640
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = path, key2 = maxDecodeSizePx) {
        value = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) { decodeSampled(path, maxDecodeSizePx) }
        }
    }

    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
    ) {
        val current = bitmap
        if (current != null) {
            androidx.compose.foundation.Image(
                bitmap = current,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale
            )
        } else {
            Icon(
                imageVector = fallback,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

/**
 * 按目标尺寸做整数倍降采样后解码。
 *
 * 商品图动辄几 MB、4000px 宽，列表里直接解码整张会 OOM；这里先读边界再算 inSampleSize，
 * 只解一次、不解码两遍。
 */
private fun decodeSampled(path: String, maxSizePx: Int): ImageBitmap? {
    val file = File(path)
    if (!file.exists() || file.length() <= 0L) return null

    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null

        var sample = 1
        while (width / (sample * 2) >= maxSizePx || height / (sample * 2) >= maxSizePx) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, options)?.asImageBitmap()
    } catch (error: Exception) {
        null
    }
}

/** 平台徽标，颜色按平台区分，让列表一眼能看出货源。 */
@Composable
fun PlatformBadge(platform: CommercePlatform, modifier: Modifier = Modifier) {
    val color = platformColor(platform)
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = platform.label,
            style = MaterialTheme.typography.labelSmall,
            color = color
        )
    }
}

/** 库存状态徽标（有货 / 无货 / 预售 …）。 */
@Composable
fun StockBadge(status: StockStatus, modifier: Modifier = Modifier) {
    val color = when (status) {
        StockStatus.IN_STOCK -> MaterialTheme.colorScheme.primary
        StockStatus.LOW_STOCK -> MaterialTheme.colorScheme.tertiary
        StockStatus.OUT_OF_STOCK -> MaterialTheme.colorScheme.error
        StockStatus.PREORDER -> MaterialTheme.colorScheme.secondary
        StockStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(text = status.label, style = MaterialTheme.typography.labelSmall, color = color)
    }
}

@Composable
private fun platformColor(platform: CommercePlatform) = when (platform) {
    CommercePlatform.TAOBAO -> MaterialTheme.colorScheme.error
    CommercePlatform.JD -> MaterialTheme.colorScheme.primary
    CommercePlatform.PINDUODUO -> MaterialTheme.colorScheme.tertiary
    CommercePlatform.DOUYIN -> MaterialTheme.colorScheme.secondary
    CommercePlatform.MANUAL -> MaterialTheme.colorScheme.onSurfaceVariant
    CommercePlatform.OTHER -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** 价格，统一走 CommerceRules 保证三处格式一致。 */
@Composable
fun PriceText(
    priceMinor: Long?,
    currency: String,
    modifier: Modifier = Modifier,
    style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium
) {
    Text(
        text = CommerceRules.priceText(priceMinor, currency),
        modifier = modifier,
        style = style,
        fontWeight = FontWeight.SemiBold,
        color = if (priceMinor == null) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onSurface
        }
    )
}

/** 标签行；[max] 控制最多展示几个，避免长标签把卡片撑高。 */
@Composable
fun TagRow(tags: List<String>, modifier: Modifier = Modifier, max: Int = 4) {
    if (tags.isEmpty()) return
    val shown = tags.take(max)
    val rest = tags.size - shown.size
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shown.forEach { tag ->
            Box(
                modifier = Modifier
                    .background(
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        RoundedCornerShape(6.dp)
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = tag,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (rest > 0) {
            Text(
                text = "+$rest",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** 分区卡片：详情页每个信息块（SKU / 模型 / 图片）统一外观。 */
@Composable
fun ProductSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
        )
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

/** 页面级加载态：居中进度 + 说明，替代「白屏」。 */
@Composable
fun ProductLoadingState(text: String = "正在加载…", modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
        Spacer(Modifier.height(12.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 列表骨架屏：加载中也能看出页面结构，比纯转圈更少「卡住感」。 */
@Composable
fun ProductListSkeleton(modifier: Modifier = Modifier, rows: Int = 4) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(rows) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = ProductCardShape,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)
                )
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    )
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Box(
                            Modifier
                                .fillMaxWidth(0.6f)
                                .height(12.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        )
                        Spacer(Modifier.height(8.dp))
                        Box(
                            Modifier
                                .fillMaxWidth(0.35f)
                                .height(10.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        )
                    }
                }
            }
        }
    }
}

/** 详情页顶部摘要（品牌 · 平台 · 价格），列表与详情共用一致的排版节奏。 */
@Composable
fun ProductMetaLine(product: Product, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PlatformBadge(product.platform)
        val brand = product.brand
        if (!brand.isNullOrBlank()) {
            Text(
                text = brand,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
