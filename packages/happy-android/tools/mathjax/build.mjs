// Run from a scratch directory containing the pinned pnpm dependencies (see README.md).
import fs from 'node:fs';
import {createRequire} from 'node:module';
import {resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import {gzipSync} from 'node:zlib';

const require = createRequire(resolve('package.json'));
const {build} = require('esbuild');
const {transform} = require('@babel/standalone');
const input = fileURLToPath(new URL('./entry.mjs', import.meta.url));
const {outputFiles: [bundle]} = await build({
    stdin: {contents: fs.readFileSync(input, 'utf8'), resolveDir: process.cwd(), sourcefile: 'entry.mjs'},
    bundle: true, minify: true, target: 'es2020', format: 'iife', write: false,
});
const output = transform(bundle.text, {
    presets: [['env', {targets: {ie: '11'}, modules: false}]],
    compact: true, minified: true, comments: true,
}).code;
fs.writeFileSync(new URL('../../app/src/main/assets/mathjax/mathjax-es5.gz.bin', import.meta.url), gzipSync(output, {level: 9}));