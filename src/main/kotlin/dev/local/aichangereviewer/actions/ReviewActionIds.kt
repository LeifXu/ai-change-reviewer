package dev.local.aichangereviewer.actions

object ReviewActionIds {
    const val START_CAPTURE = "dev.local.aichangereviewer.actions.StartCapture"
    const val STOP_CAPTURE = "dev.local.aichangereviewer.actions.StopCapture"
    const val NEXT_CHANGE = "dev.local.aichangereviewer.actions.NextChange"
    const val PREVIOUS_CHANGE = "dev.local.aichangereviewer.actions.PreviousChange"
    const val ACCEPT_CHANGE_AT_CARET = "dev.local.aichangereviewer.actions.AcceptChangeAtCaret"
    const val REJECT_CHANGE_AT_CARET = "dev.local.aichangereviewer.actions.RejectChangeAtCaret"
    const val SHOW_DIFF_AT_CARET = "dev.local.aichangereviewer.actions.ShowDiffAtCaret"
    const val ACCEPT_FILE = "dev.local.aichangereviewer.actions.AcceptFile"
    const val REJECT_FILE = "dev.local.aichangereviewer.actions.RejectFile"
    const val ACCEPT_SESSION = "dev.local.aichangereviewer.actions.AcceptSession"
    const val REJECT_SESSION = "dev.local.aichangereviewer.actions.RejectSession"
    const val OPEN_TOOL_WINDOW = "dev.local.aichangereviewer.actions.OpenReviewToolWindow"
    const val TOOLBAR = "dev.local.aichangereviewer.actions.Toolbar"
    const val TOOLS_MENU = "dev.local.aichangereviewer.actions.ToolsMenu"
    const val TOOLBAR_PLACE = "AIChangeReviewer.Toolbar"

    val ALL: List<String> = listOf(
        START_CAPTURE,
        STOP_CAPTURE,
        ACCEPT_CHANGE_AT_CARET,
        REJECT_CHANGE_AT_CARET,
        SHOW_DIFF_AT_CARET,
        ACCEPT_FILE,
        REJECT_FILE,
        ACCEPT_SESSION,
        REJECT_SESSION,
        PREVIOUS_CHANGE,
        NEXT_CHANGE,
        OPEN_TOOL_WINDOW,
    )

    /**
     * Defaults that are registered on keymap `$default`.
     *
     * Ctrl+Alt+Y is Synchronize and Ctrl+Alt+N is Inline (also Git.CreateNewBranch)
     * on the `$default` keymap of both GoLand 2026.2.3 and IDEA 2026.2.3. That keymap
     * is the Windows default; 2026.2 ships no separate Windows.xml. Alt+Shift+Y and
     * Alt+Shift+N are free there, so Accept / Reject at caret use them.
     */
    val DEFAULTED: Map<String, String> = mapOf(
        NEXT_CHANGE to "alt PAGE_DOWN",
        PREVIOUS_CHANGE to "alt PAGE_UP",
        ACCEPT_CHANGE_AT_CARET to "alt shift Y",
        REJECT_CHANGE_AT_CARET to "alt shift N",
    )
}
