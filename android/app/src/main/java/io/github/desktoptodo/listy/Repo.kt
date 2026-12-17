package io.github.desktoptodo.listy

import android.content.Context
import android.os.SystemClock
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.desktoptodo.listy.widget.CoverWidget
import io.github.desktoptodo.listy.widget.CoverWidgetReceiver
import io.github.desktoptodo.listy.widget.ListWidget
import io.github.desktoptodo.listy.widget.ListWidgetReceiver
import io.github.desktoptodo.listy.widget.Render
import io.github.desktoptodo.listy.widget.ListWidget.Companion.REV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

data class Item(
    val line: Int,
    val kind: String,          // task / heading / text
    val done: Boolean,
    val text: String,          // without the date
    val raw: String,           // exactly as in the file (needed by toggle/delete/edit)
    val dueText: String?,      // next-step date, dd.MM.yyyy
    val status: String?,       // future / green / yellow / red
    val startText: String?,    // older servers: start date and Polish wording, used only if start is missing
    val span: String?,         // "6 tyg."
    val start: String? = null, // start date, yyyy-MM-dd (dated items with an offset)
    val spanN: Int = 0,        // offset: spanN weeks (spanUnit "w") or days ("d")
    val spanUnit: String? = null,
) {
    /** "start 10.10.2026 · +6 weeks", in the app's language. */
    fun startLine(c: Context): String? = when {
        start != null -> c.getString(R.string.start_line, start.split("-").reversed().joinToString("."), spanText(c))
        startText != null -> "start $startText · +$span"
        else -> null
    }

    private fun spanText(c: Context) =
        c.resources.getQuantityString(if (spanUnit == "w") R.plurals.weeks else R.plurals.days, spanN, spanN)
}

data class TodoList(val id: String, val title: String, val dated: Boolean, val items: List<Item>,
    val note: String? = null,  // plain text note: its text (lists: null)
    val rev: String? = null,   // note's revision, sent back when saving
    val secret: String? = null,  // encrypted note: its encrypted text, see SecretKey
) {
    val isNote get() = note != null || secret != null
    val open get() = items.count { it.kind == "task" && !it.done }
    val anyDone get() = items.any { it.done }
}

data class Snapshot(val lists: List<TodoList>, val online: Boolean, val error: String? = null)

/** Result of creating, changing or deleting a whole list or note: ok, changed elsewhere (conflict), or an error message. */
data class ItemResult(val ok: Boolean, val conflict: Boolean = false, val error: String? = null, val id: String? = null)

class HttpError(val code: Int, msg: String) : IOException(msg)

/** Talks to listy-web (`/api/lists`, `/api/<list>/<action>`), caches the last answer for offline use and widgets. */
object Repo {
    private const val PREFS = "listy"
    private val mutex = Mutex()
    private val _state = MutableStateFlow(Snapshot(emptyList(), online = true))
    val state: StateFlow<Snapshot> = _state
    private var loaded = false
    @Volatile private var lastWidgetRefresh = 0L
    private val _secrets = MutableStateFlow(emptyList<TodoList>())
    /** Encrypted notes. Kept apart from [state] on purpose: widgets and their settings only know what is in there. */
    val secrets: StateFlow<List<TodoList>> = _secrets

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun url(c: Context): String = prefs(c).getString("url", "") ?: ""
    fun setUrl(c: Context, url: String) {
        prefs(c).edit().putString("url", url.trim().trimEnd('/')).remove("cache").remove("secrets").apply()
        _state.value = Snapshot(emptyList(), online = true)
        _secrets.value = emptyList()
    }

    /** Last known lists (from memory or the on-disk cache). */
    fun cached(c: Context): Snapshot {
        if (!loaded) {
            val p = prefs(c)
            _state.value = Snapshot(parse(p.getString("cache", "[]") ?: "[]"), p.getBoolean("online", true))
            _secrets.value = parseSecrets(p.getString("secrets", "[]") ?: "[]")
            loaded = true
        }
        return _state.value
    }

    suspend fun refresh(c: Context): Snapshot {
        cached(c)
        return try {
            store(c, request(url(c) + "/api/lists"), online = true)
        } catch (e: IOException) {
            store(c, null, online = false, error = message(c, e))
        }
    }

