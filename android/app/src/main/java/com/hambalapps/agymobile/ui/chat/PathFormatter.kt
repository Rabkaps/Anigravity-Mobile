package com.hambalapps.agymobile.ui.chat

import android.net.Uri

data class FilePathReference(
    val label: String,
    val path: String,
    val startLine: Int? = null,
    val endLine: Int? = null
) {
    val basename: String
        get() = path
            .replace('\\', '/')
            .trimEnd('/')
            .substringAfterLast('/')
            .ifBlank { label.ifBlank { path } }

    val lineRangeLabel: String?
        get() = when {
            startLine != null && endLine != null && endLine != startLine -> "L$startLine–$endLine"
            startLine != null -> "L$startLine"
            else -> null
        }
}

private val FILE_FRAGMENT_LINE_REGEX = Regex("""^L?(\d+)(?:-L?(\d+))?$""", RegexOption.IGNORE_CASE)
private val WINDOWS_DRIVE_PREFIX_REGEX = Regex("""^/[A-Za-z]:/.*""")
private val TOOL_PATH_PREFIXES = listOf(
    "File ",
    "Read ",
    "Edit ",
    "Write ",
    "View ",
    "Delete ",
    "Create "
)

fun parseFileUri(rawUrl: String): FilePathReference? {
    val trimmed = rawUrl.trim()
    if (!trimmed.startsWith("file://", ignoreCase = true)) return null

    val hashIdx = trimmed.indexOf('#')
    val uriPart = if (hashIdx >= 0) trimmed.substring(0, hashIdx) else trimmed
    val fragment = if (hashIdx >= 0) trimmed.substring(hashIdx + 1).trim() else ""

    var startLine: Int? = null
    var endLine: Int? = null
    if (fragment.isNotEmpty()) {
        val match = FILE_FRAGMENT_LINE_REGEX.matchEntire(fragment)
        if (match != null) {
            startLine = match.groupValues[1].toIntOrNull()
            endLine = match.groupValues[2].takeIf { it.isNotBlank() }?.toIntOrNull()
        }
    }

    val afterScheme = uriPart.substring(7) // strip "file://"
    val decoded = runCatching { Uri.decode(afterScheme) }.getOrDefault(afterScheme)
    val normalized = decoded.replace('\\', '/')
    val path = if (WINDOWS_DRIVE_PREFIX_REGEX.matches(normalized)) {
        normalized.drop(1)
    } else {
        normalized
    }
    if (path.isBlank()) return null

    return FilePathReference(
        label = "",
        path = path,
        startLine = startLine,
        endLine = endLine
    )
}

fun shortenDisplayPath(
    rawPath: String,
    workspaceCwd: String = "",
    engineHome: String = ""
): String {
    val normPath = normalizeSlashes(rawPath)
    if (normPath.isEmpty()) return ""

    val normCwd = normalizeSlashes(workspaceCwd)
    if (normCwd.isNotEmpty()) {
        if (normPath == normCwd) return "."
        if (normPath.startsWith("$normCwd/")) {
            return normPath.removePrefix("$normCwd/")
        }
    }

    val normHome = normalizeSlashes(engineHome)
    if (normHome.isNotEmpty()) {
        if (normPath == normHome) return "~"
        if (normPath.startsWith("$normHome/")) {
            return "~/" + normPath.removePrefix("$normHome/")
        }
    }

    if (normPath == "/storage/emulated/0") return "/sdcard"
    if (normPath.startsWith("/storage/emulated/0/")) {
        return "/sdcard/" + normPath.removePrefix("/storage/emulated/0/")
    }

    return normPath
}

fun middleEllipsizePath(path: String, maxChars: Int = 38): String {
    val norm = path.replace('\\', '/').trim()
    if (norm.length <= maxChars) return norm

    val segments = norm.split('/').filter { it.isNotEmpty() }
    if (segments.size < 3) {
        return "…" + norm.takeLast((maxChars - 1).coerceAtLeast(1))
    }

    val first = if (norm.startsWith("/")) "/${segments.first()}" else segments.first()
    val parent = segments[segments.size - 2]
    val file = segments.last()

    val withParent = "$first/…/$parent/$file"
    if (withParent.length <= maxChars + 6) return withParent

    val compact = "$first/…/$file"
    if (compact.length <= maxChars + 4) return compact

    val tailOnly = "…/$file"
    return if (tailOnly.length <= maxChars) tailOnly else "…" + file.takeLast((maxChars - 1).coerceAtLeast(1))
}

fun formatToolTitleForDisplay(
    title: String,
    workspaceCwd: String = "",
    engineHome: String = ""
): String {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return ""

    val normCwd = normalizeSlashes(workspaceCwd)
    val normHome = normalizeSlashes(engineHome)

    var replaced = trimmed
    if (normCwd.length >= 4) {
        replaced = replaced.replace("$normCwd/", "").replace(normCwd, ".")
    }
    if (normHome.length >= 4) {
        replaced = replaced.replace("$normHome/", "~/").replace(normHome, "~")
    }
    replaced = replaced
        .replace("/storage/emulated/0/", "/sdcard/")
        .replace("/storage/emulated/0", "/sdcard")

    for (prefix in TOOL_PATH_PREFIXES) {
        if (trimmed.startsWith(prefix, ignoreCase = true)) {
            val actualPrefix = trimmed.substring(0, prefix.length)
            val rest = trimmed.substring(prefix.length).trim()
            if (rest.contains('/') && !rest.any { it.isWhitespace() }) {
                val shortened = shortenDisplayPath(rest, workspaceCwd, engineHome)
                return actualPrefix + middleEllipsizePath(shortened, maxChars = 34)
            }
        }
    }

    if (replaced.contains('/') && !replaced.any { it.isWhitespace() }) {
        val shortened = shortenDisplayPath(replaced, workspaceCwd, engineHome)
        return middleEllipsizePath(shortened, maxChars = 38)
    }

    return replaced
}

private fun normalizeSlashes(path: String): String {
    val clean = path.trim().replace('\\', '/')
    return if (clean.length > 1) clean.trimEnd('/') else clean
}
