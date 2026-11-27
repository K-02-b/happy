# Offline Markdown math

Android uses the official MathJax 4.1.3 TeX input and SVG output (Apache-2.0),
with the bundled MathJax New Computer Modern 4.1.3 vector font. The packaged
asset is roughly 500 KiB compressed. AndroidX JavaScriptEngine 1.1.1
and AndroidSVG 1.4 are Apache-2.0. They add no native library or startup
initializer. JavaScript normally runs in the WebView provider's isolated
service. Provider callbacks run in a private bound service in a separate
app process, so they do not run in the chat process. The worker starts no
account graph or tunnel and exposes no application bridge to JavaScript.

The preferred provider supports sandbox termination, a configurable heap cap
and large evaluations (needed by the 1.5 MiB uncompressed bundle). AndroidX
checks the installed WebView provider's advertised features at runtime. On
Android 9 or later, the worker may use one unattached WebView with its own
data directory if the isolate is unavailable. It loads an opaque local page
with a strict CSP and no networking, file/content access, bridge, navigation,
or page-supplied scripts. Both execute the same local bundle. We pass a
bounded, JSON-quoted formula to the fixed entry point, loading only base
and AMS. The adapter emits only vector
geometry, without links, CSS, file references, images or HTML. A single
isolate uses a 32 MiB requested heap cap and 192 kB return limit; connection,
boot and evaluation are timed, with cleanup and a retry delay on failure.
The WebView fallback has no adjustable V8 heap, but its code, numeric/vector
result and evaluation time are bounded and the worker is closed on timeout.
Only bounded bitmaps go to Compose. Unsupported, oversized and malformed
formulas stay as source. Display equations can scroll sideways; inline
formulas wider than their column remain selectable source.

The common `$…$` and `$$…$$` forms follow the syntax in the [Luogu LaTeX
handbook](https://help.luogu.com.cn/rules/academic/handbook/latex). We also
accept `\(…\)` and `\[…\]`; this is not full command-level compatibility
with Luogu's KaTeX renderer. From this directory, run
`node --test smoke.test.mjs` to exercise the checked-in bundle without
dependencies or network access.

The checked-in generated asset can be rebuilt with Node and pnpm. In a
scratch directory outside the workspace package graph, make a private
`package.json` and run:

```sh
pnpm add -E @mathjax/src@4.1.3 @mathjax/mathjax-newcm-font@4.1.3 esbuild@0.28.2 @babel/standalone@7.29.7
node /absolute/path/to/happy/packages/happy-android/tools/mathjax/build.mjs
```

The transpilation step preserves the previously shipped MathJax asset;
Android builds consume it as-is and do not invoke Node. Update the asset
and third-party notices together when changing dependencies.

## Debug build diagnostics

In Settings, near Version, open **Math rendering diagnostics**. Rendering
defaults to on. The Dev toggle is saved locally. A subsequent process can
enter recovery mode when the system reports a main-process crash since this
build last initialized math; it shows source until the user re-enables it.
**Run offline test** counts four built-in cases only after they paint visible
pixels. It does not change the setting. **Copy diagnostics** copies only the
build, Android API, toggle and renderer/backend state, self-test count or
interrupted stage, and the last safe renderer failure category. On Android
11 and later it may also include a
recent system exit category for the main process (from any cause or build).
It never reads a crash trace or includes message contents, links or formula source.