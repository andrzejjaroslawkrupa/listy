package io.github.desktoptodo.listy

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.desktoptodo.listy.widget.statusColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_LIST = "list"
        const val EXTRA_ADD = "add"
    }

    private var openList by mutableStateOf<String?>(null)
    private var focusAdd by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Repo.cached(this)
        handle(intent)
        // poll every 3 s while the app is on screen, like the web page; widgets follow along
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                Repo.updateWidgets(this@MainActivity)  // opening the app always redraws the widgets
                while (true) {
                    if (Repo.url(this@MainActivity).isNotEmpty()) Repo.refresh(this@MainActivity)
                    delay(3000)
                }
            }
        }
        setContent {
            ListyTheme {
                var setup by remember { mutableStateOf(Repo.url(this).isEmpty()) }
                if (setup) {
                    Surface(Modifier.fillMaxSize()) { SetupScreen(onDone = { setup = false }) }
                } else {
                    Lists(onSettings = { setup = true })
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        intent?.getStringExtra(EXTRA_LIST)?.let { openList = it }
        focusAdd = intent?.getBooleanExtra(EXTRA_ADD, false) == true
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Lists(onSettings: () -> Unit) {
        val snap by Repo.state.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val lists = snap.lists
        val pager = rememberPagerState { lists.size }
        val current = lists.getOrNull(pager.currentPage)

        LaunchedEffect(openList, lists.size) {
            val i = lists.indexOfFirst { it.id == openList }
            if (i >= 0) {
                pager.scrollToPage(i)
                openList = null
            }
        }
        LaunchedEffect(snap.error) { snap.error?.takeIf { snap.online }?.let { snackbar.showSnackbar(it) } }

        fun act(list: String, action: String, data: JSONObject = JSONObject()) =
            scope.launch { Repo.act(this@MainActivity, list, action, data) }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        if (current?.anyDone == true && snap.online) {
                            TextButton(onClick = { act(current.id, "clear") }) { Text(stringResource(R.string.clear_done)) }
                        }
                        IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.server_address)) }
                    },
                )
            },
            snackbarHost = { SnackbarHost(snackbar) },
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
                if (!snap.online) {
                    Text(
                        snap.error ?: stringResource(R.string.no_connection),
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(8.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
                if (lists.isEmpty()) {
                    Text(stringResource(if (snap.online) R.string.loading else R.string.no_saved_lists), Modifier.padding(16.dp))
                    return@Column
                }
                ScrollableTabRow(selectedTabIndex = pager.currentPage.coerceAtMost(lists.lastIndex), edgePadding = 8.dp) {
                    lists.forEachIndexed { i, l ->
                        Tab(
                            selected = i == pager.currentPage,
                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(l.title)
                                    if (l.open > 0) {
                                        Spacer(Modifier.width(6.dp))
                                        Badge { Text("${l.open}") }
                                    }
                                }
                            },
                        )
                    }
                }
                HorizontalPager(pager, Modifier.weight(1f), key = { lists[it].id }) { page ->
                    ListPage(lists[page], snap.online, ::act)
                }
                current?.let { AddBar(it, snap.online, focusAdd && openList == null) { text -> act(it.id, "add", JSONObject().put("text", text)) } }
            }
        }
        LaunchedEffect(focusAdd) { if (focusAdd) { delay(500); focusAdd = false } }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ListPage(list: TodoList, online: Boolean, act: (String, String, JSONObject) -> Unit) {
        var menu by remember { mutableStateOf<Item?>(null) }
        if (list.items.isEmpty()) {
            Text(stringResource(R.string.nothing_to_do), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.outline)
        }
        LazyColumn(Modifier.fillMaxSize()) {
            items(list.items, key = { it.line }) { item ->
                when (item.kind) {
                    "task" -> {
                        val data = JSONObject().put("line", item.line).put("text", item.raw)
                        Row(
                            Modifier.fillMaxWidth()
                                .combinedClickable(
                                    enabled = online,
                                    onClick = { act(list.id, "toggle", data) },
                                    onLongClick = { menu = item },
                                )
                                .padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(item.done, onCheckedChange = { act(list.id, "toggle", data) }, enabled = online)
                            Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
                                Text(
                                    item.text,
                                    style = TextStyle(
                                        fontSize = 16.sp,
                                        textDecoration = if (item.done) TextDecoration.LineThrough else null,
                                    ),
                                    color = if (item.done) MaterialTheme.colorScheme.outline else Color.Unspecified,
                                )
                                item.startLine(LocalContext.current)?.let { line ->
                                    Text(
                                        line,
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.outline,
                                    )
                                }
                            }
                            if (item.dueText != null) {
                                val (bg, fg) = statusColors(item.status)
                                Text(
                                    item.dueText, color = fg, fontSize = 12.sp,
                                    modifier = Modifier.background(bg, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                    "heading" -> Text(
                        item.text, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                    )
                    else -> Text(
                        item.text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outline, fontSize = 14.sp,
                    )
                }
            }
        }
        menu?.let { item ->
            var text by remember(item) { mutableStateOf(item.raw) }
            val data = JSONObject().put("line", item.line).put("text", item.raw)
            AlertDialog(
                onDismissRequest = { menu = null },
                title = { Text(stringResource(R.string.task)) },
                text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth()) },
                confirmButton = {
                    TextButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            if (text.trim() != item.raw) act(list.id, "edit", JSONObject(data.toString()).put("new", text.trim()))
                            menu = null
                        },
                    ) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { act(list.id, "delete", data); menu = null }) {
                        Icon(Icons.Filled.Delete, null)
                        Text(stringResource(R.string.delete))
                    }
                },
            )
        }
    }

    @Composable
    private fun AddBar(list: TodoList, online: Boolean, focus: Boolean, add: (String) -> Unit) {
        val ctx = LocalContext.current
        var name by remember(list.id) { mutableStateOf("") }
        var start by remember(list.id) { mutableStateOf(LocalDate.now()) }
        var weeks by remember(list.id) { mutableStateOf("6") }
        val focusRequester = remember { FocusRequester() }
        LaunchedEffect(focus) { if (focus) runCatching { focusRequester.requestFocus() } }
        val dmy = DateTimeFormatter.ofPattern("dd.MM.yyyy")
        fun submit() {
            val n = name.trim().replace(Regex("\\s+"), " ")
            if (n.isEmpty()) return
            var text = n
            if (list.dated) {
                val w = weeks.toIntOrNull() ?: 0
                text += " @${start.format(dmy)}" + (if (w > 0) "+${w}w" else "")
                start = LocalDate.now(); weeks = "6"
            }
            add(text)
            name = ""
        }
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    name, { name = it }, Modifier.weight(1f).focusRequester(focusRequester),
                    placeholder = { Text(if (list.dated) stringResource(R.string.name) else stringResource(R.string.add_to, list.title)) },
                    singleLine = true, enabled = online,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                if (!list.dated) {
                    IconButton(onClick = { submit() }, enabled = online && name.isNotBlank()) { Icon(Icons.Filled.Add, stringResource(R.string.add)) }
                }
            }
            if (list.dated) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.start))
                    OutlinedButton(onClick = {
                        DatePickerDialog(ctx, { _, y, m, d -> start = LocalDate.of(y, m + 1, d) },
                            start.year, start.monthValue - 1, start.dayOfMonth).show()
                    }) { Text(start.format(dmy)) }
                    Text("+")
                    OutlinedTextField(
                        weeks, { v -> weeks = v.filter(Char::isDigit).take(3) }, Modifier.width(72.dp),
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text(stringResource(R.string.weeks_short))
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { submit() }, enabled = online && name.isNotBlank()) { Text(stringResource(R.string.add)) }
                }
            }
        }
    }
}

