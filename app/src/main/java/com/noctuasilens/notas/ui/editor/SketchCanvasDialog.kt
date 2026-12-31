package com.noctuasilens.notas.ui.editor

import android.view.MotionEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.noctuasilens.core.design.NoctuaPrimaryButton
import com.noctuasilens.core.design.NoctuaThemeTokens
import com.noctuasilens.core.security.DialogSecureScreenEffect
import com.noctuasilens.notas.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class SketchPoint(
    val x: Float,
    val y: Float,
    val pressure: Float = 0.5f
)

@Serializable
data class SketchStroke(
    val colorArgb: Long,
    val baseWidth: Float,
    val points: List<SketchPoint>
)

@Serializable
data class SketchPayload(
    val v: Int = 1,
    val strokes: List<SketchStroke> = emptyList()
)

object SketchCodec {
    const val MAX_STROKES = 500
    const val MAX_TOTAL_POINTS = 20_000

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun encode(strokes: List<SketchStroke>): String? {
        if (strokes.isEmpty()) return null
        return runCatching {
            json.encodeToString(SketchPayload(strokes = strokes))
        }.getOrNull()
    }

    fun decode(raw: String?): List<SketchStroke> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val strokes = json.decodeFromString(SketchPayload.serializer(), raw).strokes
            if (strokes.size > MAX_STROKES) return emptyList()
            var totalPoints = 0L
            for (stroke in strokes) {
                totalPoints += stroke.points.size.toLong()
                if (totalPoints > MAX_TOTAL_POINTS) return emptyList()
            }
            strokes
        }.getOrDefault(emptyList())
    }
}

private val SKETCH_COLOR_OPTIONS = listOf(
    0xFFF8FAFC, // Chalk white
    0xFF10B981, // Noctua emerald
    0xFF38BDF8, // Cyan
    0xFFF59E0B, // Amber
    0xFFF43F5E  // Rose
)

