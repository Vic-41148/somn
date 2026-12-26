package dev.vic41148.somn.core.data.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent

/**
 * Dispatches explicit component broadcasts to every installed Somn widget provider
 * whenever sessions, alarms, preferences, profile targets, or tracking state change,
 * avoiding implicit manifest broadcasts dropped on API 26+ (F-40).
 */
object WidgetRefresher {
    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
    }

    fun notifyAll(context: Context? = appContext) {
        dispatch(context, AppWidgetManager.ACTION_APPWIDGET_UPDATE, includeWidgetIds = true)
    }

    fun notifyAction(context: Context? = appContext, action: String) {
        dispatch(context, action, includeWidgetIds = false)
    }

    private fun dispatch(context: Context?, action: String, includeWidgetIds: Boolean) {
        val ctx = context?.applicationContext ?: context ?: return
        val manager = runCatching { AppWidgetManager.getInstance(ctx) }.getOrNull() ?: return
        val providers = runCatching {
            manager.installedProviders
                .filter { it.provider.packageName == ctx.packageName }
                .distinctBy { it.provider }
        }.getOrDefault(emptyList())
        if (providers.isEmpty() && !includeWidgetIds) {
            runCatching { ctx.sendBroadcast(Intent(action).setPackage(ctx.packageName)) }
            return
        }
        for (info in providers) {
            val ids = runCatching { manager.getAppWidgetIds(info.provider) }.getOrDefault(intArrayOf())
            if (ids.isNotEmpty()) {
                val intent = Intent(action).apply {
                    component = info.provider
                    if (includeWidgetIds) {
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                }
                runCatching { ctx.sendBroadcast(intent) }
            }
        }
    }
}
