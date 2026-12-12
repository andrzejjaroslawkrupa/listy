package io.github.desktoptodo.listy.widget

import android.annotation.SuppressLint
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.ColorFilter
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextDecoration
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.github.desktoptodo.listy.Item
import io.github.desktoptodo.listy.MainActivity
import io.github.desktoptodo.listy.R
import io.github.desktoptodo.listy.Repo
import io.github.desktoptodo.listy.TodoList
import org.json.JSONObject

/** One home-screen widget = one list, picked in [ConfigActivity] (like the Plasma widget's "list" setting).
 *  [cover] = the Galaxy Z Flip cover screen variant: no config screen there, tap the title to switch list. */
open class ListWidget(private val cover: Boolean = false) : GlanceAppWidget() {
    companion object {
        val LIST = stringPreferencesKey("list")
        val REV = intPreferencesKey("rev")  // bumped by Repo.updateWidgets so every widget recomposes
        val P_LIST = ActionParameters.Key<String>("list")
        val P_LINE = ActionParameters.Key<Int>("line")
        val P_RAW = ActionParameters.Key<String>("raw")
        private const val MAX_LINES = 150
        private const val MAX_CHARS = 1000
    }

    override val stateDefinition = PreferencesGlanceStateDefinition

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val prefs = currentState<Preferences>()
            prefs[REV]  // read so a bump recomposes
            val snap = Repo.cached(context)
            val listId = prefs[LIST]
            val lists = if (cover) Repo.coverLists(context, snap.lists) else snap.lists
            val list = lists.firstOrNull { it.id == listId } ?: if (listId == null || cover) lists.firstOrNull() else null
            GlanceTheme {
                Content(context, list, listId, snap.online)
            }
        }
    }

    @Composable
    private fun Content(context: Context, list: TodoList?, listId: String?, online: Boolean) {
        val fg = GlanceTheme.colors.onSurface
        val open = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(MainActivity.EXTRA_LIST, list?.id ?: listId)
        Column(
            GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground)
                .cornerRadius(20.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(GlanceModifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    list?.title ?: context.getString(R.string.app_name),
                    GlanceModifier.defaultWeight().clickable(
                        if (cover) actionRunCallback<NextListAction>() else actionStartActivity(open),
                    ),
                    style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 16.sp, fontWeight = FontWeight.Bold),
                    maxLines = 1,
                )
                if (list != null && list.open > 0) {
                    Text(" ${list.open}", style = TextStyle(color = fg, fontSize = 13.sp))
                }
                if (!online) {
                    Text(" " + context.getString(R.string.offline), style = TextStyle(color = ColorProvider(Color(0xFFC62828)), fontSize = 12.sp))
                }
                if (list != null && list.anyDone) {
                    Icon(R.drawable.ic_clear_done, fg, actionRunCallback<ClearAction>(actionParametersOf(P_LIST to list.id)))
                }
                Icon(R.drawable.ic_refresh, fg, actionRunCallback<RefreshAction>())
                if (!cover && list?.isNote != true) {  // on the cover screen the app can't be used anyway
                    Icon(R.drawable.ic_add, fg, actionStartActivity(Intent(open).putExtra(MainActivity.EXTRA_ADD, true)))
                }
            }
            when {
                list == null -> Text(
                    context.getString(if (Repo.url(context).isEmpty()) R.string.widget_setup else R.string.widget_no_list),
                    GlanceModifier.clickable(actionRunCallback<RefreshAction>()),
                    style = TextStyle(color = fg),
                )
                list.note != null -> Note(list.note, if (cover) null else actionStartActivity(open))
                list.items.isEmpty() -> Text(context.getString(R.string.nothing_to_do), style = TextStyle(color = fg, fontSize = 14.sp))
                else -> LazyColumn(GlanceModifier.fillMaxSize()) {
                    items(list.items, itemId = { it.line.toLong() }) { item -> ItemRow(context, list, item, online) }
                }
            }
        }
    }

    /** One row per line, so that a long note scrolls; capped because a widget's content has a size limit. */
    @Composable
    private fun Note(text: String, onClick: androidx.glance.action.Action?) {
        val lines = text.split("\n").let { if (it.size > MAX_LINES) it.take(MAX_LINES) + "…" else it }
        LazyColumn(GlanceModifier.fillMaxSize()) {
            items(lines.size, itemId = { it.toLong() }) { i ->
                Text(
                    lines[i].take(MAX_CHARS).ifEmpty { " " },
                    GlanceModifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick) else it },
                    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 14.sp),
                    maxLines = 100,
                )
            }
        }
    }

    @Composable
    private fun Icon(res: Int, tint: ColorProvider, action: androidx.glance.action.Action) {
        Image(
            ImageProvider(res), null,
            GlanceModifier.size(32.dp).padding(5.dp).clickable(action),
            colorFilter = ColorFilter.tint(tint),
        )
    }

    @Composable
    private fun ItemRow(context: Context, list: TodoList, item: Item, online: Boolean) {
        val fg = GlanceTheme.colors.onSurface
        when (item.kind) {
            "task" -> {
                val toggle = actionRunCallback<ToggleAction>(
                    actionParametersOf(P_LIST to list.id, P_LINE to item.line, P_RAW to item.raw),
                )
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CheckBox(checked = item.done, onCheckedChange = if (online) toggle else null)
                    Column(GlanceModifier.defaultWeight().clickable(toggle)) {
                        Text(
                            item.text,
                            style = TextStyle(
                                color = if (item.done) GlanceTheme.colors.outline else fg, fontSize = 14.sp,
                                textDecoration = if (item.done) TextDecoration.LineThrough else TextDecoration.None,
                            ),
                            maxLines = 2,
                        )
                        item.startLine(context)?.let { line ->
                            Text(
                                line,
                                style = TextStyle(color = GlanceTheme.colors.outline, fontSize = 11.sp),
                            )
                        }
                    }
                    if (item.dueText != null) {
                        val (bg, text) = statusColors(item.status)
                        Spacer(GlanceModifier.width(4.dp))
                        Text(
                            item.dueText,
                            GlanceModifier.background(ColorProvider(bg)).cornerRadius(8.dp)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = TextStyle(color = ColorProvider(text), fontSize = 11.sp),
                        )
                    }
                }
            }
            "heading" -> Text(
                item.text, GlanceModifier.padding(top = 6.dp, bottom = 2.dp),
                style = TextStyle(color = GlanceTheme.colors.primary, fontSize = 13.sp, fontWeight = FontWeight.Bold),
            )
            else -> Text(item.text, style = TextStyle(color = GlanceTheme.colors.outline, fontSize = 12.sp))
        }
    }
}