private val SKETCH_WIDTH_OPTIONS = listOf(3f, 6f, 10f)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SketchCanvasDialog(
    initialSketchData: String?,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit,
    flagSecureEnabled: Boolean = true
) {
    val colors = NoctuaThemeTokens.colors
    val strokes = remember(initialSketchData) {
        mutableStateListOf<SketchStroke>().apply {
            addAll(SketchCodec.decode(initialSketchData))
        }
    }
    var activeStrokePoints by remember { mutableStateOf<List<SketchPoint>>(emptyList()) }
    var selectedColorArgb by remember { mutableLongStateOf(SKETCH_COLOR_OPTIONS.first()) }
    var selectedBaseWidth by remember { mutableFloatStateOf(SKETCH_WIDTH_OPTIONS[1]) }
    var canvasSize by remember { mutableStateOf(IntSize(1, 1)) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        DialogSecureScreenEffect(enabled = flagSecureEnabled)
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            shape = NoctuaThemeTokens.shapes.surface,
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.border)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Draw,
                            contentDescription = null,
                            tint = colors.primary
                        )
                        Text(
                            text = stringResource(R.string.sketch_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = colors.textPrimary
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.sketch_cancel),
                            tint = colors.textSecondary
                        )
                    }
                }

                // Drawing canvas (normalized 0..1 coordinates for responsive resize)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0B0F17))
                        .border(1.dp, colors.border, RoundedCornerShape(14.dp))
                        .onSizeChanged { size ->
                            if (size.width > 0 && size.height > 0) {
                                canvasSize = size
                            }
                        }
                        .pointerInteropFilter { event ->
                            val w = canvasSize.width.coerceAtLeast(1).toFloat()
                            val h = canvasSize.height.coerceAtLeast(1).toFloat()
                            val nx = (event.x / w).coerceIn(0f, 1f)
                            val ny = (event.y / h).coerceIn(0f, 1f)
                            val pressure = event.pressure.coerceIn(0.2f, 1.5f)
                            val point = SketchPoint(x = nx, y = ny, pressure = pressure)

                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    activeStrokePoints = listOf(point)
                                    true
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (activeStrokePoints.isNotEmpty()) {
                                        activeStrokePoints = activeStrokePoints + point
                                    }
                                    true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    if (activeStrokePoints.isNotEmpty()) {
                                        strokes.add(
                                            SketchStroke(
                                                colorArgb = selectedColorArgb,
                                                baseWidth = selectedBaseWidth,
                                                points = activeStrokePoints + point
                                            )
                                        )
                                        activeStrokePoints = emptyList()
                                    }
                                    true
                                }
                                else -> false
                            }
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        strokes.forEach { stroke ->
                            drawStrokeSegments(stroke, size.width, size.height)
                        }
                        if (activeStrokePoints.isNotEmpty()) {
                            drawStrokeSegments(
                                SketchStroke(
                                    colorArgb = selectedColorArgb,
                                    baseWidth = selectedBaseWidth,
                                    points = activeStrokePoints
                                ),
                                size.width,
                                size.height
                            )
                        }
                    }
                }

                // Color & stroke width controls
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SKETCH_COLOR_OPTIONS.forEach { argb ->
                            val selected = argb == selectedColorArgb
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) colors.primary else colors.border,
                                        shape = CircleShape
                                    )
                                    .clickable { selectedColorArgb = argb }
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SKETCH_WIDTH_OPTIONS.forEach { width ->
                            val selected = width == selectedBaseWidth
                            Surface(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clickable { selectedBaseWidth = width },
                                shape = CircleShape,
                                color = if (selected) colors.primary.copy(alpha = 0.2f) else colors.surface,
                                border = BorderStroke(
                                    width = 1.dp,
                                    color = if (selected) colors.primary else colors.border
                                )
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Box(
                                        modifier = Modifier
                                            .size((width + 2f).dp)
                                            .clip(CircleShape)
                                            .background(Color(selectedColorArgb))
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                if (strokes.isNotEmpty()) {
                                    strokes.removeAt(strokes.lastIndex)
                                }
                            },
                            enabled = strokes.isNotEmpty()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Undo,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(stringResource(R.string.sketch_undo))
                        }
                        TextButton(
                            onClick = {
                                strokes.clear()
                                activeStrokePoints = emptyList()
                            },
                            enabled = strokes.isNotEmpty() || activeStrokePoints.isNotEmpty()
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = colors.danger,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(4.dp))
                            Text(
                                text = stringResource(R.string.sketch_clear),
                                color = if (strokes.isNotEmpty()) colors.danger else colors.textMuted
                            )
                        }
                    }

                    NoctuaPrimaryButton(
                        text = stringResource(R.string.sketch_save),
                        onClick = { onSave(SketchCodec.encode(strokes.toList())) }
                    )
                }
            }
        }
    }
}

@Composable
fun SketchPreviewCard(
    sketchData: String,
    accentColor: Color,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = NoctuaThemeTokens.colors
    val strokes = remember(sketchData) { SketchCodec.decode(sketchData) }
    if (strokes.isEmpty()) return

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit),
        shape = RoundedCornerShape(14.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.border)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Draw,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.sketch_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary
                    )
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.sketch_clear),
                        tint = colors.textMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF0B0F17))
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    strokes.forEach { stroke ->
                        drawStrokeSegments(stroke, size.width, size.height)
                    }
                }
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStrokeSegments(
    stroke: SketchStroke,
    width: Float,
    height: Float
) {
    val color = Color(stroke.colorArgb)
    val pts = stroke.points
    if (pts.size == 1) {
        val p = pts.first()
        drawCircle(
            color = color,
            radius = (stroke.baseWidth * p.pressure * 0.6f).coerceAtLeast(1.5f),
            center = Offset(p.x * width, p.y * height)
        )
        return
    }
    for (i in 0 until pts.lastIndex) {
        val a = pts[i]
        val b = pts[i + 1]
        val pressure = ((a.pressure + b.pressure) * 0.5f).coerceIn(0.2f, 1.5f)
        drawLine(
            color = color,
            start = Offset(a.x * width, a.y * height),
            end = Offset(b.x * width, b.y * height),
            strokeWidth = (stroke.baseWidth * pressure).coerceAtLeast(1.5f),
            cap = StrokeCap.Round
        )
    }
}
