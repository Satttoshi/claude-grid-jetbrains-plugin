import com.github.gradle.node.npm.task.NpmTask
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.4.0"
    id("org.jetbrains.intellij.platform") version "2.20.1"
    id("com.github.node-gradle.node") version "7.1.0"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

// The 2026.2 platform is compiled to Java 25 bytecode (class file major 69).
kotlin {
    jvmToolchain(25)
    compilerOptions {
        // Don't generate bridges for interface default methods; they show up as deprecated-API usages
        // (e.g. ToolWindowFactory.isApplicable) in verifyPlugin.
        jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

dependencies {
    intellijPlatform {
        val localPath = providers.gradleProperty("platformLocalPath").orNull
        if (localPath.isNullOrBlank()) {
            intellijIdea(providers.gradleProperty("platformVersion"))
        } else {
            local(localPath)
        }
        bundledPlugin("org.jetbrains.plugins.terminal")
        // The IDE's browser, a plugin of its own since 2026.2. Optional at runtime, see claude-grid-jcef.xml.
        bundledPlugin("com.intellij.modules.jcef")
        testFramework(TestFrameworkType.Platform)
    }
    testImplementation("junit:junit:4.13.2")
    // The platform test framework needs opentest4j at runtime.
    testImplementation("org.opentest4j:opentest4j:1.3.0")
}

// The page of the board (board/) becomes one HTML file in the plugin. Gradle fetches Node itself, so that Java is still all
// a build needs.
node {
    download = true
    version = providers.gradleProperty("nodeVersion")
    nodeProjectDir = layout.projectDirectory.dir("board")
    npmInstallCommand = "ci"
}

val buildBoard by tasks.registering(NpmTask::class) {
    description = "Builds the page of the board."
    dependsOn(tasks.npmInstall)
    val page = layout.buildDirectory.dir("board")
    npmCommand = listOf("run", "build")
    args = page.map { listOf("--", "--outDir", it.asFile.path, "--emptyOutDir") }
    inputs.files(fileTree("board") { exclude("node_modules", "dist") }).withPropertyName("page").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(page)
    outputs.cacheIf { true }
}

tasks.processResources {
    from(buildBoard) { into("board") }
}

intellijPlatform {
    pluginConfiguration {
        name = providers.gradleProperty("pluginName")
        version = providers.gradleProperty("pluginVersion")
        // The same text as on the Marketplace page, see docs/marketplace/README.md.
        description = providers.fileContents(layout.projectDirectory.file("docs/marketplace/description.html")).asText
        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = provider { null }
        }
        changeNotes = """
            <h3>1.12.3</h3>
            <ul>
              <li>Fixed: the list of accepted tasks on the task board did not open, with an error about "java.lang.Long", once
                  some tasks of a day were accepted with 1.12.0 or later and others with an older version, by hand or on
                  another computer.</li>
            </ul>
            <h3>1.12.2</h3>
            <ul>
              <li>Fixed: on a Mac, some films on the slides of a task only said "This file cannot be shown", or did so after you
                  had gone to another slide and back. They play now, also those that agents have already reported.</li>
              <li>For this, the browser of the IDE decodes films without the hardware of the Mac. The IDE has to be restarted
                  after an update of the plugin from now on.</li>
            </ul>
            <h3>1.12.1</h3>
            <ul>
              <li>Fixed: with only the task board in view, a task did not start until you switched to the panes, and the board
                  said that it had not begun yet. Agents now start at once, also while the tool window is closed and when
                  they go on after a restart of the IDE.</li>
              <li>Sessions that were open the last time start with the board alone in view as well.</li>
            </ul>
            <h3>1.12.0</h3>
            <ul>
              <li>New: the task board has a small archive. A click on "... done" at the bottom of the board lists the tasks you
                  have accepted, newest first, and "Bring back" undoes the Accept: the task waits for you again with its
                  report and slides, and "Send back" goes to the same agent.</li>
              <li>What an agent has already committed or merged stays as it is. Tasks you have accepted with an older version
                  come back without their slides, and a new agent takes them over.</li>
              <li>The slides of the last ten accepted tasks are kept for this, and the list shows the last 100 tasks.</li>
            </ul>
            <h3>1.11.0</h3>
            <ul>
              <li>New: you can start a task on the task board even if all agents are busy. The board warns you first and the
                  button becomes "Start anyway"; a second click starts the task beyond your limit. This works for tasks you
                  have sent back as well.</li>
              <li>The limit still holds for auto mode and for sessions that agents start themselves.</li>
            </ul>
            <h3>1.10.1</h3>
            <ul>
              <li>The plugin has a <a href="https://github.com/Satttoshi/claude-grid-jetbrains-plugin/tree/main/docs">documentation</a>
                  now, with pages about the grid, the task board and the MCP server, and a new description. Nothing changes
                  in how it works.</li>
            </ul>
            <h3>1.10.0</h3>
            <ul>
              <li>New: a task on the task board links to the pull request its agent has opened, whether the board, the
                  instructions of the project or the task asked for one. A click on the symbol in its row opens it in your
                  browser, and so does the link in the open task and at the top of its slides.</li>
              <li>The link stays when you send the task back or put it back, and the archive keeps the address. Tasks that
                  were reported with an older version get it with their next report.</li>
            </ul>
            <h3>1.9.0</h3>
            <ul>
              <li>New: when you send a task back on the task board, its pane goes to the dock and makes room for the others. It
                  comes back by itself as soon as its agent goes on with your message.</li>
              <li>An accepted task that has to wait for a free agent, for example to merge its pull request, is treated the
                  same way.</li>
            </ul>
            <h3>1.8.0</h3>
            <ul>
              <li>New: a picture you paste into a text of the task board gets a number, as in Claude Code.
                  <code>[Image #1]</code> stands where your cursor was, and the picture below the text has the same number, so
                  you can say which one you mean. The agent is told the number as well.</li>
              <li>Within a task the numbers go on in later edits, messages and answers. Pictures from older versions have no
                  number and work as before.</li>
              <li>Backspace deletes the whole <code>[Image #1]</code> and leaves the picture; the cross on the picture removes
                  both.</li>
              <li>If you paste a picture first and write below it, those words become the title of the idea.</li>
              <li>When you open a text of the board to change it, the cursor is at its end.</li>
            </ul>
            <h3>1.7.0</h3>
            <ul>
              <li>New: ideas and approved tasks can be told apart at a glance on the task board. An idea has a dashed amber
                  circle and an amber "Approve", an approved task a solid blue circle with its number.</li>
              <li>While auto mode is on, the heading of the ideas says that it does not start them.</li>
              <li>Tasks you have sent back, or accepted while their agent still has something to do, have a solid circle as
                  well: solid waits for an agent, an outline waits for you.</li>
              <li>The amber can be changed as <code>idea</code> among the colours in
                  <code>.claude-grid/board.json</code>.</li>
            </ul>
            <h3>1.6.0</h3>
            <ul>
              <li>New: paste a screenshot into the text fields of the task board, with <code>Cmd+V</code> or
                  <code>Ctrl+V</code>: into a new idea, an edit, a message to an agent or your own answer to a question. It
                  appears below the text, where a click enlarges it and the cross removes it. The agent is told to look at
                  it.</li>
              <li>The pictures are files in <code>.claude-grid/pictures/</code>, beside the task list. One is deleted when no
                  task, message or draft has it any more; what is in the archive stays.</li>
              <li>An idea needs a few words now, since they are its title.</li>
            </ul>
            <h3>1.5.0</h3>
            <ul>
              <li>New: you decide what happens when you accept a task, with "When you accept" at the top of the board. Its agent
                  can commit the changes, merge its pull request or carry out a prompt of yours, for example
                  <code>/submit</code>, and the task goes to the archive once that is done. Until you choose something, a
                  task is only archived, as before.</li>
              <li>With pull requests, every agent works in a git worktree and on a branch of its own. A task that builds on
                  another one then waits until you have accepted that.</li>
              <li>New: change how many agents may work at the same time right on the board, with − and + at its top. It is the
                  same limit as in the tool window's menu.</li>
              <li><code>/</code> in the text fields of the board also suggests the skills and commands of your plugins and
                  those of your claude.ai account.</li>
              <li>A task that auto mode goes past, for example because you have stopped its agent, has a red pause sign instead
                  of a number and says why it waits.</li>
              <li>Fixed: with several questions, an answer you typed only counted after Enter. Now it counts as soon as it is
                  there, and a single question has a button to send it.</li>
            </ul>
            <h3>1.4.1</h3>
            <ul>
              <li>Fixed: a message to an agent could get lost if something was open in its pane, for example the transcript or
                  a picker. Its task then stayed at work forever and held up all others. Now a message only counts as sent
                  once Claude has confirmed it. Otherwise Claude is started again in the same conversation and gets the
                  message then, unless you are in that pane.</li>
              <li>If a message does not arrive at all, the board says so and keeps it, also after a restart of the IDE, and
                  the next task begins. What the agent has reported before stays until it has your message.</li>
              <li>Agents and tools that send a message to a session can see whether it has arrived.</li>
            </ul>
            <h3>1.4.0</h3>
            <ul>
              <li>New: a question no longer holds up all other tasks in auto mode. If you do not answer within two minutes, the
                  agent takes the choice it recommends if that is easy to undo, or its task is set aside and the next one
                  begins. You can still answer on the board, and your answer goes out before anything new starts.</li>
              <li>What Claude wants to be allowed is turned down after the same time, so that a prompt in a pane does not stop
                  auto mode either. While you are typing an answer, or if you have chosen to decide in the pane, nothing is
                  set aside.</li>
              <li>An agent that stops names the files it has changed but not committed, and new agents are told to leave them
                  alone.</li>
              <li>Fixed: a question that went back to its pane could lose its text on the board.</li>
            </ul>
            <h3>1.3.0</h3>
            <ul>
              <li>New: you decide in which order approved tasks start. Drag them on the task board, or move them with
                  Alt+Up and Alt+Down. Auto mode takes them in this order, no longer in that of the file.</li>
              <li>New: Claude finds out which tasks depend on each other. A task that builds on another one waits until
                  that is done, and two tasks that change the same files are not worked on at the same time. The board
                  shows the reason, and one click removes it.</li>
              <li>For that, a short run of Claude that only reads your project starts after you have approved a task. Switch
                  it off with "Find Tasks That Depend on Each Other" in the tool window's menu.</li>
            </ul>
            <h3>1.2.1</h3>
            <ul>
              <li>A task you send back is among the approved ones again and no longer starts at once. "Start" sends your
                  message to its agent; in auto mode that happens by itself as soon as an agent is free, before new
                  tasks.</li>
            </ul>
            <h3>1.2.0</h3>
            <ul>
              <li>New: agents show you their result as slides on the task board, with pictures, films and sounds, also from
                  before the change. "How Agents Report…" in the tool window's menu lets each project say what a report has
                  to show.</li>
              <li>New: send tasks back while all agents are busy. They wait under "Sent back" and go out by themselves as soon
                  as an agent is free, in your order and before new tasks. "Take back" lets you change your message.</li>
              <li>Auto mode goes on after a restart or a crash of the IDE, and agents that were interrupted continue in their
                  old session.</li>
              <li>What the board remembers, such as approvals, is saved at once and no longer gets lost in a crash.</li>
            </ul>
            <h3>1.1.0</h3>
            <ul>
              <li>New: auto mode for the task board. Switch it on at the top of the board, and approved tasks start by
                  themselves as soon as an agent is free, up to the limit you have set. Off by default, per project.</li>
              <li>A task you stop or put back waits until you start it yourself, and auto mode switches itself off when an
                  error stops an agent, for example a usage limit.</li>
            </ul>
            <h3>1.0.1</h3>
            <ul>
              <li>The switch between grid and board is always in the title bar. Choose Both or Board there to switch the
                  task board on; the tool window's menu is only needed to switch it off completely.</li>
              <li>In a very narrow tool window the title bar no longer cuts off the switch.</li>
            </ul>
            <h3>1.0.0</h3>
            <ul>
              <li>New: a task board beside the panes. Write down ideas and approve them; Claude works on them in the
                  panes, and you accept the result or send it back with what is missing. Off by default: switch on
                  "Task Board" in the tool window's menu, per project.</li>
              <li>A switch in the title bar shows the grid, the board or both.</li>
              <li>Claude's questions are answered on the board, with one click or in your own words.</li>
              <li>Board and panes belong together: pointing at a task lights up its pane, a click brings it to the
                  front, and going to a pane opens its task.</li>
              <li>While you do not see the board, a notification and a mark on the icon tell you that a task waits.</li>
              <li>The tasks are a Markdown file in your project, <code>.claude-grid/TASKS.md</code>, which you can also
                  edit by hand. An approval only counts on the computer where you gave it, so a repository cannot
                  start an agent.</li>
              <li>Categories can have a note that every agent gets with its task, finished tasks can have buttons with
                  prompts of your own, and <code>/</code> suggests your skills.</li>
            </ul>
            <h3>0.9.0</h3>
            <ul>
              <li>Agents can continue closed sessions: they find one by its name or report and reopen it with a new prompt.
                  Claude resumes the old conversation, so it still knows what it did. This also works for sessions you
                  started yourself; Claude asks you before it reopens one, unless you allow it for good.</li>
            </ul>
            <h3>0.8.0</h3>
            <ul>
              <li>Agents can work in parallel: a caller that sets <code>parallel</code> starts a session next to active
                  ones. Without it, one task still runs at a time.</li>
              <li>You set how many sessions agents may have active at once, under "Sessions Agents Can Run at Once" in the
                  tool window's menu (3 by default, 1 rules out parallel work). Sessions you open yourself do not
                  count. A change takes effect at once.</li>
              <li>Agents and connected tools can see the limit and how many more sessions can start.</li>
              <li>The menu entry "Let Agents Control the Grid" shows a check mark while it is on, instead of an icon
                  that covered its text.</li>
            </ul>
            <h3>0.7.0</h3>
            <ul>
              <li>Let agents control the grid: Claude can open sessions for a list of tasks, wait for their results and
                  send follow-ups, through a built-in MCP server. One task runs at a time; a finished session moves to
                  the dock.</li>
              <li>Off by default: switch it on per project with the robot button in the toolbar, which is green while
                  it is on.</li>
              <li>Connect a tool outside the grid, such as a pipeline or a dashboard, from the tool window's menu. It can
                  start sessions and follow the status of all sessions live.</li>
            </ul>
            <h3>0.6.0</h3>
            <ul>
              <li>Star a session as a favorite: a star button in the pane header (or the dock chip's context menu)
                  highlights the pane and shows a star on its dock chip and in the closed lists. The mark is kept
                  across restarts, reloads and close/reopen.</li>
              <li>Sessions closed without a conversation (opened and closed, or closed right after
                  <code>/clear</code>) no longer show up in the recently closed list. Empty entries left by earlier
                  versions are removed.</li>
              <li>Starting, reloading or reopening a session no longer reports an IDE error.</li>
            </ul>
            <h3>0.5.1</h3>
            <ul>
              <li>Windows: resuming, reloading and reopening a session now works in PowerShell (including Windows
                  PowerShell 5.1) and cmd terminals.</li>
            </ul>
            <h3>0.5.0</h3>
            <ul>
              <li>The recently closed list keeps 1000 sessions instead of 20.</li>
              <li>The resume menu shows the newest 20; the new "All Closed Sessions" entry opens the full list,
                  grouped by day, where you can type to filter.</li>
            </ul>
            <h3>0.4.0</h3>
            <ul>
              <li>Mark a session as done: a check button in the pane header (or <code>Ctrl+Alt+Shift+D</code>) puts a
                  green check on the pane, its dock chip and its entry in the recently closed list. The mark is kept
                  across restarts, reloads and close/reopen.</li>
              <li>Session names are larger, so they read as a heading above the terminal.</li>
            </ul>
            <h3>0.3.4</h3>
            <ul>
              <li>Reload no longer uses internal IDE API to stop Claude.</li>
            </ul>
            <h3>0.3.3</h3>
            <ul>
              <li>After <code>/clear</code> or <code>/resume</code> a pane no longer keeps the old conversation's title;
                  it shows a default name until Claude titles the new conversation.</li>
              <li>Pane names are easier to read; the focused pane's name is bold.</li>
            </ul>
            <h3>0.3.2</h3>
            <ul>
              <li>Fix Remote Control staying linked to the old session after a reload: Claude now shuts down cleanly
                  before it is restarted.</li>
            </ul>
            <h3>0.3.1</h3>
            <ul>
              <li>Reorder panes: drag a pane's header onto another pane, or move the focused pane with
                  Ctrl+Alt+Shift+. and Ctrl+Alt+Shift+, (also inside the terminal).</li>
              <li>Fix restart, reload and reopen resuming the wrong conversation (or showing Claude's picker) after
                  /resume, Claude's picker or /clear inside a pane. Panes now follow the conversation they really show.</li>
            </ul>
            <h3>0.3.0</h3>
            <ul>
              <li>Reload a session to pick up changed settings or MCP servers: Claude restarts and resumes the same conversation.
                  Available from the pane header, the toolbar and the dock chip menu.</li>
            </ul>
            <h3>0.2.1</h3>
            <ul>
              <li>Fix the empty grid showing "Nothing to show" instead of the New session / Recently closed screen.</li>
            </ul>
            <h3>0.2.0</h3>
            <ul>
              <li>Minimize sessions to a dock below the grid: they keep running and come back instantly, without resuming.</li>
              <li>Dock chips show a spinner while Claude works and a dot when it finished while minimized.</li>
              <li>Minimized sessions stay minimized across IDE restarts and only resume when restored.</li>
            </ul>
            <h3>0.1.0</h3>
            <ul>
              <li>First release: Claude Code sessions tiled in columns, rows or a grid in a sidebar tool window.</li>
              <li>Automatic pane names from Claude's conversation title.</li>
              <li>Restore and resume sessions after an IDE restart; reopen recently closed sessions.</li>
            </ul>
        """.trimIndent()
    }
    // Secrets come from environment variables (locally or GitHub Actions secrets), never from the repo.
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
    publishing {
        token = providers.environmentVariable("PUBLISH_TOKEN")
    }
    pluginVerification {
        ides {
            val localPath = providers.gradleProperty("platformLocalPath").orNull
            if (localPath.isNullOrBlank()) recommended() else local(file(localPath))
        }
    }
}
