import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {test} from 'node:test';
import vm from 'node:vm';
import {gunzipSync} from 'node:zlib';

const asset = new URL('../../app/src/main/assets/mathjax/mathjax-es5.gz.bin', import.meta.url);
const bundle = gunzipSync(readFileSync(asset), {maxOutputLength: 2 * 1024 * 1024}).toString('utf8');
const engine = vm.createContext();
vm.runInContext(bundle, engine, {timeout: 3000});

// Same fixed entry and bounded string/result protocol used by the offline WebView.
function webCall(tex, display) {
    return vm.runInContext(`(() => {
        if (typeof globalThis.typesetMath !== 'function') return 'not-ready';
        try {
            const svg = globalThis.typesetMath(${JSON.stringify(tex)},${display});
            return typeof svg === 'string' && svg.length <= 192000 ? 'ok:' + svg : 'large';
        } catch (_) { return 'bad'; }
    })()`, engine, {timeout: 2000});
}

const fixtures = [
    ['binomial in prose', String.raw`\binom{3}{2}=3`, false],
    ['display fraction', String.raw`\frac{3\times 2}{2}-1=2`, true],
    // https://help.luogu.com.cn/rules/academic/handbook/latex
    ['Luogu inline trigonometry', String.raw`x \cdot \sin(y)`, false],
    ['Luogu display summation', String.raw`H_n = \sum_{i = 1}^{n} \frac{1}{i}`, true],
    ['Luogu display matrix', String.raw`\begin{pmatrix} 1 & 8 & 4 \\ 7 & 9 & 2 \end{pmatrix}`, true],
];

for (const [name, tex, display] of fixtures) {
    test(name, () => {
        const result = webCall(tex, display);
        assert.match(result, /^ok:/);
        const svg = result.slice(3);
        assert.match(svg, /^<svg xmlns="http:\/\/www\.w3\.org\/2000\/svg" viewBox="[\d .-]+">/);
        assert.match(svg, /<path\b/);
        assert.ok(svg.length < 192_000);
        assert.doesNotMatch(svg, /<(?:foreignObject|img|text|style|a|script)\b|\bhref=/i);
    });
}

test('invalid TeX does not poison the next render', () => {
    assert.equal(webCall(String.raw`\frac{1}`, true), 'bad');
    assert.match(webCall('x^2', false), /^ok:<svg /);
});