package dev.vic41148.somn.app.widget

import android.appwidget.AppWidgetProvider
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Shared async runner for [AppWidgetProvider] database/DataStore updates (F-40).
 * Calls [AppWidgetProvider.goAsync] once per broadcast delivery and guarantees
 * [android.content.BroadcastReceiver.PendingResult.finish] completes after all widget
 * IDs in the batch have been rendered.
 */
internal object WidgetAsync {
    @VisibleForTesting
    internal var dispatcher: CoroutineDispatcher = Dispatchers.IO

    @VisibleForTesting
    internal var scopeFactory: () -> CoroutineScope = {
        CoroutineScope(dispatcher + SupervisorJob())
    }

    @VisibleForTesting
    internal var goAsyncFinisher: (AppWidgetProvider) -> (() -> Unit)? = { provider ->
        val pending = runCatching { provider.goAsync() }.getOrNull()
        pending?.let { { it.finish() } }
    }

    fun launch(
        provider: AppWidgetProvider,
        appWidgetIds: IntArray,
        renderOne: suspend (appWidgetId: Int) -> Unit
    ) {
        if (appWidgetIds.isEmpty()) return
        val finishPending = runCatching { goAsyncFinisher(provider) }.getOrNull()
        scopeFactory().launch {
            try {
                for (appWidgetId in appWidgetIds) {
                    renderOne(appWidgetId)
                }
            } finally {
                runCatching { finishPending?.invoke() }
            }
        }
    }
}