    /**
     * The phone redrew the widgets (app update, reboot, launcher reload) from the cached lists, which may be old
     * and may still say "offline": ask the server right away instead of waiting for the next [SyncWorker].
     * A failure changes nothing (right after a reboot the network may not be up yet); the periodic sync follows.
     */
    suspend fun refreshForWidgets(c: Context) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastWidgetRefresh < 30_000) return  // one launcher reload sends several updates
        lastWidgetRefresh = now
        cached(c)
        try {
            store(c, request(url(c) + "/api/lists"), online = true)
        } catch (e: IOException) {
            // keep what is shown
        }
    }

    /** Only needed while the app is open. Offline, or with a server that doesn't know them, the last known ones stay. */
    suspend fun refreshSecrets(c: Context) {
        cached(c)
        val json = try {
            request(url(c) + "/api/secrets")
        } catch (e: IOException) {
            return
        }
        val p = prefs(c)
        if (json != p.getString("secrets", "[]")) p.edit().putString("secrets", json).apply()
        _secrets.value = parseSecrets(json)
    }

    /** [blob]: the text, already encrypted. */
    suspend fun saveSecret(c: Context, id: String?, title: String, blob: String, rev: String?): ItemResult {
        val data = JSONObject().put("title", title).put("text", blob)
        return if (id == null) item(c, "new", data.put("type", "secret")) else item(c, "$id/save", data.put("rev", rev))
    }

    /** Sends an action; the server answers with all lists (also on 409 = the file changed meanwhile). */
    suspend fun act(c: Context, list: String, action: String, data: JSONObject = JSONObject()): Snapshot {
        cached(c)
        return try {
            val body = request(url(c) + "/api/$list/$action", data.toString())
            store(c, JSONObject(body).getJSONArray("lists").toString(), online = true)
        } catch (e: HttpError) {
            // 409: list changed under us, 400: bad input; either way show the fresh lists
            val s = refresh(c)
            if (e.code == 409) s else s.copy(error = message(c, e)).also { _state.value = it }
        } catch (e: IOException) {
            store(c, null, online = false, error = message(c, e))
        }
    }

    /** Creates (id == null) or overwrites a note. Refused as a conflict if the note no longer is at [rev]. */
    suspend fun saveNote(c: Context, id: String?, title: String, text: String, rev: String?): ItemResult {
        val data = JSONObject().put("title", title).put("text", text)
        return if (id == null) item(c, "new", data.put("type", "note")) else item(c, "$id/save", data.put("rev", rev))
    }

    suspend fun newList(c: Context, title: String, dated: Boolean): ItemResult =
        item(c, "new", JSONObject().put("type", if (dated) "dated" else "list").put("title", title))

    /** The list's id stays the same, so widgets keep showing it. */
    suspend fun renameList(c: Context, id: String, title: String, dated: Boolean): ItemResult =
        item(c, "$id/rename", JSONObject().put("title", title).put("dated", dated))

    /** Deletes a whole list or note (the server keeps it in its .trash folder). */
    suspend fun remove(c: Context, id: String, rev: String? = null): ItemResult =
        item(c, "$id/remove", JSONObject().put("rev", rev))

    private suspend fun item(c: Context, path: String, data: JSONObject): ItemResult {
        cached(c)
        return try {
            val body = JSONObject(request(url(c) + "/api/" + path, data.toString()))
            store(c, body.getJSONArray("lists").toString(), online = true)
            refreshSecrets(c)
            ItemResult(true, id = body.optString("id").ifEmpty { null })
        } catch (e: HttpError) {
            refresh(c)
            refreshSecrets(c)
            when {
                e.code == 409 -> ItemResult(false, conflict = true)
                path == "new" && (e.code == 404 || e.code == 400 && data.optString("type") == "secret") -> ItemResult(false, error = c.getString(R.string.server_old))
                else -> ItemResult(false, error = message(c, e))
            }
        } catch (e: IOException) {
            ItemResult(false, error = message(c, e))
        }
    }

    fun message(c: Context, e: IOException): String = when {
        e is HttpError && e.code == 403 -> c.getString(R.string.error_403)
        e is HttpError -> c.getString(R.string.error_http, e.code)
        else -> c.getString(R.string.no_connection)
    }

    private suspend fun store(c: Context, json: String?, online: Boolean, error: String? = null): Snapshot {
        val (snap, changed) = mutex.withLock {
            val p = prefs(c)
            val old = p.getString("cache", "[]")
            val wasOnline = p.getBoolean("online", true)
            val lists = if (json != null) parse(json) else _state.value.lists
            val changed = (json != null && json != old) || wasOnline != online
            if (changed) p.edit().apply { if (json != null) putString("cache", json) }.putBoolean("online", online).apply()
            Snapshot(lists, online, error).also { _state.value = it } to changed
        }
        if (changed) updateWidgets(c)
        return snap
    }

    suspend fun updateWidgets(c: Context) {
        for ((widget, receiver) in listOf(ListWidget() to ListWidgetReceiver::class.java, CoverWidget() to CoverWidgetReceiver::class.java)) {
            for (id in Render.placed(c, receiver)) {
                updateAppWidgetState(c, id) { it[REV] = (it[REV] ?: 0) + 1 }
                Render.one(c, widget, id)
            }
        }
    }

    /** GET (body == null) or POST with the headers listy-web requires. */
    suspend fun request(url: String, body: String? = null): String = withContext(Dispatchers.IO) {
        if (!url.startsWith("http")) throw IOException("no url")
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 8000
            conn.useCaches = false
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("X-Todo", "1")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpError(code, "HTTP $code")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseSecrets(json: String): List<TodoList> = try {
        val arr = JSONArray(json)
        List(arr.length()) { i ->
            val l = arr.getJSONObject(i)
            TodoList(l.getString("id"), l.getString("title"), false, emptyList(), rev = l.getString("rev"), secret = l.getString("text"))
        }
    } catch (e: org.json.JSONException) {
        emptyList()
    }

    fun parse(json: String): List<TodoList> = try {
        val arr = JSONArray(json)
        List(arr.length()) { i ->
            val l = arr.getJSONObject(i)
            val items = l.getJSONArray("items")
            TodoList(
                id = l.getString("id"),
                title = l.optString("title", l.getString("id")),
                dated = l.optBoolean("dated"),
                note = if (l.optString("type") == "note") l.optString("text") else null,
                rev = l.optString("rev").ifEmpty { null },
                items = List(items.length()) { j ->
                    val it = items.getJSONObject(j)
                    Item(
                        line = it.getInt("line"),
                        kind = it.getString("kind"),
                        done = it.optBoolean("done"),
                        text = it.optString("text"),
                        raw = it.optString("raw", it.optString("text")),
                        dueText = it.optString("dueText").ifEmpty { null },
                        status = it.optString("status").ifEmpty { null },
                        startText = it.optString("startText").ifEmpty { null },
                        span = it.optString("span").ifEmpty { null },
                        start = it.optString("start").ifEmpty { null },
                        spanN = it.optInt("spanN"),
                        spanUnit = it.optString("spanUnit").ifEmpty { null },
                    )
                },
            )
        }
    } catch (e: org.json.JSONException) {
        emptyList()
    }

    /** Background refresh for the widgets (Android allows every 15 min at most). */
    fun schedule(c: Context) {
        val req = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(c).enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Flip cover-screen widget: the order its title tap cycles through (first = shown first). */
    fun coverOrder(c: Context, lists: List<TodoList> = cached(c).lists): List<TodoList> {
        val saved = (prefs(c).getString("coverOrder", "") ?: "").split(",").filter { it.isNotEmpty() }
        return lists.sortedBy { l -> saved.indexOf(l.id).let { if (it < 0) Int.MAX_VALUE else it } }  // new lists last
    }

    /** Lists unticked for the cover screen. Stored as "hidden" so that new lists show up until unticked. */
    fun coverHidden(c: Context): Set<String> =
        (prefs(c).getString("coverHidden", "") ?: "").split(",").filter { it.isNotEmpty() }.toSet()

    /** What the cover-screen widget cycles through: the ticked lists in their order (all, if no ticked one is left). */
    fun coverLists(c: Context, lists: List<TodoList> = cached(c).lists): List<TodoList> {
        val hidden = coverHidden(c)
        val order = coverOrder(c, lists)
        return order.filter { it.id !in hidden }.ifEmpty { order }
    }

    suspend fun setCover(c: Context, ids: List<String>, hidden: Set<String>) {
        prefs(c).edit().putString("coverOrder", ids.joinToString(","))
            .putString("coverHidden", hidden.joinToString(",")).apply()
        for (id in Render.placed(c, CoverWidgetReceiver::class.java)) {  // start again from the (new) first list
            updateAppWidgetState(c, id) { it.remove(ListWidget.LIST) }
        }
        updateWidgets(c)
    }

    /** Galaxy Z Flip (SM-F7xx) or a cover widget already placed: only then are the cover screen settings shown. */
    fun hasCoverScreen(c: Context): Boolean =
        android.os.Build.MANUFACTURER.equals("samsung", true) && android.os.Build.MODEL.uppercase().startsWith("SM-F7") ||
            Render.placed(c, CoverWidgetReceiver::class.java).isNotEmpty()

    fun unschedule(c: Context) = WorkManager.getInstance(c).cancelUniqueWork("sync")
}

class SyncWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        Repo.refresh(applicationContext)
        // redraw even when nothing changed: heals a widget the launcher lost (shown as a spinner)
        Repo.updateWidgets(applicationContext)
        return Result.success()
    }
}
