package se.stegvis.assistant

import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AssistantTest {
    private val youtube = InstalledApp(YOUTUBE, "YouTube")
    private val music = InstalledApp("com.spotify.music", "Spotify")
    private val bank = InstalledApp("com.bankid.bus", "Identifiering")
    private val apps = listOf(youtube, music, bank)
    private val task = Task("Sök efter norrsken på YouTube och öppna Spotify", listOf(youtube, music))
    private val search = Step(Op.YOUTUBE_SEARCH, YOUTUBE, text = "norrsken")
    private val initial = Screen(SELF, emptyList())
    private val result = Screen(YOUTUBE, listOf(Item(1, "Norrsken", listOf("click"))))
    private fun rejected(block: () -> Unit) { assertThrows(Handoff::class.java, block) }

    @Test fun defaultDenyAndExplicitBlocksWin() {
        val installed = apps + InstalledApp("special", "Privat")
        assertFalse(Policy(installed, emptySet(), Access()).allowed(YOUTUBE))
        Mode.entries.forEach { mode ->
            val access = Access(mode, installed.map { it.id }.toSet(), setOf(music.id))
            val policy = Policy(installed, setOf("special"), access)
            assertTrue(policy.allowed(YOUTUBE))
            assertFalse(policy.allowed(music.id))
            assertFalse(policy.allowed(bank.id))
            assertFalse(policy.allowed("special"))
            assertFalse(policy.allowed("unlisted"))
        }
    }

    @Test fun freeModePermitsOrdinaryAppsAndOnlySharesTargets() {
        val policy = Policy(apps, emptySet(), Access(Mode.FREE))
        assertTrue(policy.allowed(music.id))
        assertEquals(listOf(youtube), policy.targets("öppna youtube!", setOf(bank.id)))
        assertEquals(listOf(music), policy.targets("spela något", setOf(music.id)))
        assertFalse(Protocol.prompt(Task("YouTube", listOf(youtube)), initial, emptyList()).contains("Spotify"))
    }

    @Test fun sensitiveAppLabelsAreBlockedEvenIfExplicitlySelected() {
        val policy = Policy(emptyList(), emptySet(), Access(Mode.FREE))
        listOf("Nordea", "BankID", "Freja eID", "Swish", "Bitwarden", "Google Wallet",
            "Android-inställningar", "Avanza", "Microsoft Authenticator", "Coinbase").forEach {
            assertTrue(it, policy.locked(InstalledApp("x", it)))
        }
    }

    @Test fun neverBuildPromptForWrongAppOrSensitiveContent() {
        task.record(search)
        rejected { Protocol.prompt(task, Screen(bank.id, result.items), emptyList()) }
        listOf("Lösenord", "BankID", "Checkout", "Kortnummer", "123456", "Din verifieringskod").forEach {
            rejected { Protocol.prompt(task, Screen(YOUTUBE, listOf(Item(2, it, emptyList()))), emptyList()) }
        }
    }

    @Test fun rejectUnrequestedLaunchesAndInventedSearchTerms() {
        rejected { task.validate(Step(Op.OPEN, bank.id), initial) }
        rejected { task.validate(search.copy(pkg = music.id), initial) }
        rejected { task.validate(search.copy(text = "hemligt"), initial) }
        rejected { task.validate(Step(Op.BACK), initial) }
        rejected { task.validate(Step(Op.DONE), initial) }
    }

    @Test fun screenCannotGrantExtraPermissions() {
        task.record(search)
        rejected { task.validate(Step(Op.TYPE, id = 1, text = "norrsken"), result) }
        rejected { task.validate(Step(Op.CLICK, id = 99), result) }
        listOf("Skicka", "Betala nu", "Logga in", "Ta bort konto", "Share", "Godkänn").forEach {
            rejected { task.validate(Step(Op.CLICK, id = 1), Screen(YOUTUBE, listOf(Item(1, it, listOf("click"))))) }
        }
        assertFalse(Guard.automatic("Tryck här"))
        assertTrue(Guard.automatic("Sök"))
    }

    @Test fun providersUseOwnEndpointsAndParseOnlyRecognizedActions() {
        for (provider in Provider.entries) {
            val request = Protocol.request(provider, "test-key", provider.defaultModel, "test")
            assertEquals(provider.url, request.url.toString())
            assertEquals(provider == Provider.CLAUDE, request.header("x-api-key") != null)
            assertEquals(provider != Provider.CLAUDE, request.header("Authorization") != null)
            fun response(op: String): String {
                val json = JSONObject.quote("""{"op":"$op","id":4}""")
                return if (provider == Provider.CLAUDE) """{"content":[{"text":$json}]}"""
                else """{"choices":[{"message":{"content":$json}}]}"""
            }
            assertEquals(Step(Op.CLICK, id = 4), Protocol.decode(provider, response("click")))
            rejected { Protocol.decode(provider, response("unknown")) }
            assertThrows(Exception::class.java) { Protocol.decode(provider, "bad response") }
        }
    }

    private class FakePhone : Phone {
        val executed = mutableListOf<Step>()
        var approvals = 0
        var forced: Screen? = null
        override suspend fun observe(task: Task) = forced ?: Screen(task.expected,
            listOf(Item(1, "Norrsken", listOf("click", "down", "up"))))
        override suspend fun confirm(item: Item) { approvals++ }
        override fun act(task: Task, screen: Screen, step: Step) {
            task.record(step)
            executed += step
        }
    }

    @Test fun searchReviewAndSwitchApps() = runBlocking {
        val steps = listOf(search, Step(Op.CLICK, id = 1), Step(Op.OPEN, music.id), Step(Op.DONE))
        val phone = FakePhone()
        runTask(task, AiProvider { _, _, history -> steps[history.size] }, phone) {}
        assertEquals(steps, phone.executed)
        assertEquals(1, phone.approvals)
        assertEquals(music.id, task.expected)
    }

    @Test fun stopBeforeSendingOnUnexpectedAppChange() {
        val phone = FakePhone()
        var calls = 0
        rejected {
            runBlocking {
                runTask(task, AiProvider { _, _, _ -> calls++; search }, phone) {
                    phone.forced = Screen(bank.id, listOf(Item(1, "privat", emptyList())))
                }
            }
        }
        assertEquals(1, calls)
        assertEquals(listOf(search), phone.executed)
    }

    @Test fun stopAtTwentyStepsAndOnThirdRepeat() {
        listOf(true, false).forEach { repeat ->
            val phone = FakePhone()
            val fresh = Task(task.goal, task.apps)
            rejected {
                runBlocking {
                    runTask(fresh, AiProvider { _, _, h ->
                        if (h.isEmpty()) search else Step(if (repeat || h.size % 2 == 0) Op.DOWN else Op.UP, id = 1)
                    }, phone) {}
                }
            }
            assertEquals(if (repeat) 3 else 20, phone.executed.size)
        }
    }

    @Test fun lateAiResultAfterStopCannotCauseAction() = runBlocking {
        val phone = FakePhone()
        val started = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Step>()
        val job = launch {
            runTask(task, AiProvider { _, _, _ ->
                started.complete(Unit)
                withContext(NonCancellable) { answer.await() }
            }, phone) {}
        }
        started.await()
        job.cancel()
        answer.complete(search)
        job.join()
        assertTrue(phone.executed.isEmpty())
    }
}
