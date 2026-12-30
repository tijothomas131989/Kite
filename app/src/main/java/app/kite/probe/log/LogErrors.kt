package app.kite.probe.log

import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * For Kite's long-lived background work (D72): an error that nobody caught is written
 * to the log (and so into the report) instead of closing the app. In a moving car a
 * dashboard that keeps running matters more than one failed background step.
 */
val LogErrors = CoroutineExceptionHandler { ctx, e ->
    AppLog.i("error", "Uncaught in background work ${ctx[kotlinx.coroutines.CoroutineName]?.name ?: ""}: ${e.javaClass.name}: ${e.message}")
    AppLog.i("error", e.stackTrace.take(8).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
}
