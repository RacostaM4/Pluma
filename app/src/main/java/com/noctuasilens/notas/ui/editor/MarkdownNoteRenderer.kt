package com.noctuasilens.notas.ui.editor

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.noctuasilens.core.design.NoctuaThemeTokens

/**
 * Pure-Kotlin structured Markdown block model for offline rendering and unit testing.
 */
sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class BulletItem(val text: String) : MarkdownBlock()
    data class NumberedItem(val number: Int, val text: String) : MarkdownBlock()
    data class Quote(val text: String) : MarkdownBlock()
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
}

/**
 * Lightweight 100% offline Markdown parser supporting headings (# / ## / ###),
 * bullet lists (- or *), numbered lists (1.), blockquotes (>), and fenced code blocks (```).
 */
object MarkdownParser {
    private val numberedRegex = Regex("^(\\d+)\\.\\s+(.*)$")

    fun parse(raw: String): List<MarkdownBlock> {
        if (raw.isEmpty()) return emptyList()
        val lines = raw.replace("\r\n", "\n").split('\n')
        val blocks = mutableListOf<MarkdownBlock>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()

            when {
                trimmed.startsWith("```") -> {
                    val language = trimmed.removePrefix("```").trim().takeIf { it.isNotEmpty() }
                    val codeLines = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                        codeLines.add(lines[i])
                        i++
                    }
                    blocks.add(
                        MarkdownBlock.CodeBlock(
                            language = language,
                            code = codeLines.joinToString("\n")
                        )
                    )
                }

                trimmed.startsWith("### ") -> {
                    blocks.add(MarkdownBlock.Heading(level = 3, text = trimmed.removePrefix("### ")))
                }

                trimmed.startsWith("## ") -> {
                    blocks.add(MarkdownBlock.Heading(level = 2, text = trimmed.removePrefix("## ")))
                }

                trimmed.startsWith("# ") -> {
                    blocks.add(MarkdownBlock.Heading(level = 1, text = trimmed.removePrefix("# ")))
                }

                trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                    val text = when {
                        trimmed.startsWith("- ") -> trimmed.removePrefix("- ")
                        trimmed.startsWith("* ") -> trimmed.removePrefix("* ")
                        else -> trimmed.removePrefix("• ")
                    }
                    blocks.add(MarkdownBlock.BulletItem(text = text))
                }

                trimmed.startsWith("> ") || trimmed == ">" -> {
                    val text = if (trimmed == ">") "" else trimmed.removePrefix("> ")
                    blocks.add(MarkdownBlock.Quote(text = text))
                }

                numberedRegex.matches(trimmed) -> {
                    val match = numberedRegex.matchEntire(trimmed)!!
                    val number = match.groupValues[1].toIntOrNull() ?: 1
                    val text = match.groupValues[2]
                    blocks.add(MarkdownBlock.NumberedItem(number = number, text = text))
                }

                trimmed.isEmpty() -> {
                    // Blank line separates blocks visually via vertical spacing
                }

                else -> {
                    blocks.add(MarkdownBlock.Paragraph(text = line))
                }
            }
            i++
        }

        return blocks
    }
}

/**
 * Pure-Compose offline Markdown preview renderer matching Pluma's active theme & personality.
 */
@Composable
fun MarkdownNoteRenderer(
    raw: String,
    accentColor: Color,
    fontFamily: FontFamily,
    bodySizeSp: Float,
    modifier: Modifier = Modifier
) {
    val colors = NoctuaThemeTokens.colors
    val blocks = remember(raw) { MarkdownParser.parse(raw) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val size = when (block.level) {
                        1 -> (bodySizeSp + 6f).sp
                        2 -> (bodySizeSp + 3.5f).sp
                        else -> (bodySizeSp + 1.5f).sp
                    }
                    val weight = when (block.level) {
                        1 -> FontWeight.Bold
                        2 -> FontWeight.SemiBold
                        else -> FontWeight.Medium
                    }
                    Text(
                        text = buildInlineMarkdown(
                            text = block.text,
                            codeBackground = colors.background,
                            codeColor = accentColor
                        ),
                        style = TextStyle(
                            color = accentColor,
                            fontSize = size,
                            lineHeight = (size.value * 1.28f).sp,
                            fontWeight = weight,
                            fontFamily = fontFamily
                        )
                    )
                }

                is MarkdownBlock.BulletItem -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "•",
                            color = accentColor,
                            fontSize = bodySizeSp.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = fontFamily
                        )
                        Text(
                            text = buildInlineMarkdown(
                                text = block.text,
                                codeBackground = colors.background,
                                codeColor = accentColor
                            ),
                            style = TextStyle(
                                color = colors.textPrimary,
                                fontSize = bodySizeSp.sp,
                                lineHeight = (bodySizeSp * 1.45f).sp,
                                fontFamily = fontFamily
                            )
                        )
                    }
                }

                is MarkdownBlock.NumberedItem -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${block.number}.",
                            color = accentColor,
                            fontSize = bodySizeSp.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = fontFamily
                        )
                        Text(
                            text = buildInlineMarkdown(
                                text = block.text,
                                codeBackground = colors.background,
                                codeColor = accentColor
                            ),
                            style = TextStyle(
                                color = colors.textPrimary,
                                fontSize = bodySizeSp.sp,
                                lineHeight = (bodySizeSp * 1.45f).sp,
                                fontFamily = fontFamily
                            )
                        )
                    }
                }

                is MarkdownBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(accentColor.copy(alpha = 0.8f))
                        )
                        Text(
                            text = buildInlineMarkdown(
                                text = block.text,
                                codeBackground = colors.background,
                                codeColor = accentColor
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(accentColor.copy(alpha = 0.08f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            style = TextStyle(
                                color = colors.textSecondary,
                                fontSize = bodySizeSp.sp,
                                lineHeight = (bodySizeSp * 1.42f).sp,
                                fontStyle = FontStyle.Italic,
                                fontFamily = fontFamily
                            )
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = colors.background,
                        border = BorderStroke(1.dp, colors.border)
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!block.language.isNullOrBlank()) {
                                Text(
                                    text = block.language.uppercase(),
                                    color = accentColor,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Text(
                                text = block.code,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                style = TextStyle(
                                    color = colors.textPrimary,
                                    fontSize = (bodySizeSp - 1.5f).coerceAtLeast(12f).sp,
                                    lineHeight = (bodySizeSp * 1.38f).sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            )
                        }
                    }
                }

                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = buildInlineMarkdown(
                            text = block.text,
                            codeBackground = colors.background,
                            codeColor = accentColor
                        ),
                        style = TextStyle(
                            color = colors.textPrimary,
                            fontSize = bodySizeSp.sp,
                            lineHeight = (bodySizeSp * 1.48f).sp,
                            fontFamily = fontFamily
                        )
                    )
                }
            }
        }
    }
}

private fun buildInlineMarkdown(
    text: String,
    codeBackground: Color,
    codeColor: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        if (text.startsWith("**", i)) {
            val close = text.indexOf("**", i + 2)
            if (close != -1) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(text.substring(i + 2, close))
                }
                i = close + 2
                continue
            }
        }
        if (text[i] == '`') {
            val close = text.indexOf('`', i + 1)
            if (close != -1) {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground,
                        color = codeColor
                    )
                ) {
                    append(" ")
                    append(text.substring(i + 1, close))
                    append(" ")
                }
                i = close + 1
                continue
            }
        }
        if (text[i] == '*') {
            val close = text.indexOf('*', i + 1)
            if (close != -1) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(text.substring(i + 1, close))
                }
                i = close + 1
                continue
            }
        }
        append(text[i])
        i++
    }
}
