package io.github.desktoptodo.listy.widget

import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.util.Log
import io.github.desktoptodo.listy.Repo
import androidx.datastore.preferences.core.Preferences
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Draws widgets right away, in this process.
 *
 * Glance's own `update()` draws in a WorkManager job, which Android (and Samsung/Asus battery managers)
 * may postpone for a long time when the app is rarely opened. A launcher that reloads meanwhile
 * (reboot, launcher restart, app update) is left showing the grey loading spinner. So every update
 * goes through here, and Glance's job is only the fallback if drawing fails.
 */
object Render {
    private const val TAG = "ListyWidget"
    private val drawing = Mutex()

    fun widgetFor(c: Context, appWidgetId: Int): GlanceAppWidget {
        val provider = AppWidgetManager.getInstance(c).getAppWidgetInfo(appWidgetId)?.provider?.className
        return if (provider == CoverWidgetReceiver::class.java.name) CoverWidget() else ListWidget()
    }

    /**
     * All placed widgets of one kind, as Android knows them. Not Glance's getGlanceIds(): that goes by a saved
     * map of widget class names, which the release build shortens differently in every version and which is
     * only refreshed by the super.onUpdate() we skip. After an app update it finds nothing, so nothing is redrawn.
     */
    fun placed(c: Context, receiver: Class<out GlanceAppWidgetReceiver>): List<GlanceId> {
        val m = GlanceAppWidgetManager(c)
        return AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, receiver)).map { m.getGlanceIdBy(it) }
    }

    /** One at a time: Glance cancels a drawing when another one of the same widget starts. */
    suspend fun one(c: Context, widget: GlanceAppWidget, glanceId: GlanceId): Unit = drawing.withLock {
        val m = GlanceAppWidgetManager(c)
        val appWidgetId = m.getAppWidgetId(glanceId)
        val am = AppWidgetManager.getInstance(c)
        try {
            val state = getAppWidgetState<Preferences>(c, PreferencesGlanceStateDefinition, glanceId)
            val views = withTimeout(8000) {  // never let a stuck drawing block the next ones
                widget.compose(c, glanceId, options = am.getAppWidgetOptions(appWidgetId), state = state)
            }
            am.updateAppWidget(appWidgetId, views)
        } catch (e: Exception) {
            Log.w(TAG, "direct draw of widget $appWidgetId failed, falling back to Glance", e)
            widget.update(c, glanceId)
        }
    }

    suspend fun ids(c: Context, appWidgetIds: IntArray) {
        val m = GlanceAppWidgetManager(c)
        for (id in appWidgetIds) one(c, widgetFor(c, id), m.getGlanceIdBy(id))
    }

    /** For AppWidgetProvider callbacks: keeps the receiver alive until the widgets are drawn and refreshed. */
    fun fromReceiver(receiver: BroadcastReceiver, c: Context, appWidgetIds: IntArray) {
        val pending = receiver.goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try {
                ids(c.applicationContext, appWidgetIds)
                Repo.schedule(c.applicationContext)
                withTimeoutOrNull(20_000) { Repo.refreshForWidgets(c.applicationContext) }  // redraws if anything changed
            } finally {
                pending.finish()
            }
        }
    }
}