/** Same colours as the web page / Plasma widget: grey before the date, green week, yellow week, red after. */
fun statusColors(status: String?): Pair<Color, Color> = when (status) {
    "green" -> Color(0xFF2E7D32) to Color.White
    "yellow" -> Color(0xFFF9A825) to Color.Black
    "red" -> Color(0xFFC62828) to Color.White
    else -> Color(0xFF757575) to Color.White
}

class ToggleAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val data = JSONObject().put("line", parameters[ListWidget.P_LINE]).put("text", parameters[ListWidget.P_RAW])
        Repo.act(context, parameters[ListWidget.P_LIST] ?: return, "toggle", data)
    }
}

class ClearAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Repo.act(context, parameters[ListWidget.P_LIST] ?: return, "clear")
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        Repo.refresh(context)
        Repo.updateWidgets(context)  // even if nothing changed, e.g. to show a newly picked list
    }
}

/** Cover screen: tapping the title shows the next list. */
class NextListAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ids = Repo.coverLists(context).map { it.id }
        if (ids.isEmpty()) return
        updateAppWidgetState(context, glanceId) {
            val i = ids.indexOf(it[ListWidget.LIST] ?: ids.first())
            it[ListWidget.LIST] = ids[(i + 1) % ids.size]
        }
        Render.one(context, CoverWidget(), glanceId)
    }
}

class CoverWidget : ListWidget(cover = true)

/** Both receivers draw directly (see [Render]) instead of Glance's WorkManager job. */
abstract class DirectReceiver : GlanceAppWidgetReceiver() {
    // no super calls on purpose: super would start Glance's WorkManager job, the thing that gets stuck
    @SuppressLint("MissingSuperCall")
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Render.fromReceiver(this, context, appWidgetIds)
    }

    @SuppressLint("MissingSuperCall")
    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        Render.fromReceiver(this, context, intArrayOf(appWidgetId))
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        Repo.schedule(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        // the 15-min sync serves both kinds: stop it only when no widget of either kind is left
        val am = AppWidgetManager.getInstance(context)
        val left = listOf(ListWidgetReceiver::class.java, CoverWidgetReceiver::class.java)
            .sumOf { am.getAppWidgetIds(ComponentName(context, it)).size }
        if (left == 0) Repo.unschedule(context)
    }
}

class CoverWidgetReceiver : DirectReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CoverWidget()
}

class ListWidgetReceiver : DirectReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ListWidget()
}
