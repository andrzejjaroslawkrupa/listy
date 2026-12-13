package io.github.desktoptodo.listy

import android.util.Base64
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypted notes. The password and the readable text never leave the phone and are never written to storage:
 * the server only gets `listy-secret-1.<iterations>.<salt>.<iv>.<ciphertext>` (base64url), where the key is
 * PBKDF2-HMAC-SHA256(password in UTF-8 NFC, salt) and the cipher AES-256-GCM, with everything before the iv
 * as additional authenticated data.
 */
class SecretKey private constructor(private val key: ByteArray, private val prefix: String) {
    fun encrypt(text: String): String {
        val iv = random(12)
        return "$prefix.${b64(iv)}.${b64(cipher(Cipher.ENCRYPT_MODE, iv).doFinal(text.toByteArray()))}"
    }

    /** null = wrong password (or a damaged note). */
    fun decrypt(blob: String): String? {
        val p = blob.split(".")
        if (p.size != 5 || p.take(3).joinToString(".") != prefix) return null
        return try {
            String(cipher(Cipher.DECRYPT_MODE, unb64(p[3])).doFinal(unb64(p[4])))
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun cipher(mode: Int, iv: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(prefix.toByteArray())
    }

    /** Is this the same password? (to unlock a note that is still being written) */
    suspend fun matches(password: String) = of(password, prefix)?.let { MessageDigest.isEqual(it.key, key) } == true

    companion object {
        private const val VERSION = "listy-secret-1"
        private const val ITERATIONS = 600_000

        private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
        private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        private fun unb64(s: String) = Base64.decode(s, Base64.URL_SAFE)

        suspend fun new(password: String) = of(password, "$VERSION.$ITERATIONS.${b64(random(16))}")!!

        /** The key for an existing note; null if this version of the app can't read it. Slow on purpose. */
        suspend fun of(password: String, blob: String): SecretKey? = withContext(Dispatchers.Default) {
            val p = blob.split(".")
            val rounds = p.getOrNull(1)?.toIntOrNull()
            if (p.size < 3 || p[0] != VERSION || rounds == null || rounds !in 1..10_000_000) return@withContext null
            val spec = PBEKeySpec(Normalizer.normalize(password, Normalizer.Form.NFC).toCharArray(), unb64(p[2]), rounds, 256)
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            spec.clearPassword()
            SecretKey(key, p.take(3).joinToString("."))
        }
    }
}

/** The one encrypted note that is open now ([id] == null: new, not saved yet). Lives in memory only. */
class OpenSecret(val id: String?, rev: String?, title: String, text: String, key: SecretKey) {
    var key by mutableStateOf(key)
    var rev by mutableStateOf(rev)
    var savedTitle by mutableStateOf(title)
    var savedText by mutableStateOf(text)
    var title by mutableStateOf(title)   // title and text as being edited
    var text by mutableStateOf(text)
    var editing by mutableStateOf(id == null)
    var locked by mutableStateOf(false)  // left while editing: nothing typed is lost, but the password is needed again
    val changed get() = title != savedTitle || text != savedText
}

object Secrets {
    var open by mutableStateOf<OpenSecret?>(null)

    /** The app was left (other app, screen off, phone folded). */
    fun leave() {
        val s = open ?: return
        if (s.editing) s.locked = true else open = null
    }
}

/** Asks the keyboard not to learn from what is typed inside. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PrivateTyping(content: @Composable () -> Unit) {
    InterceptPlatformTextInput(
        interceptor = { request, next ->
            next.startInputMethod(PlatformTextInputMethodRequest { info ->
                request.createInputConnection(info).also {
                    info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                }
            })
        },
        content = content,
    )
}

@Composable
fun PasswordField(value: String, label: Int, modifier: Modifier = Modifier, onDone: (() -> Unit)? = null, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(label)) },
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = if (onDone != null) ImeAction.Done else ImeAction.Next),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
    )
}

/** Password box. [unlock] returns an error message, or null when it worked. [extra]: more buttons. */
@Composable
private fun Unlock(title: String, unlock: suspend (String) -> Int?, extra: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun go() {
        if (busy || password.isEmpty()) return
        busy = true; error = null
        scope.launch {
            error = unlock(password)
            password = ""
            busy = false
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Lock, null)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        PasswordField(password, R.string.password, onDone = ::go) { password = it }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = ::go, enabled = !busy && password.isNotEmpty()) {
                Text(stringResource(if (busy) R.string.checking else R.string.unlock))
            }
            Spacer(Modifier.weight(1f))
            extra()
        }
    }
}

