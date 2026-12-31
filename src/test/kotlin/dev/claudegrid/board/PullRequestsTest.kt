package dev.claudegrid.board

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PullRequestsTest {
    @Test
    fun `it is called like where it is, with its number`() {
        val names = mapOf(
            "https://github.com/owner/garden/pull/12" to "Pull request 12",
            "https://github.com/owner/garden/pull/12/files#diff-1" to "Pull request 12",
            "https://gitea.example.org/owner/garden/pulls/3" to "Pull request 3",
            "https://bitbucket.org/owner/garden/pull-requests/4?w=1" to "Pull request 4",
            "https://dev.azure.com/owner/garden/_git/garden/pullrequest/5" to "Pull request 5",
            "https://gitlab.com/owner/garden/-/merge_requests/6" to "Merge request 6",
            "https://review.example.org/c/garden/+/77" to "Pull request",
        )
        for ((address, name) in names) assertEquals(address, name, PullRequests.name(address))
    }

    @Test
    fun `the last note about one counts, and nothing that only mentions one`() {
        val address = "https://example.org/pull/12"
        val note = "2026-12-31, ${PullRequests.note(address)}"
        assertEquals(address, PullRequests.of(listOf("2026-12-30, ${PullRequests.note("https://example.org/pull/9")}", note, "2026-12-31, done: It is wet.")))
        for (other in listOf("2026-12-31, sent back: $address", "2026-12-31, done: pull request: $address", "2026-12-31, pull request: javascript:alert(1)", "$note and more")) {
            assertNull(other, PullRequests.of(listOf(other)))
        }
    }
}
