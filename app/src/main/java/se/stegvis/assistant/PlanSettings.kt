package se.stegvis.assistant

import android.app.Application
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

class ChatLogin(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    var accounts by mutableStateOf(Accounts())
        private set
    var models by mutableStateOf(emptyList<Model>())
        private set
    var message by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var usePlan by mutableStateOf(store.usePlan)
        private set
    var welcome by mutableStateOf(false)
        private set
    private var operation: Job? = null

    init {
        try {
            accounts = store.accounts
        } catch (_: Exception) {
            message = "Kunde inte läsa sparade ChatGPT-konton."
        }
    }

    fun useKeys() { usePlan = false; message = "" }
    fun dismiss() { store.welcomed = true; welcome = false }
    fun cancel() { operation?.cancel() }

    private fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = ""
        operation = viewModelScope.launch {
            try {
                action()
            } catch (_: CancellationException) {
                message = "Avbrutet."
            } catch (e: Handoff) {
                message = e.reason
            } catch (_: Exception) {
                message = "Kunde inte verifiera kontot eller läsa svaret från OpenAI. Försök igen."
            } finally {
                runCatching { accounts = store.accounts }
                busy = false
            }
        }
    }

    fun login(previous: Account?, open: (String) -> Unit) = run {
        val account = signIn(store, previous, open)
        store.accounts = store.accounts.update(account)
        if (!account.permitted) {
            message = "Inloggad utan behörighet att använda planen. Godkänn åtkomst eller välj en API-nyckel."
        } else {
            loadModels(account.id)
        }
    }

    fun load(id: String) = run { loadModels(id) }
    private suspend fun loadModels(id: String) {
        val account = authorizePlan(store, id)
        val choices = catalog(planJson("$RESOURCE/models", bearer = account.access))
        val selected = choices.firstOrNull { it.slug == account.model } ?: choices.first()
        choose(account, selected)
        models = choices
        if (!store.welcomed) welcome = true
    }

    fun choose(account: Account, model: Model) {
        val current = store.accounts
        val latest = current.entries.single { it.id == account.id }
        require(latest.permitted)
        store.accounts = current.update(latest.choose(model.slug), select = true)
        accounts = store.accounts
        store.usePlan = true
        usePlan = true
        message = "ChatGPT är valt."
    }

    fun logout(id: String) = run {
        if (id == accounts.selected) models = emptyList()
        message = if (signOut(store, id)) "Utloggad från ChatGPT."
            else "Utloggad lokalt. Koppla även från Stegvis i ChatGPT eftersom återkallelsen inte kunde bekräftas."
    }
}

@Composable
internal fun UsageLink() {
    val context = LocalContext.current
    TextButton(onClick = {
        CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse("https://chatgpt.com/settings/usage"))
    }) { Text("Hantera användning") }
}

@Composable
internal fun ChatSettings(login: ChatLogin, running: Boolean) {
    val context = LocalContext.current
    val enabled = !running && !login.busy
    val open: (String) -> Unit = {
        CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(it))
    }
    Text("ChatGPT-konto", style = MaterialTheme.typography.titleLarge)
    Text("Använd din ChatGPT-plan eller dina krediter utan API-nyckel om kontot tillåter det. Inloggningen sker hos OpenAI.")
    login.accounts.entries.forEachIndexed { index, account ->
        val active = login.usePlan && login.accounts.selected == account.id && account.ready
        HorizontalDivider()
        Text("${index + 1} · ${account.email}" + if (active) " · Aktivt" else "")
        if (active) Text("Modell · ${account.model}")
        if (account.access.isNotEmpty() && account.permitted) {
            TextButton(onClick = { login.load(account.id) }, enabled = enabled) {
                Text(if (active) "Hämta modeller" else "Använd kontot")
            }
            if (active && login.models.isNotEmpty()) {
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick = { expanded = true }, enabled = enabled) { Text("Välj modell") }
                    DropdownMenu(expanded, { expanded = false }) {
                        login.models.forEach { model ->
                            DropdownMenuItem(text = { Text(model.label) }, onClick = {
                                expanded = false
                                login.choose(account, model)
                            })
                        }
                    }
                }
            }
        }
        TextButton(onClick = { login.login(account, open) }, enabled = enabled) {
            Text(when {
                account.access.isEmpty() -> "Logga in"
                !account.permitted -> "Godkänn användning av planen"
                else -> "Logga in igen"
            })
        }
        if (account.access.isNotEmpty()) {
            TextButton(onClick = { login.logout(account.id) }, enabled = enabled) { Text("Logga ut") }
        }
    }
    if (login.accounts.entries.isNotEmpty()) Text("Lägg till ett annat konto eller en ny arbetsyta")
    Button(onClick = { login.login(null, open) }, enabled = enabled,
        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color.Black)) {
        Icon(painterResource(R.drawable.chatgpt), contentDescription = null, tint = Color.Unspecified)
        Spacer(Modifier.width(10.dp))
        Text("Continue with ChatGPT")
    }
    if (login.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { login.cancel() }) { Text("Avbryt") }
    }
    if (login.message.isNotBlank()) Text(login.message)
    if (login.accounts.entries.isNotEmpty()) UsageLink()
    if (login.welcome) {
        AlertDialog(onDismissRequest = login::dismiss, title = { Text("Du använder din ChatGPT-plan") },
            text = { Text("Uppdrag i Stegvis använder din ChatGPT-plan eller dina krediter. Du kan hantera gränser och användning i ChatGPT.") },
            confirmButton = { TextButton(onClick = login::dismiss) { Text("Jag förstår") } },
            dismissButton = { UsageLink() })
    }
}
