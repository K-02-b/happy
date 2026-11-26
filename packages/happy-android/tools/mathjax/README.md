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