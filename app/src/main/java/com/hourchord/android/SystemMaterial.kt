package com.hourchord.android

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sign

internal data class GlassViewport(val origin: Offset, val size: IntSize)

internal class GlassScene(
    val target: WallpaperTarget,
    val mode: SurfaceMaterial,
    val image: Bitmap?,
    val texture: Bitmap?,
    val viewport: State<GlassViewport>,
)

internal val LocalGlassScene = compositionLocalOf<GlassScene?> { null }

/**
 * 纯 CPU 3 遍可分离盒式模糊，仅在后台线程作用于低分辨率背景采样纹理，API 28+ 全兼容。
 */
internal fun blurBitmapInPlace(bitmap: Bitmap, radius: Int) {
    if (!bitmap.isMutable || bitmap.width <= 1 || bitmap.height <= 1 || radius < 1) return
    val w = bitmap.width
    val h = bitmap.height
    val r = radius.coerceIn(1, 24)
    val pixels = IntArray(w * h)
    val scratch = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    repeat(3) {
        boxBlurHorizontal(pixels, scratch, w, h, r)
        boxBlurVertical(scratch, pixels, w, h, r)
    }
    bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
}

private fun boxBlurHorizontal(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
    val div = radius * 2 + 1
    for (y in 0 until h) {
        val row = y * w
        var sa = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (i in -radius..radius) {
            val p = src[row + i.coerceIn(0, w - 1)]
            sa += (p ushr 24) and 0xFF
            sr += (p ushr 16) and 0xFF
            sg += (p ushr 8) and 0xFF
            sb += p and 0xFF
        }
        for (x in 0 until w) {
            dst[row + x] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
            val oldP = src[row + (x - radius).coerceIn(0, w - 1)]
            val newP = src[row + (x + radius + 1).coerceIn(0, w - 1)]
            sa += ((newP ushr 24) and 0xFF) - ((oldP ushr 24) and 0xFF)
            sr += ((newP ushr 16) and 0xFF) - ((oldP ushr 16) and 0xFF)
            sg += ((newP ushr 8) and 0xFF) - ((oldP ushr 8) and 0xFF)
            sb += (newP and 0xFF) - (oldP and 0xFF)
        }
    }
}

