[![License: GPL v3](https://img.shields.io/badge/License-GPL%20v3-blue.svg)](https://www.gnu.org/licenses/gpl-3.0)
[![Releases](https://img.shields.io/github/release/busybin/gitrehub.svg)](https://github.com/busybin/gitrehub/releases/latest)

# GitRehub

An open-source GitHub client for Android with a Material 3 / Jetpack Compose interface.

Not affiliated with GitHub, Inc. GitRehub is an independent client for the public GitHub API; the
GitHub name refers only to the service, and no GitHub artwork or logo is bundled.

## Features

**Interface**

Ten colour themes (GitHub, Follow wallpaper, One Dark, Dracula, Nord, Catppuccin, Solarized, Gruvbox, Tokyo Night, AMOLED), four font sizes, and sliders for density and line height. The UI is dark only.

One activity hosts the whole UI. Phones get a navigation drawer and a bottom bar; tablets get a navigation rail and two-pane layouts.

Keyboard shortcuts: `Ctrl+K` for search, `Ctrl+1..5` for the main tabs, `Ctrl+,` for settings, `Esc` to go back. Predictive back is supported. Eight languages, switchable in the app.

**Activity feed**

One merged stream of three sources: events you received, your own activity, and what other people did to your repositories.

Filters cover event type, time range, source, read state, ordering, author, repository, a keyword block-list, and hiding bots. They persist across restarts. "Mark all as read" is shared with the notifications screen.

**Repositories**

READMEs render with a section outline, badge and SVG images, and in-page anchors.

Code browsing has line numbers, in-file search, a wrap toggle, find-file, in-repository code search, per-file history and commit diffs. Branches, tags and releases are covered, with downloadable assets and a release editor that can draft a release, generate notes and compare it against the previous one. Contributors and stargazers are listed.

Maintainer insights show 14-day views and clones, referrers, popular paths, Dependabot alerts and stale issues. A "since your last visit" block on the repository screen lists new commits, issue activity and releases.

Labels and milestones can be managed in the app; topics, description and homepage can be edited; watch levels are selectable.

**README translation**

Two engines, both optional:

- **On device** runs Bergamot (via [Foxlet](https://github.com/yinvoke/foxlet-translate)); after a one-time model download, translation happens offline and no text leaves the phone. Requires a 64-bit device on Android 9 or newer, and reports itself unavailable elsewhere.
- **Custom service** talks to any OpenAI-compatible endpoint you configure (base URL, model, API key).

Translation runs per text block with a local cache, so re-reading a repository costs nothing. Long READMEs are translated in batches and the page keeps its scroll position.

**Issues and pull requests**

Issues and pull requests get native pages: the timeline of state changes and comments, labels, assignees, milestones, reactions, lock, edit, and close/reopen.

Pull request review covers per-file diffs, line comments, approve or request changes, resolving conversations, marking files as viewed, a checks summary, updating the branch, a draft toggle and auto-merge.

Issue templates are supported, along with bulk triage (close/reopen, add a label, assign) and print or PDF export. Discussions have categories, comments and accepted answers.

**Gists**

Browse your gists, secret ones included, and anyone's public gists. Create, edit and delete them; comments, revision history and star are available too.

**Search and My Work**

Search repositories, users, issues, pull requests and code; keep saved searches and pinned repositories.

My Work lists issues assigned to you, review requests, mentions, and your own issues and pull requests.

**Notifications**

Filter by type, repository, reason and time, with custom swipe actions and mark-all-as-read.

From the notification shade you can mark threads done (unsubscribe) or reply inline. Quiet hours and per-reason channels are configurable.

**Offline**

An OkHttp disk cache keeps browsed screens open without a network.

A whole repository can be saved: metadata, the rendered README, text files and optionally issues and pull requests. Saved packs refresh when the default branch moves, and the Saved screen shows a per-account quota.

Individual issues and pull requests can be saved for offline reading. Those copies are deleted when the account signs out.

**Accounts and data**

Sign in with an access token, or with the OAuth device flow if you supply your own OAuth app. Multiple accounts are supported with switching, and the profile can be edited.

The app checks GitHub Releases for updates, manually or with an opt-in automatic check.

No ads, no trackers, and no Google Play Services.

## Install

Download the APK from [Releases](https://github.com/busybin/gitrehub/releases/latest) and sideload it. Android 8.0 (API 26) or newer is required.

## Build

Gradle 9.8.1, AGP 9.4.0, `compileSdk 37`, `targetSdk 36`, `minSdk 26`, Java 17.

```sh
./gradlew assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest  # JVM tests
```

The repository ships no OAuth credentials, and plain access-token login needs none. Device-code login requires your own GitHub OAuth App with *Enable Device Flow* ticked and the redirect URL whitelisted. Pass the client id to the build through the environment, never through the working tree:

```sh
GITHUB_CLIENT_ID=… OAUTH_REDIRECT_URL=gitrehub://login ./gradlew assembleRelease
```

A client secret is never compiled into the APK, because anything shipped can be extracted.

### Versioning

`versionName` and `versionCode` are the same plain number (`1`, `2`, …), and the release tag uses that number too.

## Issues

Report bugs and feature requests at <https://github.com/busybin/gitrehub/issues>.

## License

GitRehub is free software under the GNU General Public License v3.0; see [LICENSE](LICENSE) for the full text. Bundled third-party components and their licenses are listed in [THIRD-PARTY.md](THIRD-PARTY.md).

GitRehub is a maintained successor of [FastHub-RE](https://github.com/LightDestory/FastHub-RE) (GPL-3.0), which descends from [FastHub](https://github.com/k0shk0sh/FastHub) through [FastHub-Libre](https://github.com/thermatk/FastHub-Libre) and [zero's Kotlin port](https://github.com/zeromake/FastHub). The data layer and the user interface have since been rewritten; copyright of the original code remains with its authors.
