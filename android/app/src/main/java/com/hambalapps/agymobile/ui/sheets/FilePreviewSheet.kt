package com.hambalapps.agymobile.ui.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hambalapps.agymobile.ui.chat.FilePathReference
import com.hambalapps.agymobile.ui.chat.shortenDisplayPath
import com.hambalapps.agymobile.ui.theme.M3ExpressiveShape
import com.hambalapps.agymobile.ui.theme.MonoCodeStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface FilePreviewState {
    data object Loading : FilePreviewState
    data class Lines(val lines: List<String>, val truncated: Boolean) : FilePreviewState
    data class Directory(val entries: List<String>, val truncated: Boolean) : FilePreviewState
    data object Unavailable : FilePreviewState
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilePreviewSheet(
    fileRef: FilePathReference,
    workspaceCwd: String,
    engineHome: String,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        FilePreviewContent(
            fileRef = fileRef,
            workspaceCwd = workspaceCwd,
            engineHome = engineHome,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp)
        )
    }
}

@Composable
fun FilePreviewContent(
    fileRef: FilePathReference,
    workspaceCwd: String,
    engineHome: String,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    val previewState by produceState<FilePreviewState>(
        initialValue = FilePreviewState.Loading,
        key1 = fileRef.path,
        key2 = workspaceCwd
    ) {
        value = withContext(Dispatchers.IO) {
            val direct = File(fileRef.path)
            val resolved = when {
                direct.exists() -> direct
                !fileRef.path.startsWith("/") && workspaceCwd.isNotBlank() ->
                    File(workspaceCwd, fileRef.path).takeIf { it.exists() }
                else -> null
            }

            if (resolved == null) {
                FilePreviewState.Unavailable
            } else if (resolved.isDirectory) {
                val list = resolved.listFiles()
                    ?.sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
                    .orEmpty()
                val truncated = list.size > 100
                val names = list.take(100).map { f ->
                    if (f.isDirectory) "${f.name}/" else f.name
                }
                FilePreviewState.Directory(names, truncated)
            } else if (resolved.canRead()) {
                runCatching {
                    val maxLines = 600
                    val maxBytes = 64 * 1024
                    val lines = ArrayList<String>()
                    var bytesRead = 0
                    var truncated = false
                    resolved.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            bytesRead += line.length + 1
                            if (lines.size >= maxLines || bytesRead > maxBytes) {
                                truncated = true
                                break
                            }
                            lines.add(line)
                        }
                    }
                    FilePreviewState.Lines(lines, truncated)
                }.getOrElse { FilePreviewState.Unavailable }
            } else {
                FilePreviewState.Unavailable
            }
        }
    }

    val displayPath = remember(fileRef.path, workspaceCwd, engineHome) {
        shortenDisplayPath(fileRef.path, workspaceCwd, engineHome)
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (previewState is FilePreviewState.Directory) {
                        Icons.Rounded.Folder
                    } else {
                        Icons.Rounded.Description
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = fileRef.basename,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        fileRef.lineRangeLabel?.let { rangeLabel ->
                            Surface(
                                shape = M3ExpressiveShape.Full,
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = rangeLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = displayPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(fileRef.path))
                        copied = true
                    }
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = "Copy full path",
                        tint = if (copied) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            when (val st = previewState) {
                FilePreviewState.Loading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(160.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
                FilePreviewState.Unavailable -> {
                    Surface(
                        shape = M3ExpressiveShape.Large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalAlignment = Alignment.Start
                        ) {
                            Text(
                                text = "File is not accessible locally on this device.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FilledTonalButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(fileRef.path))
                                    copied = true
                                },
                                shape = M3ExpressiveShape.Full
                            ) {
                                Icon(
                                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (copied) "Copied" else "Copy path")
                            }
                        }
                    }
                }
                is FilePreviewState.Directory -> {
                    Surface(
                        shape = M3ExpressiveShape.Large,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (st.entries.isEmpty()) {
                                    Text(
                                        text = "(Empty directory)",
                                        style = MonoCodeStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    st.entries.forEach { entry ->
                                        Text(
                                            text = entry,
                                            style = MonoCodeStyle.copy(textDirection = TextDirection.Ltr),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                    if (st.truncated) {
                                        Text(
                                            text = "… (truncated to 100 entries)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                is FilePreviewState.Lines -> {
                    val highlightStart = fileRef.startLine
                    val highlightEnd = fileRef.endLine ?: fileRef.startLine
                    val highlightBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    Surface(
                        shape = M3ExpressiveShape.Large,
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                    ) {
                        SelectionContainer {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .horizontalScroll(rememberScrollState())
                                    .padding(vertical = 10.dp)
                            ) {
                                st.lines.forEachIndexed { idx, line ->
                                    val lineNum = idx + 1
                                    val isHighlighted = highlightStart != null &&
                                        highlightEnd != null &&
                                        lineNum in highlightStart..highlightEnd
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(if (isHighlighted) highlightBg else Color.Transparent)
                                            .padding(horizontal = 12.dp, vertical = 1.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = lineNum.toString().padStart(4, ' '),
                                            style = MonoCodeStyle.copy(textDirection = TextDirection.Ltr),
                                            color = if (isHighlighted) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                                            }
                                        )
                                        Text(
                                            text = line,
                                            style = MonoCodeStyle.copy(textDirection = TextDirection.Ltr),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                                if (st.truncated) {
                                    Text(
                                        text = "… (preview truncated at 600 lines / 64 KB)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
    }
}
