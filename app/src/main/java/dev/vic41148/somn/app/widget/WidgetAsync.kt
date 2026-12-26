package dev.vic41148.somn.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import androidx.annotation.VisibleForTesting
import dev.vic41148.somn.app.MainActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Shared launch PendingIntent for all home-screen widgets (F-46): ensures single-top
 * delivery via [MainActivity.onNewIntent] without duplicating task stacks or dropping extras.
 */
internal fun widgetMainLaunchPendingIntent(
    context: Context,
    requestCode: Int,
    configureIntent: Intent.() -> Unit = {}
): PendingIntent {
    val launch = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_CLEAR_TOP or
            Intent.FLAG_ACTIVITY_SINGLE_TOP
        configureIntent()
    }
    return PendingIntent.getActivity(
        context,
        requestCode,
        launch,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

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
