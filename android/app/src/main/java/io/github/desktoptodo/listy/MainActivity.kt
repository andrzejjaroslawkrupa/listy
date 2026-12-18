package io.github.desktoptodo.listy

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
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
                    if (Repo.url(this@MainActivity).isNotEmpty()) {
                        Repo.refresh(this@MainActivity)
                        Repo.refreshSecrets(this@MainActivity)
                    }
                    delay(3000)
                }
            }
        }
        setContent {
            ListyTheme {
                // no screenshots or picture in the recent apps while an encrypted note is open
                val secret = Secrets.open
                LaunchedEffect(secret != null) { protect(secret != null) }
                var setup by remember { mutableStateOf(Repo.url(this).isEmpty()) }
                if (setup) {
                    Surface(Modifier.fillMaxSize()) { SetupScreen(onDone = { setup = false }) }
                } else {
                    var editing by rememberSaveable { mutableStateOf<String?>(null) }  // note id, "" = a new note
                    var newSecret by rememberSaveable { mutableStateOf<String?>(null) }  // title of a new encrypted note
                    var newTitle by rememberSaveable { mutableStateOf("") }
                    if (secret?.editing == true) {
                        Surface(Modifier.fillMaxSize()) { SecretEditor(secret) { openId -> openId?.let { openList = it } } }
                    } else if (newSecret != null) {
                        Surface(Modifier.fillMaxSize()) {
                            NewPasswordPage(newSecret!!, onCancel = { newSecret = null }) { key ->
                                Secrets.open = OpenSecret(null, null, newSecret!!, "", key)  // opens the editor
                                newSecret = null
                            }
                        }
                    } else when (val id = editing) {
                        null -> Lists(onSettings = { setup = true }, onEdit = { editing = it }, onNewNote = { newTitle = it; editing = "" }, onNewSecret = { newSecret = it })
                        else -> Surface(Modifier.fillMaxSize()) {
                            NoteEditor(id.ifEmpty { null }, newTitle) { openId ->
                                openId?.let { openList = it }
                                editing = null
                            }
                        }
                    }
                }
            }
        }
    }

    private fun protect(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        // stays on once the app is left, as that is when Android takes the picture for the recent apps
        if (on) window.addFlags(flag) else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) window.clearFlags(flag)
    }

    override fun onStart() {
        super.onStart()
        protect(Secrets.open != null)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) Secrets.leave()  // not when the phone is only turned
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
    private fun Lists(onSettings: () -> Unit, onEdit: (String) -> Unit, onNewNote: (String) -> Unit, onNewSecret: (String) -> Unit) {
        var dialog by rememberSaveable { mutableStateOf<String?>(null) }  // id of the list being changed, "" = new
        val snap by Repo.state.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val secrets by Repo.secrets.collectAsStateWithLifecycle()
        val lists = snap.lists + secrets
        val pager = rememberPagerState { lists.size }
        val current = lists.getOrNull(pager.currentPage)

        LaunchedEffect(openList, lists.size) {
            val i = lists.indexOfFirst { it.id == openList }
            if (i >= 0) {
                pager.scrollToPage(i)
                openList = null
            }
        }
        // an encrypted note is locked again when another tab is opened or it was changed elsewhere
        LaunchedEffect(current?.id, current?.rev, openList) {
            delay(300)  // let a switch to the note's own tab finish first (restarts when one of the keys changes)
            val s = Secrets.open
            if (s != null && !s.editing && openList == null && (s.id != current?.id || s.rev != current?.rev)) Secrets.open = null
        }
        LaunchedEffect(snap.error) { snap.error?.takeIf { snap.online }?.let { snackbar.showSnackbar(it) } }

        fun act(list: String, action: String, data: JSONObject = JSONObject()) =
            scope.launch { Repo.act(this@MainActivity, list, action, data) }
        // several changes one after the other (each one is checked against the file as the one before left it)
        fun actAll(list: String, steps: List<Pair<String, JSONObject>>) =
            scope.launch { for ((action, data) in steps) Repo.act(this@MainActivity, list, action, data) }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        if (current?.anyDone == true && snap.online) {
                            TextButton(onClick = { act(current.id, "clear") }) { Text(stringResource(R.string.clear_done)) }
                        }
                        val open = Secrets.open?.takeIf { it.id == current?.id }
                        if (open != null) {
                            IconButton(onClick = { Secrets.open = null }) { Icon(Icons.Filled.Lock, stringResource(R.string.lock)) }
                        }
                        if (current != null && (current.secret == null || open != null)) {
                            IconButton(onClick = {
                                if (open != null) open.editing = true else if (current.isNote) onEdit(current.id) else dialog = current.id
                            }, enabled = snap.online) {
                                Icon(Icons.Filled.Edit, stringResource(R.string.edit))
                            }
                        }
                        IconButton(onClick = { dialog = "" }, enabled = snap.online) {
                            Icon(painterResource(R.drawable.ic_note_add), stringResource(R.string.new_item))
                        }
                        IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.settings)) }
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
                    Text(stringResource(if (snap.online) R.string.no_lists_yet else R.string.no_saved_lists), Modifier.padding(16.dp))
                    return@Column
                }
                ScrollableTabRow(selectedTabIndex = pager.currentPage.coerceAtMost(lists.lastIndex), edgePadding = 8.dp) {
                    lists.forEachIndexed { i, l ->
                        Tab(
                            selected = i == pager.currentPage,
                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (l.secret != null) Icon(Icons.Filled.Lock, stringResource(R.string.type_secret), Modifier.padding(end = 4.dp).size(14.dp))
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
                // the pager already knows the new page count while it still has the previous `lists`, hence getOrNull
                HorizontalPager(pager, Modifier.weight(1f), key = { lists.getOrNull(it)?.id ?: "page $it" }) { page ->
                    val l = lists.getOrNull(page) ?: return@HorizontalPager
                    if (l.secret != null) SecretPage(l) else if (l.note != null) NotePage(l) else ListPage(l, snap.online, ::act, ::actAll)
                }
                current?.takeIf { !it.isNote }?.let { AddBar(it, snap.online, focusAdd && openList == null) { text, section ->
                    act(it.id, "add", JSONObject().put("text", text).put("section", section.ref()))
                }  }
            }
        }
        dialog?.let { id ->
            ListDialog(snap.lists.firstOrNull { it.id == id }, onNewNote, onNewSecret) { openId ->
                openId?.let { openList = it }
                dialog = null
            }
        }
        LaunchedEffect(focusAdd) { if (focusAdd) { delay(500); focusAdd = false } }
    }

    @Composable
    private fun NotePage(note: TodoList) {
        SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(
                note.note.orEmpty().ifEmpty { stringResource(R.string.empty_note) },
                Modifier.fillMaxWidth().padding(16.dp),
                color = if (note.note.isNullOrEmpty()) MaterialTheme.colorScheme.outline else Color.Unspecified,
            )
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ListPage(
        list: TodoList, online: Boolean, act: (String, String, JSONObject) -> Unit,
        actAll: (String, List<Pair<String, JSONObject>>) -> Unit,
    ) {
        var menu by remember { mutableStateOf<Item?>(null) }
        var headingMenu by remember { mutableStateOf<Item?>(null) }
        var newSection by remember { mutableStateOf(false) }
        val sections = list.sections()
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
                        item.text,
                        Modifier.fillMaxWidth()
                            .combinedClickable(enabled = online, onClick = {}, onLongClick = { headingMenu = item })
                            .padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
                        color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                    )
                    else -> Text(
                        item.text, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outline, fontSize = 14.sp,
                    )
                }
            }
            item(key = "new section") {
                TextButton(onClick = { newSection = true }, enabled = online, modifier = Modifier.padding(start = 4.dp, top = 4.dp)) {
                    Icon(Icons.Filled.Add, null)
                    Text(stringResource(R.string.new_section))
                }
            }
        }
        headingMenu?.let { item ->
            var text by remember(item) { mutableStateOf(item.text) }
            val data = JSONObject().put("line", item.line).put("text", item.text)
            AlertDialog(
                onDismissRequest = { headingMenu = null },
                title = { Text(stringResource(R.string.section)) },
                text = {
                    Column {
                        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true)
                        Text(stringResource(R.string.section_delete_help), Modifier.padding(top = 8.dp),
                            fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                    }
                },
                confirmButton = {
                    TextButton(enabled = text.isNotBlank(), onClick = {
                        if (text.trim() != item.text) act(list.id, "section-rename", JSONObject(data.toString()).put("new", text.trim()))
                        headingMenu = null
                    }) { Text(stringResource(R.string.save)) }
                },
                dismissButton = {
                    TextButton(onClick = { act(list.id, "section-delete", data); headingMenu = null }) {
                        Icon(Icons.Filled.Delete, null)
                        Text(stringResource(R.string.delete))
                    }
                },
            )
        }
        if (newSection) {
            var text by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { newSection = false },
                title = { Text(stringResource(R.string.new_section)) },
                text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(stringResource(R.string.note_title)) }) },
                confirmButton = {
                    TextButton(enabled = text.isNotBlank(), onClick = {
                        act(list.id, "section", JSONObject().put("text", text.trim()))
                        newSection = false
                    }) { Text(stringResource(R.string.create)) }
                },
                dismissButton = { TextButton(onClick = { newSection = false }) { Text(stringResource(R.string.cancel)) } },
            )
        }
        menu?.let { item ->
            var text by remember(item) { mutableStateOf(item.raw) }
            val from = list.sectionOf(item)
            var to by remember(item) { mutableStateOf(from) }
            val data = JSONObject().put("line", item.line).put("text", item.raw)
            AlertDialog(
                onDismissRequest = { menu = null },
                title = { Text(stringResource(R.string.task)) },
                text = {
                    Column {
                        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth())
                        if (sections.size > 1) {
                            Text(stringResource(R.string.section), Modifier.padding(top = 12.dp, bottom = 2.dp),
                                fontSize = 13.sp, color = MaterialTheme.colorScheme.outline)
                            SectionChips(sections, to, wrap = true) { to = it }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = text.isNotBlank(),
                        onClick = {
                            val new = text.trim()
                            val steps = mutableListOf<Pair<String, JSONObject>>()
                            if (new != item.raw) steps += "edit" to JSONObject(data.toString()).put("new", new)
                            if (to != from) {
                                steps += "move" to JSONObject().put("line", item.line).put("text", new).put("section", to.ref())
                            }
                            actAll(list.id, steps)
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

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun AddBar(list: TodoList, online: Boolean, focus: Boolean, add: (String, Section) -> Unit) {
        val ctx = LocalContext.current
        var name by remember(list.id) { mutableStateOf("") }
        var sectionText by remember(list.id) { mutableStateOf<String?>(null) }  // null: the part above the first heading
        val sections = list.sections()
        val section = sections.drop(1).firstOrNull { it.text == sectionText } ?: sections[0]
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
            add(text, section)
            name = ""
        }
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            if (sections.size > 1) {
                SectionChips(sections, section, Modifier.padding(bottom = 4.dp)) { sectionText = if (it.line >= 0) it.text else null }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    name, { name = it }, Modifier.weight(1f).focusRequester(focusRequester),
                    placeholder = { Text(if (list.dated) stringResource(R.string.name) else stringResource(R.string.add_to, section.text)) },
                    singleLine = true, enabled = online,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                IconButton(onClick = { submit() }, enabled = online && name.isNotBlank()) { Icon(Icons.Filled.Add, stringResource(R.string.add)) }
            }
            if (list.dated) {
                // wraps, so that nothing is squeezed on a narrow screen or with large text
                FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.align(Alignment.CenterVertically)) {
                        Text(stringResource(R.string.start))
                        OutlinedButton(onClick = {
                            DatePickerDialog(ctx, { _, y, m, d -> start = LocalDate.of(y, m + 1, d) },
                                start.year, start.monthValue - 1, start.dayOfMonth).show()
                        }) { Text(start.format(dmy), maxLines = 1) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.align(Alignment.CenterVertically)) {
                        Text("+")
                        OutlinedTextField(
                            weeks, { v -> weeks = v.filter(Char::isDigit).take(3) }, Modifier.width(72.dp),
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                        Text(stringResource(R.string.weeks_short), maxLines = 1)
                    }
                }
            }
        }
    }
}

/** A part of a list: the part above the first heading (line -1, shown with the list's title), or a heading and what follows. */
data class Section(val line: Int, val text: String) {
    fun ref(): Any = if (line < 0) JSONObject.NULL else JSONObject().put("line", line).put("text", text)
}

fun TodoList.sections() = listOf(Section(-1, title)) + items.filter { it.kind == "heading" }.map { Section(it.line, it.text) }

/** Headings split the items into blocks that sorting by date never mixes, so the last heading above is the item's. */
fun TodoList.sectionOf(item: Item): Section {
    var s = Section(-1, title)
    for (i in items) {
        if (i.line == item.line) break
        if (i.kind == "heading") s = Section(i.line, i.text)
    }
    return s
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SectionChips(
    sections: List<Section>, selected: Section, modifier: Modifier = Modifier, wrap: Boolean = false, onSelect: (Section) -> Unit,
) {
    val chips: @Composable () -> Unit = {
        for (s in sections) {
            FilterChip(selected = s == selected, onClick = { onSelect(s) }, label = { Text(s.text, maxLines = 1) })
        }
    }
    // in a dialog all of them are visible; above the add box one scrolling row keeps the list tall
    if (wrap) FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
    else Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
}

/** New list or note ([list] == null: asks which), or a list's title and whether its items have dates. */
@Composable
fun ListDialog(list: TodoList?, onNewNote: (String) -> Unit, onNewSecret: (String) -> Unit, onDone: (openId: String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var type by rememberSaveable { mutableStateOf("list") }
    var title by rememberSaveable { mutableStateOf(list?.title.orEmpty()) }
    var dated by rememberSaveable { mutableStateOf(list?.dated == true) }
    var delete by rememberSaveable { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun run(openAfter: String?, call: suspend () -> ItemResult) {
        busy = true; msg = null
        scope.launch {
            val r = call()
            busy = false
            if (r.ok) onDone(r.id ?: openAfter) else msg = r.error ?: ctx.getString(R.string.note_conflict)
        }
    }
    if (delete && list != null) {
        AlertDialog(
            onDismissRequest = { delete = false },
            text = { Text(msg ?: stringResource(R.string.delete_item, list.title)) },
            confirmButton = {
                TextButton(enabled = !busy, onClick = { run(null) { Repo.remove(ctx, list.id) } }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { delete = false }) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone(null) },
        title = { Text(stringResource(if (list == null) R.string.new_item else R.string.edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (list == null) {
                    for ((t, label) in listOf("list" to R.string.type_list, "dated" to R.string.type_dated, "note" to R.string.note, "secret" to R.string.type_secret)) {
                        Row(
                            Modifier.fillMaxWidth().selectable(type == t, role = Role.RadioButton) { type = t }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(type == t, onClick = null)
                            Text(stringResource(label), Modifier.padding(start = 12.dp))
                        }
                    }
                }
                OutlinedTextField(
                    title, { title = it }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                    placeholder = { Text(stringResource(R.string.note_title)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (list != null) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp)
                            .toggleable(dated, role = Role.Checkbox, onValueChange = { dated = it }).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(dated, onCheckedChange = null)
                        Text(stringResource(R.string.with_dates), Modifier.padding(start = 12.dp))
                    }
                }
                msg?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && title.isNotBlank(), onClick = {
                when {
                    list != null -> run(list.id) { Repo.renameList(ctx, list.id, title.trim(), dated) }
                    type == "note" -> { onDone(null); onNewNote(title.trim()) }  // its text comes next, in the editor
                    type == "secret" -> { onDone(null); onNewSecret(title.trim()) }  // first its password
                    else -> run(null) { Repo.newList(ctx, title.trim(), type == "dated") }
                }
            }) { Text(stringResource(if (list == null) R.string.create else R.string.save)) }
        },
        dismissButton = {
            Row {
                if (list != null) TextButton(enabled = !busy, onClick = { delete = true }) { Text(stringResource(R.string.delete)) }
                TextButton(enabled = !busy, onClick = { onDone(null) }) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

/**
 * Edits note [id] (null = new, called [newTitle]). What you type stays here until it is saved: the background refresh doesn't touch it,
 * a failed save keeps it, and if the note was changed elsewhere meanwhile, the first save only says so.
 */
@Composable
fun NoteEditor(id: String?, newTitle: String = "", onDone: (openId: String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val note = remember { Repo.cached(ctx).lists.firstOrNull { it.id == id } }
    val oldTitle = rememberSaveable { note?.title ?: newTitle }
    val oldText = rememberSaveable { note?.note.orEmpty() }
    var title by rememberSaveable { mutableStateOf(oldTitle) }
    var text by rememberSaveable { mutableStateOf(oldText) }
    var rev by rememberSaveable { mutableStateOf(note?.rev) }
    var msg by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }  // "cancel" / "delete": waiting for a yes

    fun run(openAfter: String? = id, call: suspend () -> ItemResult) {
        busy = true; msg = null
        scope.launch {
            val r = call()
            busy = false
            if (r.ok) return@launch onDone(r.id ?: openAfter)
            if (r.conflict) rev = Repo.cached(ctx).lists.firstOrNull { it.id == id }?.rev  // next save replaces it
            msg = if (r.conflict) ctx.getString(R.string.note_conflict) else r.error
        }
    }
    fun cancel() { if (title != oldTitle || text != oldText) ask = "cancel" else onDone(id) }
    BackHandler { if (!busy) cancel() }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = ::cancel, enabled = !busy) { Text(stringResource(R.string.cancel)) }
            Spacer(Modifier.weight(1f))
            if (id != null) {
                IconButton(onClick = { ask = "delete" }, enabled = !busy) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
            }
            Button(onClick = { run { Repo.saveNote(ctx, id, title.trim(), text, rev) } }, enabled = !busy && title.isNotBlank()) {
                Text(stringResource(R.string.save))
            }
        }
        msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedTextField(
            title, { title = it }, Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text(stringResource(R.string.note_title)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
        )
        OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().weight(1f),
            placeholder = { Text(stringResource(R.string.note_text)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )
    }
    ask?.let { what ->
        AlertDialog(
            onDismissRequest = { ask = null },
            text = { Text(if (what == "delete") stringResource(R.string.delete_item, oldTitle) else stringResource(R.string.discard_changes)) },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    if (what == "delete") run(openAfter = null) { Repo.remove(ctx, id!!, rev) } else onDone(id)
                }) { Text(stringResource(if (what == "delete") R.string.delete else R.string.discard)) }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(stringResource(R.string.keep_editing)) } },
        )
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
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).padding(top = 48.dp), 
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                        if (!Repo.request("$u/api/lists").trimStart().startsWith("[")) {
                            msg = ctx.getString(R.string.not_listy)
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
        CoverSettings()
    }
}

/** Which lists the Flip cover-screen widget shows and in what order (only on phones with a cover screen). */
@Composable
fun CoverSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { show = Repo.hasCoverScreen(ctx) }
    val snap by Repo.state.collectAsStateWithLifecycle()
    var order by remember(snap.lists) { mutableStateOf(Repo.coverOrder(ctx, snap.lists)) }
    var hidden by remember { mutableStateOf(Repo.coverHidden(ctx)) }
    if (!show || Repo.url(ctx).isEmpty() || order.size < 2) return
    fun save() { scope.launch { Repo.setCover(ctx, order.map { it.id }, hidden) } }
    fun move(i: Int, d: Int) {
        order = order.toMutableList().apply { add(i + d, removeAt(i)) }
        save()
    }
    val shown = order.count { it.id !in hidden }
    Spacer(Modifier.padding(top = 12.dp))
    Text(stringResource(R.string.cover_settings), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.cover_settings_help),
        color = MaterialTheme.colorScheme.outline)
    order.forEachIndexed { i, l ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            val on = l.id !in hidden
            // at least one stays ticked
            val toggle = { hidden = if (on) hidden + l.id else hidden - l.id; save() }
            Row(
                Modifier.weight(1f).toggleable(on, enabled = !on || shown > 1, role = Role.Checkbox, onValueChange = { toggle() }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(on, onCheckedChange = null, Modifier.padding(12.dp), enabled = !on || shown > 1)
                Text(l.title, color = if (on) Color.Unspecified else MaterialTheme.colorScheme.outline)
            }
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
