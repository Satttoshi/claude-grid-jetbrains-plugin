package dev.claudegrid.session

import com.google.gson.JsonObject
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.claudegrid.actions.groupClosedByDay
import dev.claudegrid.state.ClaudeGridState
import dev.claudegrid.state.SessionState
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.ZoneOffset

/** The list of closed sessions: which sessions get in, how many are kept and how the full list is grouped. */
class ClosedSessionsTest : BasePlatformTestCase() {
    private lateinit var manager: ClaudeSessionManager
    private lateinit var transcripts: Path
    private val terminals = mutableListOf<FakeTerminal>()

    override fun setUp() {
        super.setUp()
        manager = ClaudeSessionManager.getInstance(project)
        manager.terminalFactory = { _, workDir, name, env, seen -> FakeTerminal(workDir, name, env, seen = seen).also { terminals += it } }
        transcripts = Files.createTempDirectory("claude-grid-transcripts")
    }

    override fun tearDown() {
        try {
            manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
            manager.clearClosed()
            transcripts.toFile().deleteRecursively()
        } finally {
            super.tearDown()
        }
    }

    private fun closed(id: String, closedAt: Long) = SessionState().apply {
        this.id = id
        this.closedAt = closedAt
    }

    /** Simulates Claude answering a prompt: the title glyph spins, then goes back to idle. */
    private fun work() {
        terminals.last().setTitle("⠂ Claude Code")
        terminals.last().setTitle("✳ Claude Code")
    }

    /** Simulates the SessionStart hook of [session]'s claude; [transcript] is the content Claude wrote, null for none. */
    private fun report(session: ClaudeSession, transcript: String?) {
        val file = transcripts.resolve("${session.conversationId}.jsonl")
        if (transcript != null) Files.writeString(file, transcript)
        val input = JsonObject().apply {
            addProperty("session_id", session.conversationId)
            addProperty("transcript_path", file.toString())
        }
        Files.writeString(ConversationTracker.dir.resolve("${session.id}.json"), input.toString())
    }

    private fun closedIds() = manager.closedSessions.map { it.id }

    /** A closed entry as an older version left it, with what its claude reported last (null: nothing). */
    private fun parked(name: String, transcript: String? = null, reported: Boolean = true, edit: SessionState.() -> Unit = {}): SessionState {
        val pane = java.util.UUID.randomUUID().toString()
        val entry = SessionState().apply {
            id = pane
            conversationId = pane
            this.name = name
            closedAt = 1
            edit()
        }
        if (reported) {
            val file = transcripts.resolve("$pane.jsonl")
            if (transcript != null) Files.writeString(file, transcript)
            val input = JsonObject().apply {
                addProperty("session_id", pane)
                addProperty("transcript_path", file.toString())
            }
            Files.writeString(ConversationTracker.dir.resolve("$pane.json"), input.toString())
        }
        return entry
    }

    private fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    fun `test closed list keeps the newest sessions up to the cap`() {
        val state = ClaudeGridState.getInstance(project).state
        state.closed = (1..ClaudeGridState.MAX_CLOSED).mapTo(mutableListOf()) { closed("old-$it", it.toLong()) }

        val session = manager.createSession()
        work()
        manager.close(session)

        val ids = closedIds()
        assertEquals(ClaudeGridState.MAX_CLOSED, ids.size)
        assertEquals(session.id, ids.first())
        assertEquals("old-1", ids[1])
        assertFalse("old-${ClaudeGridState.MAX_CLOSED}" in ids)
    }

    fun `test a session closed right after opening is not kept`() {
        val session = manager.createSession()
        terminals.last().setTitle("✳ Claude Code")
        manager.close(session)
        assertEmpty(manager.closedSessions)
    }

    fun `test a session without a transcript is not kept`() {
        val session = manager.createSession()
        report(session, transcript = null)
        manager.close(session)
        assertEmpty(manager.closedSessions)
        assertFalse(Files.exists(ConversationTracker.dir.resolve("${session.id}.json")))
    }

