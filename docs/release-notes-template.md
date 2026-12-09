# Release notes template

Every release body uses this skeleton, in this order. Empty sections are deleted,
sections; V8 switched to prose topic sections with no install or checksum

```markdown
# GitRehub V<n>
<One sentence: the single most important thing in this release.>

## New
- <Result first, one line per item.>

## Fixed
- <Result first, one line per item.>

## Changed
- <Behaviour changes that are neither new nor a fix. Delete the section if empty.>

## Install
Download `GitRehub_V<n>.apk` below and sideload it. Android 8.0 (API 26) or newer.

## Checksum
SHA-256: `<64-hex digest of the uploaded asset>`
```

## Rules

1. Title inside the body is `# GitRehub V<n>` with a plain integer version, and
   the release title is the same (`GitRehub V<n>`, never a bare `V<n>`).
2. Section order is fixed: New → Fixed → Changed → Install → Checksum.
3. One line per item, result first (`Fixed private-repository downloads returning 404`),
   no build-internal detail the reader cannot act on.
4. `## Install` always states the version floor (here: Android 8.0 / API 26).
5. `## Checksum` always carries the SHA-256 of the asset as uploaded.
6. No screenshots or images in the release body; put them in the repository if needed.
7. Body text is English. One item per line, plain words — no marketing phrasing.
8. Beta releases: title suffix ` (beta test)` and `--prerelease`.
