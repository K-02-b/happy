# Offline Markdown math

Android uses the official MathJax 4.1.3 TeX input and SVG output (Apache-2.0),
with the bundled MathJax New Computer Modern 4.1.3 vector font. The packaged
asset is roughly 500 KiB compressed. AndroidX JavaScriptEngine 1.1.1
and AndroidSVG 1.4 are Apache-2.0. They add no native library or startup
initializer. JavaScript runs in the WebView provider's isolated service,
not in the app process. Provider callbacks run in a private bound service
in a separate app process, so a failed provider or worker cannot take down
the chat process. The worker starts no account graph or tunnel. No embedded
browser or application bridge to JavaScript is used.

The provider must support sandbox termination, a configurable heap cap and
large evaluations (needed by the 1.5 MiB uncompressed bundle). The API is
available from Android 8, but AndroidX checks the installed WebView provider
and its advertised features at runtime. No WebView instance or internet
access is needed. We pass a bounded, JSON-quoted formula to the fixed
entry point, loading only base and AMS. The adapter emits only vector
geometry, without links, CSS, file references, images or HTML. A single
isolate uses a 32 MiB requested heap cap and 192 kB return limit; connection,
boot and evaluation are timed, with cleanup and a retry delay on failure.
Only bounded bitmaps go to Compose. Unsupported, oversized and malformed
formulas stay as source. Display equations can scroll sideways; inline
formulas wider than their column remain selectable source.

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

In Settings, near Version, open **Math rendering diagnostics**. Debug builds
show the source until **Try live math rendering** is enabled; this opt-in
resets on every new process so a restart can recover a restored chat. Release
and preview builds still render by default. **Run offline test** renders four
built-in examples through the same bounded worker-side renderer without
enabling chat renderings. **Copy diagnostics** copies only the build, Android
API, opt-in state, self-test count or interrupted stage, and the last safe
renderer failure category. On Android 11 and later it may also include a
recent system exit category for the main process (from any cause or build).
It never reads a crash trace or includes message contents, links or formula source.