/** An encrypted note's tab: the password box, or its text while it is unlocked. */
@Composable
fun SecretPage(note: TodoList) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val blob = note.secret ?: return
    val open = Secrets.open?.takeIf { it.id == note.id && !it.editing }
    if (open != null) {
        SelectionContainer(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Text(open.savedText.ifEmpty { stringResource(R.string.empty_note) }, Modifier.fillMaxWidth().padding(16.dp))
        }
        return
    }
    var delete by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Unlock(note.title, unlock = { password ->
        val key = SecretKey.of(password, blob)
        val text = key?.decrypt(blob)
        if (key == null) R.string.secret_unsupported
        else if (text == null) R.string.wrong_password
        else {
            Secrets.open = OpenSecret(note.id, note.rev, note.title, text, key)
            null
        }
    }) {
        // also without the password: the only way to get rid of a note whose password is forgotten
        IconButton(onClick = { delete = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
    }
    if (delete) {
        AlertDialog(
            onDismissRequest = { delete = false },
            text = { Text(error ?: stringResource(R.string.delete_item, note.title)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        val r = Repo.remove(ctx, note.id, note.rev)
                        if (r.ok) delete = false else error = r.error ?: ctx.getString(R.string.note_conflict)
                    }
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { delete = false; error = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Like [NoteEditor], but keeps everything in [s], i.e. in memory, instead of Android's saved state (which is written to storage). */
@Composable
fun SecretEditor(s: OpenSecret, onDone: (openId: String?) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf<String?>(null) }  // "cancel" / "delete" / "password"

    fun close() {
        s.title = s.savedTitle; s.text = s.savedText
        if (s.id == null || s.locked) Secrets.open = null else s.editing = false
        onDone(s.id)
    }
    fun cancel() { if (s.changed || s.id == null) ask = "cancel" else close() }
    fun save() {
        busy = true; msg = null
        val title = s.title.trim()
        val text = s.text
        val key = s.key
        scope.launch {
            val blob = withContext(Dispatchers.Default) { key.encrypt(text) }
            val r = Repo.saveSecret(ctx, s.id, title, blob, s.rev)
            busy = false
            val id = r.id ?: s.id
            val now = Repo.secrets.value.firstOrNull { it.id == id }
            when {
                r.ok -> {
                    // stays readable until the app or the tab is left; not if it was left while saving
                    Secrets.open = if (s.locked || now == null) null else OpenSecret(id, now.rev, title, text, key)
                    onDone(id)
                }
                r.conflict -> { s.rev = now?.rev; msg = ctx.getString(R.string.note_conflict) }  // next save replaces it
                else -> msg = r.error
            }
        }
    }
    if (ask == "password" && !s.locked) {
        NewPasswordPage(s.title, onCancel = { ask = null }) { key ->
            s.key = key
            ask = null
            save()
        }
        return
    }
    BackHandler { if (!busy) cancel() }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (s.locked) {
            Unlock(s.savedTitle, unlock = { if (s.key.matches(it)) { s.locked = false; null } else R.string.wrong_password }) {
                TextButton(onClick = ::cancel) { Text(stringResource(R.string.cancel)) }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = ::cancel, enabled = !busy) { Text(stringResource(R.string.cancel)) }
                Spacer(Modifier.weight(1f))
                if (s.id != null) {
                    IconButton(onClick = { ask = "password" }, enabled = !busy) { Icon(Icons.Filled.Lock, stringResource(R.string.change_password)) }
                    IconButton(onClick = { ask = "delete" }, enabled = !busy) { Icon(Icons.Filled.Delete, stringResource(R.string.delete)) }
                }
                Button(onClick = ::save, enabled = !busy && s.title.isNotBlank()) { Text(stringResource(R.string.save)) }
            }
            msg?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            PrivateTyping {
                OutlinedTextField(
                    s.title, { s.title = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.title_not_encrypted)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    s.text, { s.text = it }, Modifier.fillMaxWidth().weight(1f), readOnly = busy,
                    placeholder = { Text(stringResource(R.string.note_text)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
            }
        }
    }
    when (val what = ask) {
        null, "password" -> {}
        else -> AlertDialog(
            onDismissRequest = { ask = null },
            text = { Text(if (what == "delete") stringResource(R.string.delete_item, s.savedTitle) else stringResource(R.string.discard_changes)) },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    if (what != "delete") return@TextButton close()
                    busy = true
                    scope.launch {
                        val r = Repo.remove(ctx, s.id!!, s.rev)
                        busy = false
                        if (r.ok) { Secrets.open = null; onDone(null) } else msg = r.error ?: ctx.getString(R.string.note_conflict)
                    }
                }) { Text(stringResource(if (what == "delete") R.string.delete else R.string.discard)) }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text(stringResource(R.string.keep_editing)) } },
        )
    }
}

/** Full-screen page to choose a password: for a new note, or a new one for an existing note. */
@Composable
fun NewPasswordPage(title: String, onCancel: () -> Unit, onKey: (SecretKey) -> Unit) {
    val scope = rememberCoroutineScope()
    var a by remember { mutableStateOf("") }
    var b by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val ok = a.isNotEmpty() && a == b
    fun go() {
        if (!ok || busy) return
        busy = true
        scope.launch { onKey(SecretKey.new(a)) }
    }
    BackHandler { if (!busy) onCancel() }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !busy, onClick = onCancel) { Text(stringResource(R.string.cancel)) }
            Spacer(Modifier.weight(1f))
            Button(enabled = ok && !busy, onClick = ::go) { Text(stringResource(R.string.set_password)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.Lock, null)
            Text(title, style = MaterialTheme.typography.titleMedium)
        }
        PasswordField(a, R.string.password) { a = it }
        PasswordField(b, R.string.password_again, onDone = ::go) { b = it }
        if (b.isNotEmpty() && !a.startsWith(b)) Text(stringResource(R.string.password_differs), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.password_warning), style = MaterialTheme.typography.bodyMedium)
    }
}
