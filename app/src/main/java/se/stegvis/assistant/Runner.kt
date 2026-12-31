package se.stegvis.assistant

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

interface Phone {
    suspend fun observe(task: Task): Screen
    suspend fun confirm(item: Item)
    fun act(task: Task, screen: Screen, step: Step)
}

// All observations and actions run on the main thread. A response is usable only
// in the same foreground context in which its observations were collected.
suspend fun runTask(task: Task, ai: AiProvider, phone: Phone, status: (String) -> Unit): String {
    val history = mutableListOf<Step>()
    repeat(MAX_STEPS) { index ->
        val screen = phone.observe(task)
        task.checkPackage(screen.pkg)
        val step = ai.next(task, screen, history.toList())
        currentCoroutineContext().ensureActive()
        val item = task.validate(step, screen)
        if (step.op == Op.CLICK && item != null && !Guard.automatic(item.label)) {
            phone.confirm(item)
            currentCoroutineContext().ensureActive()
        }
        // act() checks the window and target again, including after any confirmation.
        phone.act(task, screen, step)
        if (step.op == Op.DONE) return "AI:n bedömer uppdraget som klart. Kontrollera resultatet."
        history += step
        status("Steg ${index + 1} · ${step.op.description}")
    }
    throw Handoff("Stoppat vid gränsen på $MAX_STEPS steg.")
}
