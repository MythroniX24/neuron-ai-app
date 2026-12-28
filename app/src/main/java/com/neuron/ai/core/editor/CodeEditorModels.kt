package com.neuron.ai.core.editor

import kotlinx.serialization.Serializable

enum class EditorLanguage(val label: String) {
    KOTLIN("Kotlin"),
    JAVA("Java"),
    JAVASCRIPT("JavaScript"),
    TYPESCRIPT("TypeScript"),
    PYTHON("Python"),
    HTML("HTML"),
    CSS("CSS"),
    JSON("JSON"),
    XML("XML"),
    MARKDOWN("Markdown"),
    YAML("YAML"),
    GRADLE("Gradle"),
    SQL("SQL"),
    SHELL("Shell"),
    RUST("Rust"),
    GO("Go"),
    C_CPP("C/C++"),
    DART("Dart"),
    PHP("PHP"),
    TOML("TOML"),
    TEXT("Plain Text");

    companion object {
        fun fromFileName(name: String): EditorLanguage {
            val lower = name.trim().lowercase()
            return when {
                lower == "build.gradle" || lower == "settings.gradle" ||
                    lower.endsWith(".gradle") || lower.endsWith(".gradle.kts") -> GRADLE
                lower.endsWith(".kt") || lower.endsWith(".kts") -> KOTLIN
                lower.endsWith(".java") -> JAVA
                lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs") || lower.endsWith(".jsx") -> JAVASCRIPT
                lower.endsWith(".ts") || lower.endsWith(".tsx") -> TYPESCRIPT
                lower.endsWith(".py") || lower.endsWith(".pyw") -> PYTHON
                lower.endsWith(".html") || lower.endsWith(".htm") -> HTML
                lower.endsWith(".css") || lower.endsWith(".scss") || lower.endsWith(".sass") -> CSS
                lower.endsWith(".json") || lower.endsWith(".jsonc") -> JSON
                lower.endsWith(".xml") || lower.endsWith(".svg") || lower.endsWith(".plist") -> XML
                lower.endsWith(".md") || lower.endsWith(".markdown") -> MARKDOWN
                lower.endsWith(".yml") || lower.endsWith(".yaml") -> YAML
                lower.endsWith(".sql") -> SQL
                lower.endsWith(".sh") || lower.endsWith(".bash") || lower.endsWith(".zsh") -> SHELL
                lower.endsWith(".rs") -> RUST
                lower.endsWith(".go") -> GO
                lower.endsWith(".c") || lower.endsWith(".cpp") || lower.endsWith(".cc") ||
                    lower.endsWith(".h") || lower.endsWith(".hpp") -> C_CPP
                lower.endsWith(".dart") -> DART
                lower.endsWith(".php") -> PHP
                lower.endsWith(".toml") -> TOML
                lower.endsWith(".txt") || lower.endsWith(".properties") || lower.endsWith(".log") ||
                    lower.endsWith(".env") || lower.endsWith(".gitignore") -> TEXT
                else -> TEXT
            }
        }
    }
}

@Serializable
enum class EditorThemePreset(val label: String) {
    LIGHT_DEFAULT("White & Blue"),
    SOFT_BLUE("Soft Ice Blue"),
    DARK("Dark Code")
}

@Serializable
enum class EditorFontFamilyOption(val label: String) {
    MONOSPACE("Monospace"),
    SANS_SERIF("Sans Serif"),
    SERIF("Serif")
}

@Serializable
enum class ExplorerSortOrder(val label: String) {
    NAME("Name"),
    MODIFIED("Modified"),
    SIZE("Size"),
    TYPE("Type")
}

@Serializable
data class EditorSettings(
    val fontSizeSp: Int = 13,
    val fontFamily: EditorFontFamilyOption = EditorFontFamilyOption.MONOSPACE,
    val tabSize: Int = 4,
    val wordWrap: Boolean = true,
    val showLineNumbers: Boolean = true,
    val syntaxHighlighting: Boolean = true,
    val autoIndent: Boolean = true,
    val theme: EditorThemePreset = EditorThemePreset.LIGHT_DEFAULT,
    val autoSave: Boolean = true,
    val highlightCurrentLine: Boolean = true,
    val autoCloseBrackets: Boolean = true,
    val showIndentGuides: Boolean = true,
    val showHiddenFiles: Boolean = true,
    val sortOrder: ExplorerSortOrder = ExplorerSortOrder.NAME
)

data class FileTreeNode(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val depth: Int,
    val isExpanded: Boolean
) {
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
}

data class FileInfo(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val itemCount: Int,
    val lastModifiedMs: Long,
    val languageLabel: String,
    val canRead: Boolean,
    val canWrite: Boolean
)

data class CodeSymbol(
    val name: String,
    val kind: String,
    val lineNumber: Int
)

data class CodeDiagnostic(
    val lineNumber: Int,
    val severity: String,
    val message: String
)

enum class EditorTabKind {
    CODE,
    IMAGE,
    VIDEO;

    companion object {
        private val IMAGE_EXTS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg")
        private val VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp")

        fun fromFileName(name: String): EditorTabKind {
            val ext = name.substringAfterLast('.', "").trim().lowercase()
            return when {
                ext in IMAGE_EXTS -> IMAGE
                ext in VIDEO_EXTS -> VIDEO
                else -> CODE
            }
        }
    }
}

data class OpenEditorTab(
    val filePath: String,
    val fileName: String,
    val content: String,
    val savedContent: String,
    val selectionStart: Int = 0,
    val selectionEnd: Int = 0,
    val undoStack: List<String> = emptyList(),
    val redoStack: List<String> = emptyList(),
    val lastModifiedMs: Long = 0L,
    val tabKind: EditorTabKind = EditorTabKind.fromFileName(fileName)
) {
    val isDirty: Boolean get() = tabKind == EditorTabKind.CODE && content != savedContent
    val isMediaTab: Boolean get() = tabKind != EditorTabKind.CODE
    val language: EditorLanguage get() = EditorLanguage.fromFileName(fileName)
}
