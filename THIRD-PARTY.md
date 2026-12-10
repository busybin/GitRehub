# Third-party components

GitRehub is distributed under the GNU General Public License, version 3.0 only (see `LICENSE`).
The components below are included or bundled and remain under their own licenses.

## Libraries (via Gradle)

| Component | License |
| --- | --- |
| AndroidX / Material Components | Apache-2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | Apache-2.0 |
| OkHttp, Okio | Apache-2.0 |
| Coil | Apache-2.0 |
| HtmlSpanner | Apache-2.0 |
| commonmark-java | BSD-2-Clause |
| HtmlCleaner | BSD-2-Clause |
| MMKV | BSD-3-Clause |
| BetterLinkMovementExtended | Apache-2.0 |
| Foxlet Translate 0.5.0 (vendored AAR, `app/libs/foxlet-v0.5.0.aar`) | MIT |

The app has no in-app license screen; each library's license text ships with its
upstream project (identifiable by the names above), and this app's own GPL-3.0 text
ships in the repository root as `LICENSE`.

## Bundled assets

| Asset | Origin | License |
| --- | --- | --- |
| `assets/fonts/app_font.ttf` | Roboto (Google) | Apache-2.0 |
| `assets/emojis.json` | gemoji | MIT |
| Vector icons | Material Symbols (Google) | Apache-2.0 |
| `libs/foxlet-v0.5.0.aar` (`libfoxlet.so`, `libc++_shared.so`) | [Foxlet Translate](https://github.com/yinvoke/foxlet-translate) 0.5.0, Bergamot engine | MIT; bundled C++ runtime under the LLVM Apache-2.0-with-LLVM-exception |
