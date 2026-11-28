package dev.local.aichangereviewer.session

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.Computable

/**
 * Runs [block] inside a read action safely from either the EDT or a background thread.
 *
 * [ReadAction.computeBlocking] asserts a background thread on IntelliJ Platform 2026.3
 * and logs an IDE error when invoked on the EDT.
 */
internal fun <T> inReadAction(block: () -> T): T {
    val application = ApplicationManager.getApplication()
    if (application.isReadAccessAllowed) {
        return block()
    }
    if (application.isDispatchThread) {
        return application.runReadAction(Computable { block() })
    }
    return ReadAction.computeBlocking<T, RuntimeException> { block() }
}
