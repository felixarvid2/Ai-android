package se.stegvis.assistant

const val YOUTUBE = "com.google.android.youtube"
const val SELF = "se.stegvis.assistant"
const val MAX_STEPS = 20

data class InstalledApp(val id: String, val name: String)
enum class Mode { SELECTED, FREE }
data class Access(
    val mode: Mode = Mode.SELECTED,
    val selected: Set<String> = emptySet(),
    val blocked: Set<String> = emptySet()
)

class Handoff(val reason: String) : Exception(reason)
fun requireSafe(ok: Boolean, reason: String = "Ta över själv. Stegvis kunde inte verifiera vyn.") {
    if (!ok) throw Handoff(reason)
}

class Policy(val apps: List<InstalledApp>, private val protected: Set<String>, val access: Access) {
    fun withAccess(value: Access) = if (value == access) this else Policy(apps, protected, value)

    private val byId = apps.associateBy { it.id }
    private val sensitiveApp = Regex(
        """bank|swish|freja.?eid|klarna|paypal|revolut|wallet|plånbok|google.?pay|samsung.?pay|samsungpay|pay.?app|garmin.?pay|""" +
        """seb\b|nordea|avanza|nordnet|lysa\b|länsförsäkringar|lansforsakringar|skandia|svea|""" +
        """invest|finans|finance|trading|crypto|krypto|bitcoin|coinbase|binance|metamask|ledger|""" +
        """authenticator|autentiser|authy|password|lösenord|bitwarden|keepass|keychain|proton.?pass|""" +
        """settings|inställningar|permissioncontroller|packageinstaller|securitycenter|säkerhet|""" +
        """\b(wise|monzo|stripe|fond|fonder|otp|mfa|2fa|mitid|kivra|duo mobile|aegis|n26)\b""",
        RegexOption.IGNORE_CASE
    )
    fun locked(app: InstalledApp) = app.id == SELF || app.id in protected ||
        sensitiveApp.containsMatchIn(app.id + " " + app.name)

    fun allowed(id: String): Boolean {
        val app = byId[id] ?: return false
        return !locked(app) && id !in access.blocked &&
            (access.mode == Mode.FREE || id in access.selected)
    }

    // Only expose explicitly named or manually attached applications to the model.
    fun targets(goal: String, attached: Set<String>): List<InstalledApp> = apps.filter {
        allowed(it.id) && (it.id in attached ||
            Regex("(?<![\\p{L}\\d])" + Regex.escape(it.name.trim()) + "(?![\\p{L}\\d])",
                RegexOption.IGNORE_CASE).containsMatchIn(goal))
    }
}

object Guard {
    private val privateScreen = Regex(
        """sk-[a-z0-9_-]{16,}|api[ _-]?key|api[ _-]?nyckel|password|passcode|lösenord|lösenkod|engångskod|säkerhetskod|one.time.code|verification.code|""" +
        """verifieringskod|two.factor|tvåsteg|logga in med|sign in with|authentication|bank.?id|swish|""" +
        """bank|nordea|seb\.se|avanza|nordnet|klarna|paypal|checkout|freja.?eid|kivra|autentiser|""" +
        """kassan|betala|betalning|payment|kortnummer|card number|\b(pin|cvc|cvv|otp|mfa|2fa)\b|""" +
        """återställningsfras|recovery phrase|seed phrase|\d(?:[ -]?\d){11,18}|\b\d{6}\b""",
        RegexOption.IGNORE_CASE
    )
    private val consequential = Regex(
        """\b(send|skicka|pay|betala|bekräfta|confirm|delete|radera|ta bort|köp|buy|order|beställ|""" +
        """signera|logga in|login|sign in|log in|publish|publicera|post|posta|share|dela|allow|""" +
        """tillåt|installera|install|accept|godkänn|prenumerera|subscribe|save|spara|ring|call|""" +
        """book|boka|transfer|överför|lägg till|ansök|registrera|submit|ladda ned|download)\b""",
        RegexOption.IGNORE_CASE
    )
    private val nav = Regex("""(sök|search|nästa sida|next page|visa mer|show more|tillbaka|back|hem|home|utforska|explore|meny|menu|flikar|tabs|library|bibliotek)(\s+på youtube| youtube)?""", RegexOption.IGNORE_CASE)
    fun sensitive(text: String) = privateScreen.containsMatchIn(text)
    fun checkLabel(label: String) {
        requireSafe(label.isNotBlank() && !sensitive(label) && !consequential.containsMatchIn(label),
            "Det här steget behöver du göra själv.")
    }
    fun automatic(label: String) = nav.matches(label.trim())
}

data class Item(val id: Int, val label: String, val actions: List<String>)
data class Screen(val pkg: String, val items: List<Item>, val window: Int = -1)
enum class Op(val wire: String, val description: String) {
    OPEN("open", "Öppnar app"), YOUTUBE_SEARCH("youtube_search", "Söker på YouTube"),
    CLICK("click", "Väljer knapp"), TYPE("type", "Fyller i sökning"),
    SEARCH("search", "Startar sökning"), DOWN("down", "Rullar nedåt"),
    UP("up", "Rullar uppåt"), BACK("back", "Går tillbaka"),
    DONE("done", "Klart"), MANUAL("manual", "Ta över själv")
}
data class Step(val op: Op, val pkg: String = "", val id: Int = -1, val text: String = "")

class Task(val goal: String, val apps: List<InstalledApp>) {
    var expected = SELF
        private set
    private var last: Step? = null
    private var repeats = 0

    fun checkPackage(pkg: String) {
        requireSafe(pkg == expected && (pkg == SELF || apps.any { it.id == pkg }),
            "Stoppat vid appbyte eller skyddad app. Ta över själv.")
    }

    fun validate(step: Step, screen: Screen): Item? {
        checkPackage(screen.pkg)
        if (step.op == Op.MANUAL) throw Handoff("Ta över själv för nästa steg.")
        if (step.op in listOf(Op.YOUTUBE_SEARCH, Op.TYPE)) {
            requireSafe(step.text.length in 1..180 && step.text.isNotBlank() &&
                !Guard.sensitive(step.text) && goal.contains(step.text, ignoreCase = true) &&
                step.text.none { it.isISOControl() }, "Söktexten måste finnas i din instruktion.")
        }
        if (step.op == Op.OPEN || step.op == Op.YOUTUBE_SEARCH) {
            requireSafe(apps.any { it.id == step.pkg } &&
                (step.op != Op.YOUTUBE_SEARCH || step.pkg == YOUTUBE), "Appen ingår inte i uppdraget.")
            return null
        }
        requireSafe(screen.pkg != SELF, "Ange vilken app som ska öppnas.")
        if (step.op == Op.BACK || step.op == Op.DONE) return null
        val item = screen.items.singleOrNull { it.id == step.id && step.op.wire in it.actions }
            ?: throw Handoff("Knappen eller fältet är inte tillgängligt.")
        if (step.op == Op.CLICK) Guard.checkLabel(item.label)
        return item
    }

    fun record(step: Step) {
        repeats = if (last == step) repeats + 1 else 1
        requireSafe(repeats < 3, "Stoppat efter upprepade steg.")
        last = step
        if (step.op == Op.OPEN || step.op == Op.YOUTUBE_SEARCH) expected = step.pkg
    }
}
