import {mathjax} from '@mathjax/src/mjs/mathjax.js';
import {TeX} from '@mathjax/src/mjs/input/tex.js';
import {SVG} from '@mathjax/src/mjs/output/svg.js';
import {liteAdaptor} from '@mathjax/src/mjs/adaptors/liteAdaptor.js';
import {RegisterHTMLHandler} from '@mathjax/src/mjs/handlers/html.js';
import '@mathjax/src/mjs/input/tex/ams/AmsConfiguration.js';

const adaptor = liteAdaptor();
RegisterHTMLHandler(adaptor);
const document = mathjax.document('', {
    InputJax: new TeX({packages: ['base', 'ams'], maxBuffer: 2048, maxMacros: 256}),
    OutputJax: new SVG({fontCache: 'none'}),
});

// Return only vector geometry. Drop metadata, styles, and all references,
// and refuse error nodes, HTML, images, links and platform font fallbacks.
const tags = new Set(['svg', 'g', 'path', 'rect', 'line', 'polygon', 'polyline', 'circle', 'ellipse']);
const numbers = /^[A-Za-z0-9 .,+%()\-]+$/;
const attributes = new Set(['viewBox', 'width', 'height', 'x', 'y', 'x1', 'y1', 'x2', 'y2', 'cx', 'cy', 'rx', 'ry', 'r', 'd', 'points', 'transform', 'stroke-width']);
function vectors(node, depth = 0) {
    const tag = adaptor.kind(node);
    if (depth > 60 || !tags.has(tag) || adaptor.getAttribute(node, 'data-mml-node') === 'merror') throw Error('Unsupported SVG');
    const attrs = adaptor.allAttributes(node)
        // The root viewport comes from Compose, not MathJax's browser `ex` lengths.
        .filter(({name, value}) => attributes.has(name) && numbers.test(value) && (depth > 0 || (name !== 'width' && name !== 'height')))
        .map(({name, value}) => ` ${name}="${value}"`).join('');
    const geometry = adaptor.childNodes(node).map(child => vectors(child, depth + 1)).join('');
    const root = depth === 0 ? ' xmlns="http://www.w3.org/2000/svg"' : '';
    return `<${tag}${root}${attrs}>${geometry}</${tag}>`;
}

globalThis.typesetMath = (latex, display) => {
    const container = document.convert(latex, {display, em: 16, ex: 8});
    const svg = adaptor.firstChild(container);
    if (!svg || adaptor.kind(svg) !== 'svg') throw Error('No SVG');
    return vectors(svg);
};