private fun boxBlurVertical(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int) {
    val div = radius * 2 + 1
    for (x in 0 until w) {
        var sa = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (i in -radius..radius) {
            val p = src[i.coerceIn(0, h - 1) * w + x]
            sa += (p ushr 24) and 0xFF
            sr += (p ushr 16) and 0xFF
            sg += (p ushr 8) and 0xFF
            sb += p and 0xFF
        }
        for (y in 0 until h) {
            dst[y * w + x] = ((sa / div) shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
            val oldP = src[(y - radius).coerceIn(0, h - 1) * w + x]
            val newP = src[(y + radius + 1).coerceIn(0, h - 1) * w + x]
            sa += ((newP ushr 24) and 0xFF) - ((oldP ushr 24) and 0xFF)
            sr += ((newP ushr 16) and 0xFF) - ((oldP ushr 16) and 0xFF)
            sg += ((newP ushr 8) and 0xFF) - ((oldP ushr 8) and 0xFF)
            sb += (newP and 0xFF) - (oldP and 0xFF)
        }
    }
}

@Composable
internal fun MaterialWallpaperHost(target: WallpaperTarget, content: @Composable () -> Unit) {
    val appearance = LocalAppearance.current
    val effective = appearance.effectiveMaterial
    val selection = appearance[target]
    val hasRichBackdrop = !selection.preset.isFlat || selection.active != null
    val needLiquid = effective == SurfaceMaterial.LIQUID && Build.VERSION.SDK_INT >= 29
    val needFrostedBlur = effective == SurfaceMaterial.FROSTED && hasRichBackdrop
    val activeMode = when {
        needLiquid -> SurfaceMaterial.LIQUID
        needFrostedBlur -> SurfaceMaterial.FROSTED
        else -> null
    }
    val dark = LocalDark.current
    val image = if (activeMode != null) rememberWallpaperImage(selection.active?.fileName) else null
    val viewport = remember { mutableStateOf(GlassViewport(Offset.Zero, IntSize.Zero)) }
    val size by remember { derivedStateOf { viewport.value.size } }
    // 切换主题或壁纸时保留上一帧纹理直至新纹理就绪，消除材质闪跳
    var texture by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(activeMode, selection.preset, dark, image, size) {
        if (activeMode == null) {
            texture = null
        } else if (size.width > 0 && size.height > 0) {
            val maxEdge = if (activeMode == SurfaceMaterial.LIQUID) 360f else 180f
            val sampleScale = maxEdge / maxOf(size.width, size.height)
            texture = withContext(Dispatchers.Default) {
                renderWallpaperTexture(
                    selection.preset,
                    dark,
                    image,
                    (size.width * sampleScale).roundToInt().coerceAtLeast(1),
                    (size.height * sampleScale).roundToInt().coerceAtLeast(1),
                ).also { bmp ->
                    if (activeMode == SurfaceMaterial.FROSTED) blurBitmapInPlace(bmp, radius = 10)
                }
            }
        }
    }
    val sceneMode = activeMode ?: effective
    val scene = remember(target, sceneMode, image, texture, viewport) {
        GlassScene(target, sceneMode, image, texture, viewport)
    }
    val positioning = if (activeMode != null) Modifier.onGloballyPositioned { coords ->
        val next = GlassViewport(coords.positionInRoot(), coords.size)
        if (viewport.value != next) viewport.value = next
    } else Modifier
    Box(Modifier.fillMaxSize().then(positioning)) {
        CompositionLocalProvider(LocalGlassScene provides scene.takeIf { activeMode != null }, content = content)
    }
}

private fun buildMaterialShapePath(width: Float, height: Float, radius: Float, inset: Float = 0f): Path {
    val w = (width - inset * 2f).coerceAtLeast(0f)
    val h = (height - inset * 2f).coerceAtLeast(0f)
    val r = (radius - inset).coerceAtLeast(0f)
    val halfMin = minOf(w, h) / 2f
    return if (r >= halfMin - 0.5f) {
        Path().apply {
            addRoundRect(
                RoundRect(
                    left = inset,
                    top = inset,
                    right = inset + w,
                    bottom = inset + h,
                    cornerRadius = CornerRadius(r),
                ),
            )
        }
    } else {
        buildContinuousRoundedPath(width, height, radius, radius, radius, radius, inset = inset)
    }
}

@Composable
internal fun Modifier.systemMaterial(
    color: Color,
    frostedAlpha: Float,
    corner: Dp,
    showHairline: Boolean = true,
): Modifier {
    val material = LocalAppearance.current.effectiveMaterial
    val dark = LocalDark.current
    val hc = hcColors
    val scene = LocalGlassScene.current
    val currentTexture = scene?.texture

    if (material == SurfaceMaterial.SOLID) {
        return drawWithCache {
            val radius = corner.toPx().coerceIn(0f, size.minDimension / 2f)
            val edgeWidth = maxOf(0.5.dp.toPx(), 1f)
            val fillPath = if (radius > 0f) buildMaterialShapePath(size.width, size.height, radius) else null
            val strokePath = if (showHairline && radius > 0f && size.width > edgeWidth && size.height > edgeWidth) {
                buildMaterialShapePath(size.width, size.height, radius, inset = edgeWidth / 2f)
            } else null
            val strokeStyle = Stroke(edgeWidth)
            val sepColor = hc.separator
            onDrawBehind {
                if (fillPath != null) drawPath(fillPath, color) else drawRect(color)
                if (strokePath != null) drawPath(strokePath, sepColor, style = strokeStyle)
            }
        }
    }

    val needsPosition = (material == SurfaceMaterial.FROSTED && scene?.mode == SurfaceMaterial.FROSTED && currentTexture != null) ||
        (material == SurfaceMaterial.LIQUID && scene?.mode == SurfaceMaterial.LIQUID && currentTexture != null)
    val position = remember { mutableStateOf(Offset.Zero) }
    val posModifier = if (needsPosition) {
        this.onGloballyPositioned { coords ->
            val next = coords.positionInRoot()
            val prev = position.value
            if (abs(next.x - prev.x) >= 0.5f || abs(next.y - prev.y) >= 0.5f) {
                position.value = next
            }
        }
    } else this

    if (material == SurfaceMaterial.FROSTED) {
        return posModifier.drawWithCache {
            val radius = corner.toPx().coerceIn(0f, size.minDimension / 2f)
            val edgeWidth = maxOf(0.5.dp.toPx(), 1f)
            val fillPath = if (radius > 0f) buildMaterialShapePath(size.width, size.height, radius) else null
            val strokePath = if (showHairline && radius > 0f && size.width > edgeWidth && size.height > edgeWidth) {
                buildMaterialShapePath(size.width, size.height, radius, inset = edgeWidth / 2f)
            } else null
            val strokeStyle = Stroke(edgeWidth)
            val tex = if (scene?.mode == SurfaceMaterial.FROSTED) currentTexture else null
            val shaderPaint = tex?.let {
                Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    shader = BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
            }
            val shaderMatrix = Matrix()
            val tint = if (tex != null) {
                val cap = if (frostedAlpha >= 0.90f) {
                    if (dark) 0.80f else 0.84f
                } else {
                    if (dark) 0.68f else 0.74f
                }
                color.copy(alpha = minOf(frostedAlpha, cap))
            } else {
                color.copy(alpha = frostedAlpha.coerceIn(0.86f, 1f))
            }
            val reflection = Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (dark) 0.08f else if (tex != null) 0.42f else 0.34f),
                0.26f to Color.Transparent,
            )
            val hairlineBrush = Brush.verticalGradient(
                0f to Color.White.copy(alpha = if (dark) 0.17f else 0.86f),
                0.55f to if (dark) Color.White.copy(alpha = 0.05f) else Color.Black.copy(alpha = 0.04f),
                1f to if (dark) Color.White.copy(alpha = 0.03f) else Color.Black.copy(alpha = 0.08f),
            )
            val drawOverlay: DrawScope.() -> Unit = {
                val area = scene?.viewport?.value
                if (tex != null && shaderPaint != null && area != null && area.size.width > 0 && area.size.height > 0) {
                    val sx = area.size.width.toFloat() / tex.width.coerceAtLeast(1)
                    val sy = area.size.height.toFloat() / tex.height.coerceAtLeast(1)
                    shaderMatrix.reset()
                    shaderMatrix.setScale(sx, sy)
                    shaderMatrix.postTranslate(-(position.value.x - area.origin.x), -(position.value.y - area.origin.y))
                    shaderPaint.shader?.setLocalMatrix(shaderMatrix)
                    drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint)
                    drawRect(tint)
                } else {
                    drawRect(tint)
                }
                if (radius > 0f) drawRect(reflection)
            }
            onDrawBehind {
                if (fillPath != null) {
                    clipPath(fillPath) { drawOverlay() }
                } else {
                    drawOverlay()
                }
                if (strokePath != null) {
                    drawPath(strokePath, hairlineBrush, style = strokeStyle)
                }
            }
        }
    }

    return posModifier.drawWithCache {
        val radius = corner.toPx().coerceIn(0f, size.minDimension / 2f)
        val round = CornerRadius(radius)
        val edgeWidth = maxOf(0.85.dp.toPx(), 1f)
        val mesh = if (scene?.mode == SurfaceMaterial.LIQUID) {
            currentTexture?.let { buildGlassMesh(size.width, size.height, radius, it) }
        } else null
        val fillPath = if (radius > 0f) buildMaterialShapePath(size.width, size.height, radius) else null
        val strokePath = if (showHairline && radius > 0f && size.width > edgeWidth && size.height > edgeWidth) {
            buildMaterialShapePath(size.width, size.height, radius, inset = edgeWidth / 2f)
        } else null
        val strokeStyle = Stroke(edgeWidth)
        val highlight = Brush.verticalGradient(
            0f to Color.White.copy(alpha = if (dark) 0.22f else 0.50f),
            0.43f to Color.White.copy(alpha = if (dark) 0.05f else 0.14f),
            1f to Color.Black.copy(alpha = if (dark) 0.22f else 0.12f),
        )
        val reflection = Brush.verticalGradient(
            0f to Color.White.copy(alpha = if (dark) 0.13f else 0.34f),
            0.28f to Color.Transparent,
        )
        val tint = color.copy(alpha = if (dark) 0.56f else 0.58f)
        onDrawBehind {
            val area = scene?.viewport?.value
            val drawBody: DrawScope.() -> Unit = {
                if (mesh != null && area != null && area.size.width > 0 && area.size.height > 0) {
                    mesh.draw(drawContext.canvas.nativeCanvas, position.value - area.origin, area.size)
                    drawRect(tint)
                } else {
                    drawRect(color.copy(alpha = frostedAlpha))
                }
                if (radius > 0f) drawRect(reflection)
            }
            if (fillPath != null) {
                clipPath(fillPath) { drawBody() }
            } else if (radius > 0f) {
                drawRoundRect(color.copy(alpha = frostedAlpha), cornerRadius = round)
            } else {
                drawBody()
            }
            if (strokePath != null) {
                drawPath(strokePath, highlight, style = strokeStyle)
            }
        }
    }
}