/** Server address screen (first start and the settings button), tests the address before saving. */
@Composable
fun SetupScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(Repo.url(ctx).ifEmpty { "http://" }) }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(24.dp).padding(top = 48.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.server_address), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.server_help), color = MaterialTheme.colorScheme.outline)
        OutlinedTextField(
            url, { url = it.trim() }, Modifier.fillMaxWidth(), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy && url.length > 8, onClick = {
                busy = true; msg = null
                scope.launch {
                    val u = url.trimEnd('/')
                    try {
                        val lists = Repo.parse(Repo.request("$u/api/lists"))
                        if (lists.isEmpty()) {
                            msg = ctx.getString(R.string.server_no_lists)
                        } else {
                            Repo.setUrl(ctx, u)
                            Repo.schedule(ctx)
                            Repo.refresh(ctx)
                            onDone()
                        }
                    } catch (e: java.io.IOException) {
                        msg = Repo.message(ctx, e)
                    }
                    busy = false
                }
            }) { Text(stringResource(if (busy) R.string.checking else R.string.save)) }
            if (Repo.url(ctx).isNotEmpty()) OutlinedButton(onClick = onDone) { Text(stringResource(R.string.cancel)) }
        }
        CoverOrder()
    }
}

/** Order of lists on the Flip cover-screen widget (only on phones with a cover screen). */
@Composable
fun CoverOrder() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { show = Repo.hasCoverScreen(ctx) }
    val snap by Repo.state.collectAsStateWithLifecycle()
    var order by remember(snap.lists) { mutableStateOf(Repo.coverOrder(ctx, snap.lists)) }
    if (!show || Repo.url(ctx).isEmpty() || order.size < 2) return
    fun move(i: Int, d: Int) {
        order = order.toMutableList().apply { add(i + d, removeAt(i)) }
        scope.launch { Repo.setCoverOrder(ctx, order.map { it.id }) }
    }
    Spacer(Modifier.padding(top = 12.dp))
    Text(stringResource(R.string.cover_order), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.cover_order_help),
        color = MaterialTheme.colorScheme.outline)
    order.forEachIndexed { i, l ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${i + 1}. ${l.title}", Modifier.weight(1f))
            IconButton(onClick = { move(i, -1) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.move_up)) }
            IconButton(onClick = { move(i, 1) }, enabled = i < order.lastIndex) {
                Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.move_down))
            }
        }
    }
}

@Composable
fun ListyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> darkColorScheme(primary = Color(0xFFFF8A50))
        else -> lightColorScheme(primary = Color(0xFFC8571B))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
