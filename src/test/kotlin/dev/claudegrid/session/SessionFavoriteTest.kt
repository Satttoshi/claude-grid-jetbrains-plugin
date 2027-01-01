package dev.claudegrid.session

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.claudegrid.state.ClaudeGridState

/** The manual "favorite" star of a session and where it has to survive. */
class SessionFavoriteTest : BasePlatformTestCase() {
    private lateinit var manager: ClaudeSessionManager
    private val terminals = mutableListOf<FakeTerminal>()

    override fun setUp() {
        super.setUp()
        manager = ClaudeSessionManager.getInstance(project)
        manager.terminalFactory = { _, workDir, name, env, seen -> FakeTerminal(workDir, name, env, seen = seen).also { terminals += it } }
    }

    override fun tearDown() {
        try {
            manager.sessions.toList().forEach { ConversationTracker.forget(it.id); manager.close(it) }
            manager.clearClosed()
        } finally {
            super.tearDown()
        }
    }

    private fun persisted(id: String) = ClaudeGridState.getInstance(project).state.sessions.single { it.id == id }

    fun `test toggling favorite notifies and persists`() {
        val session = manager.createSession()
        val updated = mutableListOf<ClaudeSession>()
        project.messageBus.connect(testRootDisposable).subscribe(ClaudeGridListener.TOPIC, object : ClaudeGridListener {
            override fun sessionUpdated(session: ClaudeSession) {
                updated += session
            }
        })

        manager.toggleFavorite(session)
        assertTrue(session.favorite)
        assertTrue(persisted(session.id).favorite)
        assertEquals(listOf(session), updated)

        manager.toggleFavorite(session)
        assertFalse(session.favorite)
        assertFalse(persisted(session.id).favorite)
    }

    fun `test favorite and done are independent`() {
        val session = manager.createSession()
        manager.setFavorite(session, true)
        manager.setDone(session, true)
        manager.setDone(session, false)
        assertTrue(session.favorite)
        assertFalse(session.done)
    }

    fun `test favorite survives reload`() {
        val session = manager.createSession()
        manager.setFavorite(session, true)
        manager.reload(session)
        val fresh = manager.sessions.single()
        assertNotSame(session, fresh)
        assertTrue(fresh.favorite)
    }

    fun `test favorite survives close and reopen`() {
        val session = manager.createSession()
        manager.setFavorite(session, true)
        manager.close(session)
        assertTrue(manager.closedSessions.first().favorite)
        assertTrue(manager.reopen(session.id)!!.favorite)
    }
}
