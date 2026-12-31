# Development

## Build and run

You need a JDK to start Gradle. It downloads the rest by itself, also JDK 25 and Node.js.

```bash
./gradlew runIde         # a separate IDE with the plugin
./gradlew test           # the tests
./gradlew buildPlugin    # the zip, in build/distributions/
./gradlew verifyPlugin   # is it compatible with the IDEs it is for?
```

By default the build downloads the IntelliJ IDEA of `platformVersion`. To use one that is installed, put this into `~/.gradle/gradle.properties`:

```properties
platformLocalPath=/path/to/IDE.app
```

The page of the task board is a small React app in `board/`. To work on it alone, in a normal browser and with invented tasks:

```bash
cd board && npm ci && npm run dev
```

`?look=light` shows it in the light theme, `?empty` without tasks, `?rare` with what is seldom there, `?auto` in auto mode, and with `?quiet` nothing happens by itself.

## Where to find what

| Place | What is there |
| --- | --- |
| `src/main/kotlin/dev/claudegrid/session/` | The sessions: start, resume, close, and which conversation a pane is in |
| `…/ui/` | The tool window: grid, panes, dock, the switch in the title bar |
| `…/board/` | The task board: the list, the order, auto mode, what agents are told |
| `…/api/` | The MCP server and the hooks that report what Claude is doing |
| `…/state/` | What is remembered per project |
| `…/compat/` | The only places that touch the experimental API of the terminal and the IDE's browser |
| `board/` | The page of the board |
| `docs/` | This documentation, and the [texts for the Marketplace](marketplace/README.md) |

How it all works together, and why it is the way it is: [`CLAUDE.md`](../CLAUDE.md), and [`.claude/rules/`](../.claude/rules) for the board and the MCP server. They are written for Claude Code, but are just as useful to read yourself.

## Contribute

- [Report a problem or an idea](https://github.com/Satttoshi/claude-grid-jetbrains-plugin/issues).
- One pull request per change, into `main`. Its title and the commits follow [Conventional Commits](https://www.conventionalcommits.org/).
- Run `./gradlew buildPlugin test` before you open it.

## Releasing

1. Bump `pluginVersion` in `gradle.properties` and add change notes in `build.gradle.kts`.
2. Commit, push, and publish a GitHub release (tag `vX.Y.Z`). Its text is the full changelog: the change notes of every version since the last published one.
3. The `Release` workflow signs the plugin, uploads it to the Marketplace, and attaches the signed zip to the release. It needs the repository secrets `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`, and `PUBLISH_TOKEN`.
4. If `docs/marketplace/getting-started.html` or the pictures have changed, update them [on the Marketplace](marketplace/README.md).
