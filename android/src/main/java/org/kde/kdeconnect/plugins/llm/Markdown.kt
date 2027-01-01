// SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
package org.kde.kdeconnect.plugins.llm

import android.content.ClipData
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Document
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text as TextNode
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.Parser
import org.kde.kdeconnect_tp.R

private val parser by lazy { Parser.builder().build() }

@Composable
internal fun Markdown(source: String) = key(source) {
    // Parse once after streaming finishes, not on every token. No WebView, remote images,
    // link intents or HTML interpretation, even for content from an untrusted model.
    val blocks by produceState<List<ReplyBlock>?>(null) {
        value = withContext(Dispatchers.Default) { renderMarkdown(source) }
    }
    SelectionContainer {
        Column {
            val content = blocks
            if (content == null) Text(source)
            else content.forEach { block ->
                when (block) {
                    is ReplyBlock.Prose -> Text(block.text)
                    is ReplyBlock.Code -> CodePanel(block)
                }
            }
        }
    }
}

@Composable
private fun CodePanel(block: ReplyBlock.Code) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Surface(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    block.language, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipData.newPlainText(block.language, block.code).toClipEntry())
                    }
                }) { Text(stringResource(R.string.llm_copy_code)) }
            }
            Text(
                block.code.removeSuffix("\n"), Modifier.padding(bottom = 12.dp),
                style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
            )
        }
    }
}

internal sealed interface ReplyBlock {
    data class Prose(val text: AnnotatedString) : ReplyBlock
    data class Code(val language: String, val code: String) : ReplyBlock
}

internal fun renderMarkdown(source: String): List<ReplyBlock> {
    val blocks = mutableListOf<ReplyBlock>()
    var prose = AnnotatedString.Builder()
    fun flush() {
        if (prose.length > 0) {
            blocks.add(ReplyBlock.Prose(prose.toAnnotatedString()))
            prose = AnnotatedString.Builder()
        }
    }
    val visitor = object : AbstractVisitor() {
        private var depth = 0
        private var linkBudget = source.length
        private val lists = mutableListOf<Int?>()
        private val mono = SpanStyle(fontFamily = FontFamily.Monospace)

        override fun visitChildren(parent: Node) {
            // Very deeply nested input is better shown verbatim than recursed through.
            if (++depth > 48) throw ExcessNesting()
            super.visitChildren(parent)
            depth--
        }

        private fun styled(node: Node, style: SpanStyle) {
            prose.pushStyle(style)
            visitChildren(node)
            prose.pop()
        }

        override fun visit(node: Heading) = styled(node, SpanStyle(
            fontSize = (23 - node.level).sp, fontWeight = FontWeight.Bold,
        ))
        override fun visit(node: StrongEmphasis) = styled(node, SpanStyle(fontWeight = FontWeight.Bold))
        override fun visit(node: Emphasis) = styled(node, SpanStyle(fontStyle = FontStyle.Italic))
        override fun visit(node: BlockQuote) {
            prose.append("│ ")
            styled(node, SpanStyle(fontStyle = FontStyle.Italic))
        }
        override fun visit(node: Link) {
            styled(node, SpanStyle(textDecoration = TextDecoration.Underline))
            // Repeated reference links must not expand a long destination without bound.
            if (node.destination.length <= linkBudget && (node.firstChild as? TextNode)?.literal != node.destination) {
                prose.append(" (${node.destination})")
                linkBudget -= node.destination.length
            }
        }
        override fun visit(node: Paragraph) {
            if (node.parent !is Document && node.previous != null) prose.append("\n")
            visitChildren(node)
        }
        override fun visit(node: OrderedList) = list(node, node.markerStartNumber ?: 1)
        override fun visit(node: BulletList) = list(node, null)
        private fun list(node: Node, number: Int?) {
            if (lists.isNotEmpty()) prose.append("\n")
            lists.add(number)
            visitChildren(node)
            lists.removeAt(lists.lastIndex)
        }
        override fun visit(node: ListItem) {
            if (node.previous != null) prose.append("\n")
            repeat(lists.lastIndex) { prose.append("    ") }
            val n = lists.last()
            prose.append(if (n == null) "• " else "$n. ")
            if (n != null) lists[lists.lastIndex] = n + 1
            visitChildren(node)
        }
        override fun visit(node: Code) = literal(node.literal)
        override fun visit(node: IndentedCodeBlock) = literal("\n" + node.literal)
        override fun visit(node: FencedCodeBlock) = literal("\n" + node.literal)
        private fun literal(value: String) {
            prose.pushStyle(mono)
            prose.append(value)
            prose.pop()
        }
        override fun visit(node: TextNode) { prose.append(node.literal) }
        override fun visit(node: HtmlInline) { prose.append(node.literal) }
        override fun visit(node: HtmlBlock) { prose.append(node.literal) }
        override fun visit(node: SoftLineBreak) { prose.append("\n") }
        override fun visit(node: HardLineBreak) { prose.append("\n") }
        override fun visit(node: ThematicBreak) { prose.append("────────") }
    }
    var node = parser.parse(source).firstChild
    try {
        while (node != null) {
            when (node) {
                is FencedCodeBlock -> {
                    flush()
                    blocks.add(ReplyBlock.Code(node.info.orEmpty(), node.literal))
                }
                is IndentedCodeBlock -> {
                    flush()
                    blocks.add(ReplyBlock.Code("", node.literal))
                }
                else -> {
                    if (prose.length > 0) prose.append("\n\n")
                    node.accept(visitor)
                }
            }
            node = node.next
        }
    } catch (_: ExcessNesting) {
        return listOf(ReplyBlock.Prose(AnnotatedString(source)))
    }
    flush()
    return blocks.ifEmpty { listOf(ReplyBlock.Prose(AnnotatedString(source))) }
}

private class ExcessNesting : Exception()
