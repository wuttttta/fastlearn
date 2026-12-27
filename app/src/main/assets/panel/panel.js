'use strict';
// Renders the streamed answer. The app calls panel.append() with raw Markdown as it arrives.
(function (root) {
  const mathCache = new Map();

  function tex(source, display) {
    const key = (display ? 'D' : 'I') + source;
    let html = mathCache.get(key);
    if (html === undefined) {
      html = root.katex.renderToString(source, { displayMode: display, throwOnError: false });
      mathCache.set(key, html);
    }
    return html;
  }

  // Inline math: \( \), \[ \], $$ $$ and $ $. For single dollars the usual rule keeps prices as text:
  // no space just inside the dollars, and no digit right after the closing one.
  function inlineMath(state, silent) {
    const src = state.src, start = state.pos;
    let open, close, display = false;
    if (src.startsWith('\\(', start)) { open = '\\('; close = '\\)'; }
    else if (src.startsWith('\\[', start)) { open = '\\['; close = '\\]'; display = true; }
    else if (src.startsWith('$$', start)) { open = close = '$$'; display = true; }
    else if (src[start] === '$') { open = close = '$'; }
    else return false;

    const from = start + open.length;
    let end = from;
    for (;;) {
      end = src.indexOf(close, end);
      if (end < 0 || end >= state.posMax) return false;
      if (close[0] === '$' && src[end - 1] === '\\') { end += 1; continue; }
      break;
    }
    const body = src.slice(from, end);
    if (!body.trim()) return false;
    if (open === '$' && (/^\s|\s$/.test(body) || /\d/.test(src[end + 1] || ''))) return false;

    if (!silent) {
      const token = state.push(display ? 'math_display' : 'math_inline', 'math', 0);
      token.content = body.trim();
    }
    state.pos = end + close.length;
    return true;
  }

  // Display math that starts a line, possibly over several lines.
  function blockMath(state, startLine, endLine, silent) {
    if (state.sCount[startLine] - state.blkIndent >= 4) return false;
    const pos = state.bMarks[startLine] + state.tShift[startLine];
    const open = state.src.slice(pos, pos + 2);
    const close = open === '$$' ? '$$' : open === '\\[' ? '\\]' : null;
    if (!close) return false;

    const lines = [];
    for (let line = startLine; line < endLine; line++) {
      const from = line === startLine ? pos + 2 : state.bMarks[line] + state.tShift[line];
      const text = state.src.slice(from, state.eMarks[line]);
      const at = text.indexOf(close);
      if (at < 0) { lines.push(text); continue; }
      if (text.slice(at + 2).trim()) return false; // text follows: leave it to the inline rule
      if (silent) return true;
      lines.push(text.slice(0, at));
      const token = state.push('math_display', 'math', 0);
      token.block = true;
      token.content = lines.join('\n').trim();
      token.map = [startLine, line + 1];
      state.line = line + 1;
      return true;
    }
    return false; // not closed yet, still streaming
  }

  function createRenderer() {
    // html:false escapes any HTML in the answer. Links and images stay plain text: nothing in an
    // answer can load or open anything.
    const md = root.markdownit({ html: false, linkify: false, breaks: false });
    md.disable(['link', 'image', 'autolink', 'reference']);
    md.inline.ruler.before('escape', 'math', inlineMath);
    md.block.ruler.before('fence', 'math', blockMath, { alt: ['paragraph', 'list', 'blockquote'] });
    md.renderer.rules.math_inline = (tokens, i) => tex(tokens[i].content, false);
    md.renderer.rules.math_display = (tokens, i) =>
      '<span class="math-block" style="display:block">' + tex(tokens[i].content, true) + '</span>';
    md.renderer.rules.table_open = () => '<div class="scroll"><table>';
    md.renderer.rules.table_close = () => '</table></div>';
    return (text) => md.render(text);
  }

  root.createRenderer = createRenderer;
  if (typeof document === 'undefined') return;

  let text = '', render = null, queued = false;
  function draw() {
    queued = false;
    render = render || createRenderer();
    document.getElementById('answer').innerHTML = render(text);
  }
  root.panel = {
    clear() {
      text = '';
      mathCache.clear();
      document.getElementById('answer').textContent = '';
      root.scrollTo(0, 0);
    },
    append(piece) {
      text += piece;
      if (!queued) { queued = true; root.requestAnimationFrame(draw); }
    },
    dark(on) { document.documentElement.classList.toggle('dark', on); }
  };
})(globalThis);
