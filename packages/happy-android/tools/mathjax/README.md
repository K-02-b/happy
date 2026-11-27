# Offline Markdown math

Android uses the official MathJax 4.1.3 TeX input and SVG output (Apache-2.0),
with the bundled MathJax New Computer Modern 4.1.3 vector font. The packaged
asset is roughly 500 KiB compressed. The runtime and SVG renderer are the
Maven Central artifacts Rhino 1.9.2 (MPL-2.0) and AndroidSVG 1.4 (Apache-2.0);
neither adds a native library or a startup initializer.

The runtime runs only our bundled script, in interpreted mode with Java
access disabled. LaTeX is passed as a string to the engine, not interpolated
into executable source. Only the base and AMS packages are loaded. Kotlin
bounds the formula, nesting and computation and admits only math commands;
the adapter sends AndroidSVG only finite, bounded SVG geometry without links,
styles, file references, images, or HTML. No typesetting requires a WebView
or internet access. Unsupported, oversized and malformed formulas stay as
source. Display equations can scroll sideways; inline formulas wider than
their column remain selectable source.

The checked-in generated asset can be rebuilt with Node and pnpm. In a
scratch directory outside the workspace package graph, make a private
`package.json` and run:

```sh
pnpm add -E @mathjax/src@4.1.3 @mathjax/mathjax-newcm-font@4.1.3 esbuild@0.28.2 @babel/standalone@7.29.7
node /absolute/path/to/happy/packages/happy-android/tools/mathjax/build.mjs
```

The v4 output is transpiled for Rhino 1.9.2's interpreter (class syntax is
not supported there). Android builds consume the asset as-is and do not
invoke Node. Update the asset and third-party notices together when changing
dependencies. The notice shipped with the asset links the exact MPL source.

## Debug build diagnostics

In Settings, near Version, open **Math rendering diagnostics**. Debug builds
show the source until **Try live math rendering** is enabled; this opt-in
resets on every new process so a restart can recover a restored chat. Release
and preview builds still render by default. **Run offline test** renders four
built-in examples through the same bounded worker-side renderer without
enabling chat renderings. **Copy diagnostics** copies only the build, Android
API, opt-in state, self-test count or interrupted stage, and the last safe
renderer failure category. On Android 11 and later it may also include a
recent system exit category for the main process (from any cause). It never
reads a crash trace or includes message contents, links or formula source.