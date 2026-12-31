package se.stegvis.assistant

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Ink = Color(0xFF113747)
private val Green = Color(0xFF006B58)
private val Mint = Color(0xFFD8F8EB)
private val Muted = Color(0xFF516673)
private val Page = Color(0xFFF5F7F9)
private val CardShape = RoundedCornerShape(20.dp)
private val colors = lightColorScheme(primary = Green, onPrimary = Color.White, surface = Color.White,
    background = Page, onBackground = Ink, onSurface = Ink, secondaryContainer = Mint,
    onSecondaryContainer = Green, outline = Color(0xFF84959F))

class MainActivity : ComponentActivity() {
    private val login by viewModels<ChatLogin>()
    private var refresh by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); refresh++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val store = Store(this)
        setContent { MaterialTheme(colorScheme = colors) { Stegvis(store, refresh, login) } }
    }
}

@Composable
private fun Stegvis(store: Store, refresh: Int, login: ChatLogin) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var policy by remember { mutableStateOf(Policy(emptyList(), emptySet(), store.access)) }
    val session by PhoneService.state.collectAsState()
    val service by PhoneService.connected.collectAsState()
    val context = LocalContext.current
    var showConsent by remember { mutableStateOf(false) }
    var goal by remember { mutableStateOf("") }
    var attached by remember { mutableStateOf(setOf<String>()) }
    var error by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf("") }
    var askStart by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(refresh, revision) {
        val loaded = withContext(Dispatchers.IO) { store.policy() }
        // A permission change may have completed while PackageManager was scanning.
        policy = loaded.withAccess(store.access)
        attached = attached.filterTo(mutableSetOf(), policy::allowed)
    }
    val targets = remember(policy, goal, attached) { policy.targets(goal, attached) }
    val plan = login.usePlan
    val current = if (plan) "ChatGPT" else store.provider.title
    val ready = if (plan) login.accounts.active?.ready == true else store.hasKey(store.provider)
    val tabs = listOf("Chatt", "Appar", "Logg", "Inställningar")
    val icons = listOf(Icons.Default.Home, Icons.Default.Lock, Icons.AutoMirrored.Filled.List, Icons.Default.Settings)
    Scaffold(modifier = Modifier.imePadding(), containerColor = Page, topBar = {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.mark), null, Modifier.size(36.dp))
            Text("Stegvis", Modifier.padding(start = 10.dp).weight(1f), fontSize = 23.sp,
                fontWeight = FontWeight.Bold, color = Ink)
            Surface(shape = RoundedCornerShape(50), color = Mint, onClick = { tab = 1 }) {
                Text(if (policy.access.mode == Mode.FREE) "Fritt läge" else "Begränsat läge",
                    Modifier.padding(12.dp, 8.dp), color = Green, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }, bottomBar = {
        NavigationBar(containerColor = Color.White) {
            tabs.forEachIndexed { index, label ->
                NavigationBarItem(tab == index, onClick = { tab = index },
                    icon = { Icon(icons[index], null) }, label = { Text(label, fontSize = 11.sp, maxLines = 1) })
            }
        }
    }) { insets ->
        Box(Modifier.padding(insets).fillMaxSize()) {
            when (tab) {
                0 -> Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp, 6.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Column(Modifier.fillMaxWidth().background(
                            Brush.linearGradient(listOf(Ink, Color(0xFF125B5F))), CardShape).padding(22.dp)) {
                            Text(current + "   •   " + if (service != null) "Tjänst aktiv" else "Tjänst avstängd",
                                color = Color(0xFFA8F7DD), fontSize = 13.sp)
                            Text("Vad vill du göra?", Modifier.padding(top = 12.dp), color = Color.White,
                                fontSize = 26.sp, fontWeight = FontWeight.Bold)
                            Text("Skriv appens namn i uppdraget eller välj den med +.",
                                Modifier.padding(top = 6.dp), color = Color.White, fontSize = 15.sp)
                        }
                        if (!ready || service == null || policy.apps.none { policy.allowed(it.id) }) {
                            Panel {
                                Heading("Kom igång")
                                if (!ready) Link("Anslut ChatGPT eller välj API-nyckel") { tab = 3 }
                                if (policy.apps.none { policy.allowed(it.id) }) Link("Välj tillåtna appar") { tab = 1 }
                                if (service == null) Link("Aktivera tillgänglighet") { showConsent = true }
                            }
                        }
                        if (sent.isBlank() && !session.running) {
                            Text("Prova ett uppdrag", color = Muted, fontWeight = FontWeight.Medium)
                            listOf("Sök efter norrsken i Abisko på YouTube", "Öppna Spotify och sök efter jazz").forEach {
                                Surface(onClick = { goal = it; error = "" }, shape = CardShape, color = Color.White) {
                                    Text(it, Modifier.fillMaxWidth().padding(16.dp), color = Green)
                                }
                            }
                        }
                        if (sent.isNotEmpty()) Surface(Modifier.align(Alignment.End), shape = CardShape, color = Mint) {
                            Text(sent, Modifier.padding(16.dp))
                        }
                        if (session.message.isNotEmpty()) Panel {
                            Text(session.message)
                            if (session.running) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Button(onClick = { service?.stop() }) { Text("Stoppa uppdrag") }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                        if (plan && ready) Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("ChatGPT-plan", Modifier.weight(1f), color = Green, fontSize = 13.sp)
                            UsageLink()
                        }
                        if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                        if (targets.isNotEmpty()) Text("Valda appar · " + targets.joinToString { it.name },
                            Modifier.padding(bottom = 6.dp), color = Green, fontSize = 13.sp)
                        OutlinedTextField(goal, { goal = it.take(1000); error = "" }, Modifier.fillMaxWidth(),
                            enabled = !session.running, shape = CardShape, maxLines = 4,
                            colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White),
                            placeholder = { Text("Skriv ett uppdrag…") },
                            leadingIcon = { IconButton(onClick = { tab = 1 }, enabled = !session.running) {
                                Icon(Icons.Default.Add, "Välj appar för uppdraget")
                            } },
                            trailingIcon = {
                                FilledIconButton(enabled = goal.isNotBlank() && !session.running && !login.busy, onClick = {
                                    focus.clearFocus()
                                    error = when {
                                        !ready -> "Anslut ett konto eller en nyckel i Inställningar."
                                        service == null -> "Aktivera tillgänglighet först."
                                        targets.isEmpty() -> "Välj en tillåten app med +."
                                        Guard.sensitive(goal) -> "Ta bort känsliga uppgifter och utför känsliga steg själv."
                                        else -> { askStart = true; "" }
                                    }
                                }) { Icon(Icons.AutoMirrored.Filled.Send, "Granska uppdrag") }
                            })
                    }
                }
                1 -> AppsPage(policy, attached, session.running, onAccess = {
                    store.access = it
                    policy = policy.withAccess(it)
                    attached = attached.filterTo(mutableSetOf(), policy::allowed)
                }, onAttach = { attached = it }, done = { tab = 0 })
                2 -> LogPage(store, session)
                3 -> SettingsPage(store, login, service != null, session.running, { showConsent = true }) { revision++ }
            }
        }
    }
    if (showConsent) AlertDialog(onDismissRequest = { showConsent = false },
        title = { Text("Ge Stegvis åtkomst") }, text = {
            Text("Tillgänglighet ger teknisk åtkomst till skärmen och möjlighet att trycka, skriva och öppna appar. Stegvis använder den bara under uppdrag som du startar. Din instruktion och synlig text i valda appar kan skickas till din AI-leverantör. Spärrar kan missa känslig information. Stoppa via den röda knappen. Du kan stänga av tjänsten i Android när som helst.")
        }, confirmButton = { TextButton(onClick = {
            showConsent = false
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }) { Text("Öppna Android-inställningar") } }, dismissButton = {
            TextButton(onClick = { showConsent = false }) { Text("Avbryt") }
        })
    if (askStart) AlertDialog(onDismissRequest = { askStart = false },
        title = { Text("Starta uppdrag?") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(goal, fontWeight = FontWeight.SemiBold)
                Text("\n" + targets.joinToString("\n") { "${it.name} · ${it.id}" })
                Text("\nInstruktionen, appnamn och synlig text kan skickas till $current. Även privat innehåll kan följa med.")
                Text(if (plan) "Upp till 20 steg använder din ChatGPT-plan eller krediter. Du kan stoppa när som helst."
                    else "Upp till 20 API-anrop kan debiteras. Du kan stoppa när som helst.")
            }
        }, confirmButton = {
            Button(enabled = targets.isNotEmpty() && service != null && !session.running, onClick = {
                askStart = false
                try {
                    val ai = store.ai()
                    sent = goal
                    service?.start(Task(goal, targets), ai)
                    goal = ""; attached = emptySet()
                } catch (_: Exception) { error = "Kontrollera anslutningen i Inställningar." }
            }) { Text("Starta") }
        }, dismissButton = { TextButton(onClick = { askStart = false }) { Text("Avbryt") } })
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White, CardShape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun Heading(title: String) = Text(title, fontSize = 19.sp, color = Ink, fontWeight = FontWeight.Bold)

