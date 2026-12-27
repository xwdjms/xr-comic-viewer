# Third-party notices

This project incorporates or adapts the following third-party works.

## Ciallo-Reader

- Project: https://github.com/roxycon-dev/Ciallo-Reader
- License: MIT
- Used for: architecture reference for Venera-compatible JavaScript source support, including a simplified `JsHtmlStore`, the QuickJS async lifecycle settlement helper, bridge conversions, chapter-map normalization and import preview concepts.

The relevant adaptation files in this project include:

- `app/src/main/java/com/jmviewer/source/JsHtmlStore.kt`
- `app/src/main/java/com/jmviewer/source/QuickJsAsyncLifecycle.kt`
- `app/src/main/java/com/jmviewer/source/JsHost.kt`
- `app/src/main/java/com/jmviewer/source/VeneraJsRuntime.kt`
- `app/src/main/assets/venera/xr_bridge.js`

## Venera JavaScript runtime (`_venera_.js`)

- Project: https://github.com/venera-app/venera-configs
- File: `_venera_.js`
- License: GNU General Public License v3.0 — https://www.gnu.org/licenses/gpl-3.0.txt
- Bundled unmodified at `app/src/main/assets/venera/_venera_.js` to provide the Venera source API definitions. Copyright and license remain with the original authors. Redistribution must comply with GPL-3.0.
- `app/src/main/assets/rules/ykmh.js` is the community YKMH rule from the same `venera-app/venera-configs` repository, bundled as the removable default rule. Copyright and license remain with its original authors.
- `app/src/main/assets/rules/kanman.js`, `acqq.js`, `mkzhan.js`, and `zymk.js` come from the public `token1008/venera-cn-64bit` repository (`sources-direct`); `comick.js` comes from `venera-app/venera-configs`. All six rules remain removable/replaceable and their copyright/licenses remain with their original authors.

## SHARP / QNN model weights

- The five precompiled V81 SHARP weights (`pe.bin`, `ie.bin`, `rest_a.bin`, `rest_b.bin`, `rest_c.bin`) come from the operator-provided build artifacts of the original JM/PICO SHARP project. They are stored as chunked files under `model-parts/v81/` and merged into `app/build/generated/bundledModels/assets/models/v81/` at build time so they can be packaged inside the APK without exceeding GitHub's file-size limit. They are bundled only to avoid a runtime model download. Their upstream licensing terms remain applicable.

## Yomari

- Project: https://github.com/aaa0820/yomari
- License: MIT
- Used as a research reference only; no source code copied.

## Other dependencies

Directly declared runtime dependencies and their licenses:

- quickjs-kt (`io.github.dokar3:quickjs-kt`) — see upstream repository and the native QuickJS license notices.
- jsoup (`org.jsoup:jsoup`) — MIT.
- OkHttp (`com.squareup.okhttp3:okhttp`) — Apache-2.0.
- Coil (`io.coil-kt:coil-compose`) — Apache-2.0.
- Kotlinx Serialization / Coroutines, AndroidX / Compose, PICO Spatial SDK, ONNX Runtime / QNN libraries — their respective upstream licenses apply.
