package com.noctuasilens.notas

import com.noctuasilens.notas.ui.editor.MarkdownBlock
import com.noctuasilens.notas.ui.editor.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    @Test
    fun parsesHeadingsListsQuotesAndCodeBlocks() {
        val input = """
            # Heading One
            ## Heading Two
            ### Heading Three

            - Dash bullet
            * Star bullet
            1. First item
            2. Second item

            > Security quote

            ```kotlin
            val secret = "AES-256-GCM"
            ```

            Plain paragraph with **bold** and `code`.
        """.trimIndent()

        val blocks = MarkdownParser.parse(input)

        assertEquals(
            listOf(
                MarkdownBlock.Heading(1, "Heading One"),
                MarkdownBlock.Heading(2, "Heading Two"),
                MarkdownBlock.Heading(3, "Heading Three"),
                MarkdownBlock.BulletItem("Dash bullet"),
                MarkdownBlock.BulletItem("Star bullet"),
                MarkdownBlock.NumberedItem(1, "First item"),
                MarkdownBlock.NumberedItem(2, "Second item"),
                MarkdownBlock.Quote("Security quote"),
                MarkdownBlock.CodeBlock("kotlin", "val secret = \"AES-256-GCM\""),
                MarkdownBlock.Paragraph("Plain paragraph with **bold** and `code`.")
            ),
            blocks
        )
    }

    @Test
    fun emptyInputReturnsEmptyBlockList() {
        assertTrue(MarkdownParser.parse("").isEmpty())
    }

    @Test
    fun unclosedCodeFenceConsumesRemainingLines() {
        val input = """
            ```
            line one
            line two
        """.trimIndent()

        val blocks = MarkdownParser.parse(input)
        assertEquals(1, blocks.size)
        assertEquals(
            MarkdownBlock.CodeBlock(language = null, code = "line one\nline two"),
            blocks.first()
        )
    }
}
