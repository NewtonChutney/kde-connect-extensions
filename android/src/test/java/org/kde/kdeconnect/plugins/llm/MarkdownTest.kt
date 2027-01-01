// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    @Test
    fun fencedCodeRetainsLiteralMarkupAndIndentationBetweenParagraphs() {
        val blocks = renderMarkdown("**Try this**\n\n```python\nif ok:\n    print('**yes**')\n```\n\nDone.")
        val intro = (blocks.first() as ReplyBlock.Prose).text
        assertEquals("Try this", intro.text)
        assertTrue(intro.spanStyles.any { it.item.fontWeight == FontWeight.Bold })
        assertEquals(ReplyBlock.Code("python", "if ok:\n    print('**yes**')\n"), blocks[1])
        assertEquals("Done.", (blocks.last() as ReplyBlock.Prose).text.text)
    }

    @Test
    fun imageBecomesAltTextAndHtmlStaysInert() {
        val body = renderMarkdown("![description](https://example.org/pixel) and <b>literal</b>")
        assertEquals("description and <b>literal</b>", (body.single() as ReplyBlock.Prose).text.text)
    }
}
