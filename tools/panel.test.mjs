// Checks the answer renderer. Run: node --test tools/panel.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const dir = new URL('../app/src/main/assets/panel/', import.meta.url);
const ctx = vm.createContext({});
for (const f of ['katex.min.js', 'markdown-it.min.js', 'panel.js']) {
  vm.runInContext(readFileSync(new URL(f, dir), 'utf8'), ctx, { filename: f });
}
const render = ctx.createRenderer();
const count = (html, s) => html.split(s).length - 1;

test('markdown and code', () => {
  const html = render('# T\n\n**b** `x<y`\n\n```js\nlet a = "$x$";\n```\n');
  assert.match(html, /<h1>T<\/h1>/);
  assert.match(html, /<strong>b<\/strong> <code>x&lt;y<\/code>/);
  assert.equal(count(html, 'class="katex"'), 0);
});

test('all math delimiters', () => {
  for (const s of ['a $x^2$ b', 'a \\(x^2\\) b', '$$x^2$$', '\\[x^2\\]', '$$\nx^2\n$$', '\\[\nx^2\n\\]', 'so\n$$\nx^2\n$$\nthen', '- item $$x^2$$ end']) {
    assert.equal(count(render(s), 'class="katex"'), 1, s);
  }
  assert.match(render('$$\nx\n$$'), /katex-display/);
});

test('prices are not math', () => {
  for (const s of ['It costs $5 and $10 more', 'from $5 to $10', '$5-$10', 'only $5']) {
    assert.equal(count(render(s), 'katex'), 0, s);
  }
});

test('bad math does not throw, and every prefix of a stream renders', () => {
  assert.match(render('$\\frac{1$'), /katex-error/);
  const s = 'Look:\n\n$$\n\\frac{a}{b}\n$$\n\n| a | b |\n|---|---|\n| 1 | $x$ |\n\n```py\nx=1\n```\n';
  for (let i = 0; i <= s.length; i++) render(s.slice(0, i));
});

test('nothing in an answer can load or open anything', () => {
  const html = render('<img src=x onerror=alert(1)> ![a](https://e.x/i.png) [b](https://e.x) <https://e.x> $\\href{https://e.x}{y}$ $\\includegraphics{https://e.x/i.png}$');
  assert.doesNotMatch(html, /<img|<a |<script/);
});
