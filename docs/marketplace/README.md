# Marketplace page

What to fill in on the [page of the plugin](https://plugins.jetbrains.com/plugin/36256-grid-for-claude-code), in the order of its **Overview** tab.

## Media

Upload these under **Plugin Screenshots**, in this order, and remove the old one. The first is the one people see first.

| | File | What it shows |
| --- | --- | --- |
| 1 | [`grid.png`](../images/grid.png) | Four sessions in a grid, one done, one a favorite, and the dock below |
| 2 | [`board.png`](../images/board.png) | Two sessions beside the task board, with tasks in every step |
| 3 | [`question.png`](../images/question.png) | An agent asks, and the answer is one click on the board |
| 4 | [`slides.png`](../images/slides.png) | A finished task with a picture from before and after |

![Four sessions in a grid](../images/grid.png)

![Two sessions beside the task board](../images/board.png)

![A question on the task board](../images/question.png)

![A result with before and after](../images/slides.png)

**Preview Video** can stay empty. If there is one some day: a YouTube link, shorter than five minutes.

## General Information

| Field | Value |
| --- | --- |
| Tags | `AI`, `Productivity`, `Tasks`, `Tools Integration`. Remove `Editor` and `Menu Components`: the plugin has nothing to do with either, and tags are what people filter by |
| License | MIT, as it is |
| Privacy Policy | Leave it empty. It is needed for plugins that collect personal data, and this one collects nothing |
| Source Code | `https://github.com/Satttoshi/claude-grid-jetbrains-plugin`, as it is |
| Copyright | `Copyright (c) 2026 Joshua Stolle` |
| Preserve changes from UI | Keep **Use data from plugin.xml**, so that every release brings its own description |
| Advertisements | Leave it empty |

## Description

**[description.html](description.html)** is the text. The build puts it into the plugin, so the page has it with the next release and nobody has to paste it. To have it there now, choose **Edit Section** and paste the content of the file.

Change it only in that file. The first sentence is also the text of the card in the search results, where about 120 characters are seen. Pictures belong under Media, not into the description.

## Getting Started

**[getting-started.html](getting-started.html)** is the text. This one is not part of the plugin: choose **Edit Section** and paste the content of the file, and do that again whenever it has changed.

## Contacts & Resources

| Field | Value |
| --- | --- |
| Documentation URL | `https://github.com/Satttoshi/claude-grid-jetbrains-plugin/tree/main/docs` |
| Bugtracker | `https://github.com/Satttoshi/claude-grid-jetbrains-plugin/issues` |
| Forum | Leave it empty, unless you switch on Discussions on GitHub. Then `https://github.com/Satttoshi/claude-grid-jetbrains-plugin/discussions` |

## The rest

- **Vendor Information** stays as it is.
- **Embeddables** has nothing to fill in. It offers a card and an install button for other web pages.
- **Technical Information**, Plugin Features: leave it empty. The IDE uses it to suggest plugins for file types and frameworks, and this one belongs to none.
- **Custom Pages**: not needed, the documentation is linked.
- **What's New** comes from `changeNotes` in `build.gradle.kts`, see [Releasing](../development.md#releasing).

## New screenshots

The pictures show the real plugin with an invented project. If you take new ones:

- all in the same shape, at least 1200 × 760. These have 2880 × 1800, which is a window of 1440 × 900 on a Retina display,
- the IDE in its default theme, with the window filling the whole picture,
- nothing personal: no real project, no path with your name, no notifications. The first lines of a new Claude session show the path of the project.
