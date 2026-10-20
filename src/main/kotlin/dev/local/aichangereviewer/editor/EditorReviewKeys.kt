package dev.local.aichangereviewer.editor

import com.intellij.openapi.util.Key

internal object EditorReviewKeys {
    val HUNK_ID: Key<String> = Key.create("ai.change.reviewer.hunkId")
    val ROLE: Key<String> = Key.create("ai.change.reviewer.role")

    const val GREEN: String = "green"
    const val WORD: String = "word"
    const val GUTTER: String = "gutter"
    const val DELETED: String = "deleted"
    const val CONTROLS: String = "controls"
    const val RESTORED: String = "restored"
}
