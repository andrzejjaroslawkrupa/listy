package io.github.desktoptodo.listy.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import io.github.desktoptodo.listy.ListyTheme
import io.github.desktoptodo.listy.R
import io.github.desktoptodo.listy.Repo
import io.github.desktoptodo.listy.SetupScreen
import kotlinx.coroutines.launch

/** Opened when a widget is added (and on "reconfigure"): pick which list the widget shows. */
class ConfigActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val widgetId = intent?.extras?.getInt(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        setResult(RESULT_CANCELED, result)
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return finish()
        Repo.cached(this)

        setContent {
            ListyTheme {
                Surface(Modifier.fillMaxSize()) {
                    val scope = rememberCoroutineScope()
                    var needsUrl by remember { mutableStateOf(Repo.url(this@ConfigActivity).isEmpty()) }
                    if (needsUrl) {
                        SetupScreen(onDone = { needsUrl = false })
                    } else {
                        Picker { listId ->
                            scope.launch {
                                val glanceId = GlanceAppWidgetManager(this@ConfigActivity).getGlanceIdBy(widgetId)
                                updateAppWidgetState(this@ConfigActivity, glanceId) { it[ListWidget.LIST] = listId }
                                Render.one(this@ConfigActivity, ListWidget(), glanceId)
                                Repo.schedule(this@ConfigActivity)
                                setResult(RESULT_OK, result)
                                finish()
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun Picker(onPick: (String) -> Unit) {
        val snap by Repo.state.collectAsState()
        LaunchedEffect(Unit) { Repo.refresh(this@ConfigActivity) }
        Column(Modifier.padding(top = 48.dp)) {
            Text(stringResource(R.string.which_list), Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            if (snap.lists.isEmpty()) {
                Text(
                    if (snap.online) stringResource(R.string.loading) else snap.error ?: stringResource(R.string.no_connection),
                    Modifier.padding(16.dp),
                )
            }
            for (l in snap.lists) {
                ListItem(
                    headlineContent = { Text(l.title) },
                    supportingContent = { Text(if (l.isNote) stringResource(R.string.note) else pluralStringResource(R.plurals.open_items, l.open, l.open)) },
                    modifier = Modifier.clickable { onPick(l.id) },
                )
                HorizontalDivider()
            }
        }
    }
}
