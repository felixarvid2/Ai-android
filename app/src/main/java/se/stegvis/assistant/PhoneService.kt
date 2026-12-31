package se.stegvis.assistant

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import android.view.accessibility.AccessibilityWindowInfo as Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

data class RunState(val running: Boolean = false, val message: String = "")

class PhoneService : AccessibilityService(), Phone {
    companion object {
        val connected = MutableStateFlow<PhoneService?>(null)
        val state = MutableStateFlow(RunState())
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val store by lazy { Store(this) }
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val loginHint = Regex("login|email|e-post|username|användarnamn|sign.?in|logga.?in|phone.?number|telefonnummer", RegexOption.IGNORE_CASE)
    private val searchHint = Regex("search|sök", RegexOption.IGNORE_CASE)
    private var bar: LinearLayout? = null
    private var running: Job? = null
    private var active: Task? = null
    private var transitionFrom: String? = null
    private var stopReason = "Stoppat av dig."

    override fun onServiceConnected() { connected.value = this }
    override fun onInterrupt() = stop("Tjänsten avbröts.")
    override fun onDestroy() {
        if (connected.value === this) connected.value = null
        scope.cancel()
        hideBar()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val task = active ?: return
        // Ignore system animation events, our non-focusable overlay and the keyboard.
        // Read only app identity here. Screen text is collected in observe() on demand.
        try {
            val root = rootInActiveWindow ?: return
            val pkg = root.packageName?.toString() ?: return
            if (pkg == task.expected) transitionFrom = null
            else if (pkg != transitionFrom) stop("Stoppat vid appbyte. Ta över själv.")
        } catch (_: Exception) {
            stop("Kunde inte kontrollera aktiv app.")
        }
    }

    fun start(task: Task, ai: AiProvider) {
        if (running?.isActive == true || connected.value !== this) return
        stopReason = "Stoppat av dig."
        running = scope.launch {
            var result = "Uppdraget avbröts."
            try {
                showBar()
                active = task
                progress("Uppdrag startat")
                result = withTimeout(180_000) { runTask(task, ai, this@PhoneService, ::progress) }
            } catch (_: TimeoutCancellationException) {
                result = "Tiden gick ut. Uppdraget stoppades."
            } catch (_: CancellationException) {
                result = stopReason
            } catch (e: Handoff) {
                result = e.reason
            } catch (_: Exception) {
                result = "Stoppat. Kunde inte utföra steget eller tolka AI-svaret."
            } finally {
                active = null
                transitionFrom = null
                hideBar()
                store.record(result)
                state.value = RunState(false, result)
                Toast.makeText(this@PhoneService, result, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun progress(description: String) {
        store.record(description)
        state.value = RunState(true, description)
    }

    fun stop(reason: String = "Stoppat av dig.") {
        stopReason = reason
        running?.cancel()
    }

    private fun showBar() {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(Button(context).apply {
                setText(R.string.stop_task)
                setBackgroundColor(0xff9f213c.toInt())
                setTextColor(android.graphics.Color.WHITE)
                setOnClickListener { stop() }
            })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        wm.addView(row, params)
        bar = row
    }

    private fun hideBar() {
        bar?.let { runCatching { wm.removeViewImmediate(it) } }
        bar = null
    }

    override suspend fun confirm(item: Item) {
        val row = bar ?: throw Handoff("Stoppknappen saknas.")
        val answer = CompletableDeferred<Unit>()
        val button = Button(this).apply {
            text = getString(R.string.confirm_tap, item.label)
            filterTouchesWhenObscured = true
            maxWidth = (230 * resources.displayMetrics.density).toInt()
            setOnClickListener { answer.complete(Unit) }
        }
        row.addView(button)
        try {
            withTimeout(30_000) { answer.await() }
        } finally {
            row.removeView(button)
        }
    }

    private fun currentRoot(): Node? {
        requireSafe(!getSystemService(KeyguardManager::class.java).isDeviceLocked &&
            getSystemService(PowerManager::class.java).isInteractive, "Telefonen är låst eller släckt.")
        val root = rootInActiveWindow ?: return null
        val visible = windows.filter { it.type == Window.TYPE_APPLICATION && (it.isActive || it.isFocused) }
        if (visible.none { it.id == root.windowId }) return null
        requireSafe(visible.all { it.id == root.windowId })
        return root
    }

    override suspend fun observe(task: Task): Screen {
        delay(if (task.expected == SELF) 100 else 850)
        repeat(12) {
            val root = currentRoot()
            if (root != null) {
                if (root.packageName?.toString() == task.expected) {
                    transitionFrom = null
                    return scan(task, root).first
                }
                requireSafe(root.packageName?.toString() == transitionFrom)
            }
            delay(180)
        }
        throw Handoff("Ingen tillgänglig appvy. Ta över själv.")
    }

    private fun scan(task: Task, root: Node): Pair<Screen, Map<Int, Node>> {
        val pkg = root.packageName?.toString().orEmpty()
        task.checkPackage(pkg)
        if (pkg == SELF) return Screen(SELF, emptyList(), root.windowId) to emptyMap()
        requireSafe(store.access.let { pkg !in it.blocked &&
            (it.mode == Mode.FREE || pkg in it.selected) })
        val items = mutableListOf<Item>()
        val nodes = mutableMapOf<Int, Node>()
        var count = 0
        fun visit(node: Node, depth: Int) {
            requireSafe(++count <= 1600 && depth < 60, "Vyn är för komplex för säker avläsning.")
            requireSafe(node.packageName == null || node.packageName.toString() == pkg)
            if (node.isVisibleToUser) {
                requireSafe(!node.isPassword && !(android.os.Build.VERSION.SDK_INT >= 34 &&
                    node.isAccessibilityDataSensitive), "Skyddat fält. Ta över själv.")
                val hint = node.hintText?.toString().orEmpty()
                val description = node.contentDescription?.toString().orEmpty()
                val viewId = node.viewIdResourceName.orEmpty().substringAfterLast('/')
                val value = node.text?.toString().orEmpty()
                val metadata = "$hint $description $viewId"
                requireSafe(!Guard.sensitive("$metadata $value") &&
                    !(node.isEditable && loginHint.containsMatchIn(metadata)), "Känslig vy. Ta över själv.")
                val actions = mutableListOf<String>()
                val search = searchHint.containsMatchIn(metadata)
                val label = when {
                    node.isEditable -> if (search) "Sökfält" else ""
                    else -> description.ifBlank { value }.trim()
                }
                if (node.isEnabled) {
                    if (node.isEditable && search) {
                        actions.add("type")
                        if (node.isFocused && node.actionList.any { it.id == Node.AccessibilityAction.ACTION_IME_ENTER.id }) {
                            actions.add("search")
                        }
                    } else if (node.isClickable && !node.isEditable && label.length in 1..80) {
                        actions.add("click")
                    }
                    if (node.isScrollable) actions.addAll(listOf("up", "down"))
                }
                if (items.size < 70 && (actions.isNotEmpty() || label.isNotEmpty())) {
                    val id = count
                    items.add(Item(id, label.take(160), actions))
                    nodes[id] = node
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it, depth + 1) }
        }
        visit(root, 0)
        requireSafe(items.isNotEmpty(), "Appen visar inget som Stegvis kan läsa.")
        return Screen(pkg, items, root.windowId) to nodes
    }

    override fun act(task: Task, screen: Screen, step: Step) {
        requireSafe(active === task && bar?.isAttachedToWindow == true)
        val (fresh, nodes) = scan(task, currentRoot() ?: throw Handoff("Appvyn försvann."))
        val original = task.validate(step, screen)
        val now = task.validate(step, fresh)
        requireSafe(screen.window == fresh.window && original == now, "Skärmen ändrades. Starta om uppdraget.")
        val node = nodes[step.id]
        val before = task.expected
        task.record(step)
        val success = when (step.op) {
            Op.OPEN, Op.YOUTUBE_SEARCH -> {
                requireSafe(store.policy().allowed(step.pkg), "Appen är spärrad.")
                val intent = if (step.op == Op.YOUTUBE_SEARCH) {
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results")
                        .buildUpon().appendQueryParameter("search_query", step.text).build()).setPackage(YOUTUBE)
                } else packageManager.getLaunchIntentForPackage(step.pkg)
                requireSafe(intent != null && intent.resolveActivity(packageManager)?.packageName == step.pkg,
                    "Kunde inte öppna appen.")
                transitionFrom = before
                startActivity(intent!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }
            Op.CLICK -> node!!.performAction(Node.ACTION_CLICK)
            Op.TYPE -> node!!.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, step.text)
            })
            Op.SEARCH -> node!!.performAction(Node.AccessibilityAction.ACTION_IME_ENTER.id)
            Op.UP -> node!!.performAction(Node.ACTION_SCROLL_BACKWARD)
            Op.DOWN -> node!!.performAction(Node.ACTION_SCROLL_FORWARD)
            Op.BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
            Op.DONE -> true
            Op.MANUAL -> false
        }
        requireSafe(success, "Appen kunde inte utföra steget. Ta över själv.")
    }
}
