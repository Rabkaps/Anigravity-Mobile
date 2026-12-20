package com.hambalapps.agymobile.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import com.hambalapps.agymobile.ui.theme.MonoCodeStyle
import kotlinx.coroutines.delay

private const val LRI = "\u2066"
private const val PDI = "\u2069"

internal fun detectTextDirection(text: String): TextDirection {
    for (ch in text) {
        if (ch.isWhitespace() || ch in "#*-`[]>._~|/\\:()[]{}\"'0123456789") continue
        when (Character.getDirectionality(ch)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return TextDirection.Rtl
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return TextDirection.Ltr
        }
    }
    return TextDirection.Content
}

private data class MarkdownListItem(
    val indent: Int,
    val marker: String,
    val text: String
)

private sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeFence(val language: String, val code: String) : MarkdownBlock
    data class BulletList(val items: List<MarkdownListItem>) : MarkdownBlock
    data class OrderedList(val items: List<MarkdownListItem>) : MarkdownBlock
    data class Blockquote(val text: String) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

private val HR_REGEX = Regex("""^(\s*[-*_]\s*){3,}$""")
private val ORDERED_LIST_REGEX = Regex("""^(\s*)(\d+)[.)]\s+(.*)$""")
private val UNORDERED_LIST_REGEX = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val TABLE_SEP_REGEX = Regex("""^\|?(\s*:?-{3,}:?\s*\|)+\s*:?-{3,}:?\s*\|?$""")

private fun splitTableRow(line: String): List<String> {
    var trimmed = line.trim()
    if (trimmed.startsWith("|")) trimmed = trimmed.drop(1)
    if (trimmed.endsWith("|")) trimmed = trimmed.dropLast(1)
    return trimmed.split("|").map { it.trim() }
}

private fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.lines()
    val blocks = mutableListOf<MarkdownBlock>()
    val proseBuffer = mutableListOf<String>()
    val codeBuffer = mutableListOf<String>()
    var inCode = false
    var fenceMarker = "```"
    var codeLang = ""

    fun flushProse() {
        val joined = proseBuffer.joinToString("\n").trim()
        if (joined.isNotEmpty()) blocks.add(MarkdownBlock.Paragraph(joined))
        proseBuffer.clear()
    }

    var idx = 0
    while (idx < lines.size) {
        val line = lines[idx]
        val trimmed = line.trimStart()

        if (inCode) {
            if (trimmed.startsWith(fenceMarker)) {
                blocks.add(MarkdownBlock.CodeFence(codeLang, codeBuffer.joinToString("\n")))
                inCode = false
                codeLang = ""
                codeBuffer.clear()
            } else {
                codeBuffer.add(line)
            }
            idx++
            continue
        }

        if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
            flushProse()
            fenceMarker = if (trimmed.startsWith("~~~")) "~~~" else "```"
            inCode = true
            codeLang = trimmed.removePrefix(fenceMarker).trim()
            codeBuffer.clear()
            idx++
            continue
        }

        if (trimmed.isEmpty()) {
            flushProse()
            idx++
            continue
        }

        if (trimmed.startsWith("#")) {
            val hashes = trimmed.takeWhile { it == '#' }.length
            if (hashes in 1..6 && trimmed.length > hashes && trimmed[hashes] == ' ') {
                flushProse()
                blocks.add(MarkdownBlock.Heading(hashes, trimmed.drop(hashes + 1).trim()))
                idx++
                continue
            }
        }

        if (HR_REGEX.matches(trimmed)) {
            flushProse()
            blocks.add(MarkdownBlock.HorizontalRule)
            idx++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushProse()
            val quoteLines = mutableListOf<String>()
            while (idx < lines.size) {
                val qTrimmed = lines[idx].trimStart()
                if (!qTrimmed.startsWith(">")) break
                quoteLines.add(qTrimmed.removePrefix(">").removePrefix(" "))
                idx++
            }
            val joinedQuote = quoteLines.joinToString("\n").trim()
            if (joinedQuote.isNotEmpty()) {
                blocks.add(MarkdownBlock.Blockquote(joinedQuote))
            }
            continue
        }

        // Table detection: header row with '|', followed by separator row
        if (trimmed.contains("|") && idx + 1 < lines.size && TABLE_SEP_REGEX.matches(lines[idx + 1].trim())) {
            flushProse()
            val headers = splitTableRow(trimmed)
            idx += 2
            val rows = mutableListOf<List<String>>()
            while (idx < lines.size) {
                val rowTrimmed = lines[idx].trim()
                if (rowTrimmed.isEmpty() || !rowTrimmed.contains("|")) break
                val cells = splitTableRow(rowTrimmed)
                val normalized = List(headers.size) { col -> cells.getOrElse(col) { "" } }
                rows.add(normalized)
                idx++
            }
            if (headers.isNotEmpty()) {
                blocks.add(MarkdownBlock.Table(headers, rows))
            }
            continue
        }

        val ulMatch = UNORDERED_LIST_REGEX.matchEntire(line)
        if (ulMatch != null) {
            flushProse()
            val items = mutableListOf<MarkdownListItem>()
            while (idx < lines.size) {
                val m = UNORDERED_LIST_REGEX.matchEntire(lines[idx]) ?: break
                val indentLevel = (m.groupValues[1].length / 2).coerceAtMost(4)
                val bullet = if (indentLevel % 2 == 0) "•" else "◦"
                items.add(MarkdownListItem(indentLevel, bullet, m.groupValues[2].trim()))
                idx++
            }
            blocks.add(MarkdownBlock.BulletList(items))
            continue
        }

        val olMatch = ORDERED_LIST_REGEX.matchEntire(line)
        if (olMatch != null) {
            flushProse()
            val items = mutableListOf<MarkdownListItem>()
            while (idx < lines.size) {
                val m = ORDERED_LIST_REGEX.matchEntire(lines[idx]) ?: break
                val indentLevel = (m.groupValues[1].length / 2).coerceAtMost(4)
                items.add(MarkdownListItem(indentLevel, "${m.groupValues[2]}.", m.groupValues[3].trim()))
                idx++
            }
            blocks.add(MarkdownBlock.OrderedList(items))
            continue
        }

        proseBuffer.add(line)
        idx++
    }

    if (inCode) {
        blocks.add(MarkdownBlock.CodeFence(codeLang, codeBuffer.joinToString("\n")))
    } else {
        flushProse()
    }
    return blocks
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val codeFg = MaterialTheme.colorScheme.primary
    val linkColor = MaterialTheme.colorScheme.primary

    SelectionContainer {
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is MarkdownBlock.Heading -> {
                        val style = when (block.level) {
                            1 -> MaterialTheme.typography.titleLarge
                            2 -> MaterialTheme.typography.titleMedium
                            3 -> MaterialTheme.typography.titleSmall
                            else -> MaterialTheme.typography.labelLarge
                        }
                        val dir = remember(block.text) { detectTextDirection(block.text) }
                        val styled = remember(block.text, codeBg, codeFg, linkColor, onFileLinkClick) {
                            buildInlineStyled(block.text, codeBg, codeFg, linkColor, onFileLinkClick)
                        }
                        Text(
                            text = styled,
                            style = style.copy(textDirection = dir),
                            textAlign = TextAlign.Start,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 4.dp)
                        )
                    }
                    is MarkdownBlock.Paragraph -> {
                        val dir = remember(block.text) { detectTextDirection(block.text) }
                        val styled = remember(block.text, codeBg, codeFg, linkColor, onFileLinkClick) {
                            buildInlineStyled(block.text, codeBg, codeFg, linkColor, onFileLinkClick)
                        }
                        Text(
                            text = styled,
                            style = MaterialTheme.typography.bodyLarge.copy(textDirection = dir),
                            textAlign = TextAlign.Start,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    is MarkdownBlock.BulletList -> {
                        MarkdownListBlock(
                            items = block.items,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor,
                            onFileLinkClick = onFileLinkClick
                        )
                    }
                    is MarkdownBlock.OrderedList -> {
                        MarkdownListBlock(
                            items = block.items,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor,
                            onFileLinkClick = onFileLinkClick
                        )
                    }
                    is MarkdownBlock.Blockquote -> {
                        val dir = remember(block.text) { detectTextDirection(block.text) }
                        val styled = remember(block.text, codeBg, codeFg, linkColor, onFileLinkClick) {
                            buildInlineStyled(block.text, codeBg, codeFg, linkColor, onFileLinkClick)
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = M3ExpressiveShape.Medium,
                            color = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                                Text(
                                    text = styled,
                                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = dir),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                    is MarkdownBlock.HorizontalRule -> {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                        )
                    }
                    is MarkdownBlock.Table -> {
                        MarkdownTableBlock(
                            headers = block.headers,
                            rows = block.rows,
                            codeBg = codeBg,
                            codeFg = codeFg,
                            linkColor = linkColor,
                            onFileLinkClick = onFileLinkClick
                        )
                    }
                    is MarkdownBlock.CodeFence -> {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            CodeFenceCard(language = block.language, code = block.code)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownListBlock(
    items: List<MarkdownListItem>,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items.forEach { item ->
            val dir = remember(item.text) { detectTextDirection(item.text) }
            val styled = remember(item.text, codeBg, codeFg, linkColor, onFileLinkClick) {
                buildInlineStyled(item.text, codeBg, codeFg, linkColor, onFileLinkClick)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (item.indent * 14).dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top
            ) {
                Text(
                    text = item.marker,
                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = styled,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = dir),
                    textAlign = TextAlign.Start,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun MarkdownTableBlock(
    headers: List<String>,
    rows: List<List<String>>,
    codeBg: Color,
    codeFg: Color,
    linkColor: Color,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = M3ExpressiveShape.Medium,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                headers.forEach { header ->
                    val styled = remember(header, codeBg, codeFg, linkColor, onFileLinkClick) {
                        buildInlineStyled(header, codeBg, codeFg, linkColor, onFileLinkClick)
                    }
                    Text(
                        text = styled,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.widthIn(min = 84.dp, max = 220.dp)
                    )
                }
            }
            rows.forEach { row ->
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    row.forEach { cell ->
                        val styled = remember(cell, codeBg, codeFg, linkColor, onFileLinkClick) {
                            buildInlineStyled(cell, codeBg, codeFg, linkColor, onFileLinkClick)
                        }
                        Text(
                            text = styled,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.widthIn(min = 84.dp, max = 220.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeFenceCard(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = M3ExpressiveShape.Large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest
    ) {
        Column {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = language.ifBlank { "code" }.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(code))
                            copied = true
                        },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy code",
                            modifier = Modifier.size(16.dp),
                            tint = if (copied) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Text(
                text = code,
                style = MonoCodeStyle.copy(textDirection = TextDirection.Ltr),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            )
        }
    }
}

private fun normalizeExternalUrl(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    return if (trimmed.startsWith("www.", ignoreCase = true)) "https://$trimmed" else trimmed
}

private fun isSupportedExternalUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    return trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("www.", ignoreCase = true) ||
        trimmed.startsWith("mailto:", ignoreCase = true) ||
        trimmed.startsWith("tel:", ignoreCase = true)
}

private fun findBalancedClosingParen(input: String, openParenIndex: Int): Int {
    if (openParenIndex !in input.indices || input[openParenIndex] != '(') return -1
    var depth = 0
    var idx = openParenIndex
    while (idx < input.length) {
        when (input[idx]) {
            '(' -> depth++
            ')' -> {
                depth--
                if (depth == 0) return idx
            }
            '\n' -> return -1
        }
        idx++
    }
    return -1
}

private fun AnnotatedString.Builder.appendLink(
    label: String,
    url: String,
    linkColor: Color,
    inlineCodeBg: Color? = null,
    inlineCodeFg: Color? = null,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
) {
    val normalizedUrl = normalizeExternalUrl(url)
    val isBareUrl = label == url ||
        label == normalizedUrl ||
        label.startsWith("http://", ignoreCase = true) ||
        label.startsWith("https://", ignoreCase = true) ||
        label.startsWith("www.", ignoreCase = true) ||
        label.startsWith("mailto:", ignoreCase = true) ||
        label.startsWith("tel:", ignoreCase = true)
    if (isBareUrl) append(LRI)
    withLink(
        LinkAnnotation.Url(
            url = normalizedUrl,
            styles = TextLinkStyles(
                style = SpanStyle(
                    color = linkColor,
                    textDecoration = TextDecoration.Underline
                )
            )
        )
    ) {
        if (!isBareUrl && inlineCodeBg != null && inlineCodeFg != null) {
            appendInlineStyled(label, inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
        } else {
            append(label)
        }
    }
    if (isBareUrl) append(PDI)
}

private fun consumeBareUrl(input: String, start: Int): String? {
    val isHttp = input.regionMatches(start, "https://", 0, 8, ignoreCase = true) ||
        input.regionMatches(start, "http://", 0, 7, ignoreCase = true)
    val isWww = input.regionMatches(start, "www.", 0, 4, ignoreCase = true) &&
        (start == 0 || !input[start - 1].isLetterOrDigit())
    val isMailto = input.regionMatches(start, "mailto:", 0, 7, ignoreCase = true)
    val isTel = input.regionMatches(start, "tel:", 0, 4, ignoreCase = true)
    if (!isHttp && !isWww && !isMailto && !isTel) return null

    var end = start
    while (end < input.length) {
        val ch = input[end]
        if (ch.isWhitespace() || ch == '<' || ch == '>' || ch == '"' || ch == '\'') break
        end++
    }
    var raw = input.substring(start, end)
    while (raw.isNotEmpty()) {
        val last = raw.last()
        val isTrailingPunct = last in ".,;:!?" ||
            (last == ')' && raw.count { it == '(' } < raw.count { it == ')' }) ||
            (last == ']' && raw.count { it == '[' } < raw.count { it == ']' })
        if (!isTrailingPunct) break
        raw = raw.dropLast(1)
    }
    val minLen = when {
        isHttp -> 9
        isWww -> 6
        isMailto -> 10
        isTel -> 7
        else -> 8
    }
    return raw.takeIf { it.length >= minLen }
}

internal fun linkifyPlainText(input: String, linkColor: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < input.length) {
        val bareUrl = consumeBareUrl(input, i)
        if (bareUrl != null) {
            appendLink(bareUrl, bareUrl, linkColor)
            i += bareUrl.length
        } else {
            append(input[i++])
        }
    }
}

private fun AnnotatedString.Builder.appendFileLink(
    ref: FilePathReference,
    displayLabel: String,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    onFileLinkClick: ((FilePathReference) -> Unit)?
) {
    append(LRI)
    withLink(
        LinkAnnotation.Clickable(
            tag = "file",
            styles = TextLinkStyles(
                style = SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    color = inlineCodeFg,
                    background = inlineCodeBg,
                    textDecoration = TextDecoration.Underline
                )
            ),
            linkInteractionListener = {
                onFileLinkClick?.invoke(ref)
            }
        )
    ) {
        append(" $displayLabel ")
    }
    append(PDI)
}

private fun consumeBareFileUrl(input: String, start: Int): String? {
    if (!input.regionMatches(start, "file://", 0, 7, ignoreCase = true)) return null
    var end = start
    while (end < input.length) {
        val ch = input[end]
        if (ch.isWhitespace() || ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == '`') break
        end++
    }
    var raw = input.substring(start, end)
    while (raw.isNotEmpty()) {
        val last = raw.last()
        val isTrailingPunct = last in ".,;:!?" ||
            (last == ')' && raw.count { it == '(' } < raw.count { it == ')' })
        if (!isTrailingPunct) break
        raw = raw.dropLast(1)
    }
    return raw.takeIf { it.length > 7 }
}

private fun buildInlineStyled(
    input: String,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
): AnnotatedString = buildAnnotatedString {
    appendInlineStyled(input, inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
}

private fun AnnotatedString.Builder.appendInlineStyled(
    input: String,
    inlineCodeBg: Color,
    inlineCodeFg: Color,
    linkColor: Color,
    onFileLinkClick: ((FilePathReference) -> Unit)? = null
) {
    var i = 0
    while (i < input.length) {
        when {
            input[i] == '[' -> {
                val closeBracket = input.indexOf(']', i + 1)
                if (closeBracket > i + 1 &&
                    closeBracket + 1 < input.length &&
                    input[closeBracket + 1] == '('
                ) {
                    val closeParen = findBalancedClosingParen(input, closeBracket + 1)
                    if (closeParen > closeBracket + 2) {
                        val label = input.substring(i + 1, closeBracket)
                        val rawUrl = input.substring(closeBracket + 2, closeParen).trim()
                        val url = if (rawUrl.startsWith("<") && rawUrl.endsWith(">") && rawUrl.length > 2) {
                            rawUrl.substring(1, rawUrl.length - 1).trim()
                        } else {
                            rawUrl
                        }
                        if (isSupportedExternalUrl(url)) {
                            appendLink(
                                label = label,
                                url = url,
                                linkColor = linkColor,
                                inlineCodeBg = inlineCodeBg,
                                inlineCodeFg = inlineCodeFg,
                                onFileLinkClick = onFileLinkClick
                            )
                            i = closeParen + 1
                            continue
                        }
                        if (url.startsWith("file://", ignoreCase = true)) {
                            val parsed = parseFileUri(url)
                            if (parsed != null) {
                                val cleanLabel = label.trim()
                                val baseLabel = if (cleanLabel.startsWith("file://", ignoreCase = true) ||
                                    (cleanLabel.contains('/') && cleanLabel.length > 36)
                                ) {
                                    parsed.basename
                                } else {
                                    cleanLabel.ifBlank { parsed.basename }
                                }
                                val lineSuffix = if (parsed.startLine != null &&
                                    !baseLabel.contains(':') &&
                                    !baseLabel.contains("#L", ignoreCase = true)
                                ) {
                                    if (parsed.endLine != null && parsed.endLine != parsed.startLine) {
                                        ":${parsed.startLine}-${parsed.endLine}"
                                    } else {
                                        ":${parsed.startLine}"
                                    }
                                } else {
                                    ""
                                }
                                val displayLabel = baseLabel + lineSuffix
                                appendFileLink(
                                    ref = parsed.copy(label = displayLabel),
                                    displayLabel = displayLabel,
                                    inlineCodeBg = inlineCodeBg,
                                    inlineCodeFg = inlineCodeFg,
                                    onFileLinkClick = onFileLinkClick
                                )
                                i = closeParen + 1
                                continue
                            }
                        }
                    }
                }
                append(input[i++])
            }
            input[i] == '<' -> {
                val closeAngle = input.indexOf('>', i + 1)
                if (closeAngle > i + 1) {
                    val inner = input.substring(i + 1, closeAngle).trim()
                    if (isSupportedExternalUrl(inner)) {
                        appendLink(inner, inner, linkColor)
                        i = closeAngle + 1
                        continue
                    }
                    if (inner.startsWith("file://", ignoreCase = true)) {
                        val parsed = parseFileUri(inner)
                        if (parsed != null) {
                            val suffix = when {
                                parsed.startLine != null && parsed.endLine != null && parsed.endLine != parsed.startLine ->
                                    ":${parsed.startLine}-${parsed.endLine}"
                                parsed.startLine != null -> ":${parsed.startLine}"
                                else -> ""
                            }
                            val displayLabel = parsed.basename + suffix
                            appendFileLink(
                                ref = parsed.copy(label = displayLabel),
                                displayLabel = displayLabel,
                                inlineCodeBg = inlineCodeBg,
                                inlineCodeFg = inlineCodeFg,
                                onFileLinkClick = onFileLinkClick
                            )
                            i = closeAngle + 1
                            continue
                        }
                    }
                }
                append(input[i++])
            }
            input.regionMatches(i, "https://", 0, 8, ignoreCase = true) ||
                input.regionMatches(i, "http://", 0, 7, ignoreCase = true) ||
                (input.regionMatches(i, "www.", 0, 4, ignoreCase = true) && (i == 0 || !input[i - 1].isLetterOrDigit())) ||
                input.regionMatches(i, "mailto:", 0, 7, ignoreCase = true) ||
                input.regionMatches(i, "tel:", 0, 4, ignoreCase = true) -> {
                val url = consumeBareUrl(input, i)
                if (url != null) {
                    appendLink(url, url, linkColor)
                    i += url.length
                } else {
                    append(input[i++])
                }
            }
            input.regionMatches(i, "file://", 0, 7, ignoreCase = true) -> {
                val fileUrl = consumeBareFileUrl(input, i)
                val parsed = fileUrl?.let(::parseFileUri)
                if (fileUrl != null && parsed != null) {
                    val suffix = when {
                        parsed.startLine != null && parsed.endLine != null && parsed.endLine != parsed.startLine ->
                            ":${parsed.startLine}-${parsed.endLine}"
                        parsed.startLine != null -> ":${parsed.startLine}"
                        else -> ""
                    }
                    val displayLabel = parsed.basename + suffix
                    appendFileLink(
                        ref = parsed.copy(label = displayLabel),
                        displayLabel = displayLabel,
                        inlineCodeBg = inlineCodeBg,
                        inlineCodeFg = inlineCodeFg,
                        onFileLinkClick = onFileLinkClick
                    )
                    i += fileUrl.length
                } else {
                    append(input[i++])
                }
            }
            input.startsWith("***", i) -> {
                val end = input.indexOf("***", i + 3)
                if (end > i + 3) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic)) {
                        appendInlineStyled(input.substring(i + 3, end), inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
                    }
                    i = end + 3
                } else {
                    append(input[i++])
                }
            }
            input.startsWith("**", i) -> {
                val end = input.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        appendInlineStyled(input.substring(i + 2, end), inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
                    }
                    i = end + 2
                } else {
                    append(input[i++])
                }
            }
            input.startsWith("__", i) -> {
                val end = input.indexOf("__", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        appendInlineStyled(input.substring(i + 2, end), inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
                    }
                    i = end + 2
                } else {
                    append(input[i++])
                }
            }
            input.startsWith("~~", i) -> {
                val end = input.indexOf("~~", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        appendInlineStyled(input.substring(i + 2, end), inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
                    }
                    i = end + 2
                } else {
                    append(input[i++])
                }
            }
            input.startsWith("`", i) -> {
                val end = input.indexOf('`', i + 1)
                if (end > i + 1) {
                    append(LRI)
                    withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = inlineCodeBg,
                            color = inlineCodeFg
                        )
                    ) {
                        append(" ${input.substring(i + 1, end)} ")
                    }
                    append(PDI)
                    i = end + 1
                } else {
                    append(input[i++])
                }
            }
            !input.startsWith("**", i) && input.startsWith("*", i) -> {
                val end = input.indexOf('*', i + 1)
                val lineBreak = input.indexOf('\n', i + 1)
                if (end > i + 1 && (lineBreak == -1 || end < lineBreak)) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                        appendInlineStyled(input.substring(i + 1, end), inlineCodeBg, inlineCodeFg, linkColor, onFileLinkClick)
                    }
                    i = end + 1
                } else {
                    append(input[i++])
                }
            }
            else -> append(input[i++])
        }
    }
}