private val divisions = floatArrayOf(0f, .015f, .035f, .07f, .12f, .23f, .36f, .5f, .64f, .77f, .88f, .93f, .965f, .985f, 1f)
private val triangles = run {
    val side = divisions.size
    ShortArray((side - 1) * (side - 1) * 6).also { indices ->
        var i = 0
        for (y in 0 until side - 1) for (x in 0 until side - 1) {
            val top = y * side + x
            for (vertex in intArrayOf(top, top + 1, top + side + 1, top, top + side + 1, top + side)) {
                indices[i++] = vertex.toShort()
            }
        }
    }
}

private fun buildGlassMesh(width: Float, height: Float, radius: Float, bitmap: Bitmap): GlassMesh? {
    if (width <= 0f || height <= 0f) return null
    val vertices = FloatArray(divisions.size * divisions.size * 2)
    val displaced = FloatArray(vertices.size)
    val halfWidth = width / 2f
    val halfHeight = height / 2f
    val rim = minOf(halfHeight * .46f, halfWidth * .46f, 27f).coerceAtLeast(1f)
    var i = 0
    for (v in divisions) for (u in divisions) {
        val x = u * width
        val y = v * height
        val dx = x - halfWidth
        val dy = y - halfHeight
        val qx = abs(dx) - (halfWidth - radius)
        val qy = abs(dy) - (halfHeight - radius)
        val ox = qx.coerceAtLeast(0f)
        val oy = qy.coerceAtLeast(0f)
        val length = hypot(ox, oy)
        val edge = length + maxOf(qx, qy).coerceAtMost(0f) - radius
        val bend = (1f + edge / rim).coerceIn(0f, 1f)
        val shift = rim * 0.95f * bend * bend
        val nx = if (length > 0f) (ox / length) * sign(dx) else if (qx >= qy) sign(dx) else 0f
        val ny = if (length > 0f) (oy / length) * sign(dy) else if (qy > qx) sign(dy) else 0f
        vertices[i] = x
        displaced[i++] = x + nx * shift
        vertices[i] = y
        displaced[i++] = y + ny * shift
    }
    return GlassMesh(bitmap, vertices, displaced)
}

private class GlassMesh(
    private val bitmap: Bitmap,
    private val vertices: FloatArray,
    private val displaced: FloatArray,
) {
    private val textureCoordinates = FloatArray(vertices.size)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    fun draw(canvas: Canvas, position: Offset, viewport: IntSize) {
        val sx = bitmap.width.toFloat() / viewport.width
        val sy = bitmap.height.toFloat() / viewport.height
        for (i in displaced.indices step 2) {
            textureCoordinates[i] = (position.x + displaced[i]) * sx
            textureCoordinates[i + 1] = (position.y + displaced[i + 1]) * sy
        }
        canvas.drawVertices(Canvas.VertexMode.TRIANGLES, vertices.size, vertices, 0, textureCoordinates, 0,
            null, 0, triangles, 0, triangles.size, paint)
    }
}