@Composable
private fun Link(label: String, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = PaddingValues(0.dp)) { Text(label) }
}

@Composable
private fun AppsPage(policy: Policy, attached: Set<String>, busy: Boolean, onAccess: (Access) -> Unit,
                     onAttach: (Set<String>) -> Unit, done: () -> Unit) {
    var filter by rememberSaveable { mutableStateOf("") }
    val access = policy.access
    val free = access.mode == Mode.FREE
    val list = policy.apps.filter { it.name.contains(filter, true) || it.id.contains(filter, true) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween) {
            Heading("Appåtkomst")
            Button(onClick = done) { Text("Till chatten") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Fritt läge", Modifier.weight(1f), fontWeight = FontWeight.Bold)
                        Switch(free, { onAccess(access.copy(mode = if (it) Mode.FREE else Mode.SELECTED)) }, enabled = !busy)
                    }
                    Text(if (free) "Alla vanliga appar är tillåtna. Spärra fler med knappen vid appen."
                        else "Tillåt de appar du vill använda. Markera med + för att välja dem i chatten.",
                        color = Muted, fontSize = 14.sp)
                    Text("Kända känsliga appar är alltid spärrade. Kontrollera listan eftersom skyddet kan missa appar.",
                        color = Muted, fontSize = 13.sp)
                }
            }
            item { OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Sök bland appar") }, shape = CardShape) }
            items(list, key = { it.id }) { app ->
                val allowed = policy.allowed(app.id)
                val blocked = app.id in access.blocked
                val locked = policy.locked(app)
                val chosen = app.id in attached
                Row(Modifier.fillMaxWidth().background(Color.White, CardShape).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(app.name, fontWeight = FontWeight.SemiBold)
                        Text(app.id, fontSize = 11.sp, color = Muted, lineHeight = 14.sp)
                        Text(when {
                            locked -> "Alltid spärrad"
                            blocked -> "Spärrad av dig"
                            allowed -> "Tillåten"
                            else -> "Ej vald"
                        }, color = if (allowed) Green else Muted, fontSize = 12.sp)
                    }
                    if (locked) Icon(Icons.Default.Lock, "Skyddad", tint = Muted)
                    else {
                        if (allowed) IconButton(enabled = !busy, onClick = {
                            onAttach(if (chosen) attached - app.id else attached + app.id)
                        }) {
                            Icon(if (chosen) Icons.Default.Check else Icons.Default.Add,
                                if (chosen) "Ta bort från uppdrag" else "Lägg till i uppdrag", tint = Green)
                        }
                        TextButton(enabled = !busy, onClick = {
                            val id = app.id
                            onAccess(if (allowed) access.copy(selected = access.selected - id, blocked = access.blocked + id)
                                else access.copy(selected = access.selected + id, blocked = access.blocked - id))
                        }) { Text(if (allowed) "Spärra" else "Tillåt") }
                    }
                }
            }
            if (list.isEmpty()) item { Text("Inga appar hittades.", color = Muted) }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun SettingsPage(store: Store, login: ChatLogin, connected: Boolean, running: Boolean, activate: () -> Unit, changed: () -> Unit) {
    val busy = running || login.busy
    var provider by remember { mutableStateOf(store.provider) }
    var key by remember(provider) { mutableStateOf("") }
    var model by remember(provider) { mutableStateOf(store.model(provider)) }
    var feedback by remember(provider) { mutableStateOf("") }
    var existing by remember(provider) { mutableStateOf(store.hasKey(provider)) }
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Heading("Inställningar")
        Panel { ChatSettings(login, running) }
        Panel {
            Heading("Alternativ med API-nyckel")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Provider.entries.forEach { p ->
                    FilterChip(provider == p, { provider = p }, { Text(p.title) }, enabled = !busy)
                }
            }
            Text("Du behöver en API-nyckel från leverantören. API-anrop kan kosta extra utöver ett chattabonnemang.",
                fontSize = 14.sp, color = Muted)
            OutlinedTextField(model, { model = it.take(100) }, Modifier.fillMaxWidth(), enabled = !busy,
                singleLine = true, label = { Text("Modell") })
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), enabled = !busy,
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
                label = { Text(if (existing) "Ny API-nyckel (valfritt)" else "API-nyckel") })
            if (existing) Text("Nyckeln är sparad krypterat på telefonen.", fontSize = 13.sp, color = Green)
            Button(enabled = !busy && (existing || key.isNotBlank()), onClick = {
                feedback = try {
                    store.save(provider, model, key)
                    login.useKeys()
                    key = ""; existing = true; changed()
                    "Sparat. ${provider.title} är vald."
                } catch (_: Exception) { "Nyckeln kunde inte sparas." }
            }) { Text("Spara och använd") }
            if (existing && !busy) TextButton(onClick = {
                store.forget(provider); existing = false; key = ""; feedback = "Nyckeln har tagits bort."; changed()
            }) { Text("Ta bort nyckeln") }
            if (!login.usePlan && feedback.isNotBlank()) Text(feedback, color = Green)
        }
        Panel {
            Heading("Tillgänglighet")
            Text(if (connected) "Tjänsten är aktiv." else "Aktivera Stegvis under installerade tjänster i Android.")
            Link(if (connected) "Hantera i Android" else "Aktivera tjänsten") {
                if (connected) context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else activate()
            }
        }
    }
}

@Composable
private fun LogPage(store: Store, session: RunState) {
    var log by remember(session) { mutableStateOf(store.log) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Heading("Aktivitetslogg") }
        item { Text("De senaste 60 händelserna sparas på telefonen utan instruktioner eller skärmtext.", color = Muted) }
        if (log.isEmpty()) item { Text("Inga händelser ännu.") }
        else item { Link("Rensa loggen") { store.log = emptyList(); log = emptyList() } }
        items(log) { Panel { Text(it) } }
    }
}
