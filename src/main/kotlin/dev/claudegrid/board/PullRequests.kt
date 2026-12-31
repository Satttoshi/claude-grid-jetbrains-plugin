package dev.claudegrid.board

/**
 * The pull request with the work on a task, known by its web address. It is kept as a note of the task in the list: so it is
 * there as long as the task is, the next agent finds it, and it goes along to the archive.
 */
internal object PullRequests {
    private const val ADDRESS = "https?://[^\\s<>]+"
    private val WHOLE = Regex(ADDRESS, RegexOption.IGNORE_CASE)
    private val NOTE = Regex("\\d{4}-\\d{2}-\\d{2}, pull request: ($ADDRESS)", RegexOption.IGNORE_CASE)

    /** How GitHub, Gitea, Bitbucket and Azure DevOps write it, and GitLab, where it has another name. */
    private val NUMBERED = Regex("/(?:pull|pulls|pull-requests|pullrequest|(merge_requests))/(\\d+)(?:[/?#].*)?$")

    fun isAddress(text: String): Boolean = WHOLE.matches(text)

    /** What the list says about it, after the day. */
    fun note(address: String): String = "pull request: $address"

    /** The address of the last one in the [notes] of a task. */
    fun of(notes: List<String>): String? = notes.asReversed().firstNotNullOfOrNull { NOTE.matchEntire(it)?.groupValues?.get(1) }

    /** What the user calls it, with its number if the [address] has one. */
    fun name(address: String): String {
        val (merge, number) = NUMBERED.find(address)?.destructured ?: return "Pull request"
        return "${if (merge.isEmpty()) "Pull request" else "Merge request"} $number"
    }
}