    fun `test a cleared conversation without an answer is not kept`() {
        val session = manager.createSession()
        work()
        report(session, """{"type":"user","isMeta":true,"message":{"role":"user","content":"Caveat"}}
            |{"type":"user","message":{"role":"user","content":"<command-name>/clear</command-name>"}}
            |{"type":"system","content":"say \"type\":\"assistant\""}
            |""".trimMargin())
        manager.close(session)
        assertEmpty(manager.closedSessions)
    }

    fun `test a conversation with an answer is kept`() {
        val session = manager.createSession()
        report(session, """{"type":"user","message":{"role":"user","content":"hi"}}
            |{"type":"assistant","message":{"role":"assistant","content":[]}}
            |""".trimMargin())
        manager.close(session)
        assertEquals(listOf(session.id), closedIds())
    }

    fun `test a session Claude worked in is kept while its transcript is unknown`() {
        val session = manager.createSession()
        work()
        manager.close(session)
        assertEquals(listOf(session.id), closedIds())
    }

    fun `test a session closed while Claude answers the first prompt is kept`() {
        val session = manager.createSession()
        report(session, """{"type":"user","message":{"role":"user","content":"hi"}}""")
        terminals.last().setTitle("⠂ Claude Code")
        manager.close(session)
        assertEquals(listOf(session.id), closedIds())
    }

    fun `test an empty session the user named or marked is kept`() {
        val named = manager.createSession()
        manager.rename(named, "Backend")
        manager.close(named)
        val starred = manager.createSession()
        manager.setFavorite(starred, true)
        manager.close(starred)
        assertEquals(listOf(starred.id, named.id), closedIds())
    }

    fun `test a picker session without a conversation is not kept`() {
        val session = manager.createSession(pickFromClaude = true)
        manager.close(session)
        assertEmpty(manager.closedSessions)
    }

    fun `test a resumed session is kept while its transcript is unknown`() {
        val session = manager.createSession()
        work()
        manager.reload(session)
        manager.close(manager.sessions.single())
        assertEquals(listOf(session.id), closedIds())
    }

    fun `test empty sessions parked by an older version are pruned`() {
        val answered = """{"type":"assistant","message":{"role":"assistant","content":[]}}"""
        val cleared = """{"type":"user","message":{"role":"user","content":"<command-name>/clear</command-name>"}}"""
        val neverUsed = parked("CLAUDE 1")
        val afterClear = parked("CLAUDE 2", cleared)
        val pickerOnly = parked("CLAUDE 3", reported = false) { conversationId = null; pickOnResume = true }
        val untitled = parked("CLAUDE 4", answered)
        val unknown = parked("CLAUDE 5", reported = false)
        val expired = parked("Fix login bug")
        val renamed = parked("CLAUDE 6") { autoName = false }
        val starred = parked("CLAUDE 7") { favorite = true }
        val all = listOf(neverUsed, afterClear, pickerOnly, untitled, unknown, expired, renamed, starred)
        ClaudeGridState.getInstance(project).state.closed = all.toMutableList()

        manager.pruneEmptyClosed()

        assertEquals(listOf(untitled, unknown, expired, renamed, starred).map { it.id }, closedIds())
        assertFalse(Files.exists(ConversationTracker.dir.resolve("${neverUsed.id}.json")))
        assertTrue(Files.exists(ConversationTracker.dir.resolve("${untitled.id}.json")))
    }

    fun `test more sessions are kept than the menu shows`() {
        assertTrue(ClaudeGridState.MAX_CLOSED > ClaudeGridState.MAX_CLOSED_IN_MENU)
    }

    fun `test grouping by day keeps the order`() {
        val today = LocalDate.of(2026, 11, 27)
        val sessions = listOf(
            closed("a", at(today, 15)),
            closed("b", at(today, 9)),
            closed("c", at(today.minusDays(1), 18)),
            closed("d", at(today.minusDays(5), 12)),
            closed("e", at(today.minusDays(5), 8)),
            closed("f", 0),
        )

        val groups = groupClosedByDay(sessions, today, ZoneOffset.UTC)

        assertEquals(listOf("Today", "Yesterday"), groups.take(2).map { it.first })
        assertEquals("Earlier", groups.last().first)
        assertEquals(listOf(listOf("a", "b"), listOf("c"), listOf("d", "e"), listOf("f")), groups.map { g -> g.second.map { it.id } })
    }
}
