package com.lemonai.hub

import org.json.JSONObject

object JsOrchestratorEngine {

    /**
     * Converts a rendered reply back to Markdown. Plain innerText drops the ``` fences,
     * and without them neither the ZIP packager nor the chat screen can find the code.
     */
    private val TO_MARKDOWN_JS = """
        function toMarkdown(root) {
            const BLOCK = /^(P|DIV|SECTION|ARTICLE|UL|OL|BLOCKQUOTE|RESPONSE-ELEMENT|MESSAGE-CONTENT|FIGURE|FORM|FIELDSET|HEADER|FOOTER|DL|DT|DD|DETAILS|SUMMARY|ASIDE)$/;
            const BLOCKS = 'p,div,section,article,ul,ol,blockquote,table,pre,h1,h2,h3,h4,h5,h6,figure,form,code-block,response-element';
            const CONTROLS = 'input[type="radio"],input[type="checkbox"],input[type="text"],input[type="number"],input:not([type]),textarea,select,[role="radio"],[role="checkbox"],[role="textbox"]';
            const pics = window.__limePics = window.__limePics || {};
            const drawn = new Set(), looks = new Map();
            const look = el => { let s = looks.get(el); if (!s) looks.set(el, s = getComputedStyle(el)); return s; };
            const esc = t => t.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/\s+/g, ' ').trim();
            const base = parseFloat(look(root).fontSize) || 16;

            // Text that only screen readers get, such as "ChatGPT said:", is on the page but not to be seen.
            function hidden(n) {
                if (n.hidden || n.hasAttribute('data-hide-from-message-actions')) return true;
                if (/(^|\s)(sr-only|cdk-visually-hidden|visually-hidden)(\s|$)/.test(n.getAttribute('class') || '')) return true;
                const s = look(n);
                if (s.display === 'none' || s.visibility === 'hidden') return true;
                if (s.position !== 'absolute' && s.position !== 'fixed') return false;
                const r = n.getBoundingClientRect();
                return r.width <= 1 && r.height <= 1 && (s.overflow !== 'visible' || s.clipPath !== 'none');
            }
            const shown = el => { for (let e = el; e && e !== root.parentElement; e = e.parentElement) if (hidden(e)) return false; return true; };
            const words = el => el.nodeType === 3 ? el.textContent.replace(/\s+/g, ' ')
                : el.nodeType !== 1 || /^(SVG|SCRIPT|STYLE|TEMPLATE|MAT-ICON)$/i.test(el.tagName) || hidden(el) ? ''
                : Array.from(el.childNodes).map(words).join(BLOCK.test(el.tagName) || /flex|grid/.test(look(el).display) ? ' ' : '');
            const wordsOf = el => words(el).replace(/\s+/g, ' ').trim();

            // ---- code
            function codeText(el) {
                const cm = el.matches('.cm-content') ? el : el.querySelector('.cm-content');
                if (cm) {
                    // The editor draws only the lines in view, but it knows all of them.
                    try {
                        const v = (cm.cmTile && cm.cmTile.root && cm.cmTile.root.view) || (cm.cmView && ((cm.cmView.rootView && cm.cmView.rootView.view) || cm.cmView.view));
                        const doc = v && v.state.doc.toString();
                        if (doc) return doc.replace(/\s+$/, '');
                    } catch (e) {}
                }
                const src = cm || el.querySelector('code') || el;
                return (src.innerText || src.textContent || '').replace(/\u00a0/g, ' ').replace(/\s+$/, '');
            }
            function codeLang(el) {
                const code = el.querySelector('code');
                const m = ((code && code.className) || '').match(/language-([\w+#.-]+)/);
                if (m) return m[1];
                const decoration = el.querySelector('.code-block-decoration span') || el.querySelector('.code-block-decoration');
                const labels = decoration ? [decoration] : Array.from(el.querySelectorAll('div,span')).filter(e => !e.children.length && !e.closest('code,button,.cm-editor'));
                for (const label of labels.slice(0, 4)) {
                    const t = (label.innerText || label.textContent || '').trim().split('\n')[0].toLowerCase();
                    if (/^[\w+#.-]{1,20}$/.test(t)) return t;
                }
                return '';
            }
            function fence(el) {
                const body = codeText(el);
                const mark = body.includes('```') ? '````' : '```';
                return '\n\n' + mark + codeLang(el) + '\n' + body + '\n' + mark + '\n\n';
            }

            // ---- formulas, as plain characters
            const TEX = { alpha:'α',beta:'β',gamma:'γ',delta:'δ',epsilon:'ε',varepsilon:'ε',zeta:'ζ',eta:'η',theta:'θ',lambda:'λ',mu:'μ',nu:'ν',xi:'ξ',pi:'π',rho:'ρ',sigma:'σ',tau:'τ',phi:'φ',varphi:'φ',chi:'χ',psi:'ψ',omega:'ω',
                Gamma:'Γ',Delta:'Δ',Theta:'Θ',Lambda:'Λ',Sigma:'Σ',Phi:'Φ',Psi:'Ψ',Omega:'Ω',Pi:'Π',times:'×',cdot:'·',div:'÷',pm:'±',mp:'∓',le:'≤',leq:'≤',ge:'≥',geq:'≥',ne:'≠',neq:'≠',approx:'≈',equiv:'≡',sim:'∼',propto:'∝',
                infty:'∞',sum:'∑',prod:'∏',int:'∫',partial:'∂',nabla:'∇',to:'→',rightarrow:'→',leftarrow:'←',Rightarrow:'⇒',Leftrightarrow:'⇔',implies:'⇒',iff:'⇔',in:'∈',notin:'∉',subset:'⊂',subseteq:'⊆',cup:'∪',cap:'∩',emptyset:'∅',
                forall:'∀',exists:'∃',land:'∧',lor:'∨',neg:'¬',angle:'∠',circ:'°',degree:'°',ldots:'…',cdots:'⋯',dots:'…',quad:'  ',qquad:'    ',therefore:'∴',because:'∵',perp:'⊥',parallel:'∥',langle:'⟨',rangle:'⟩',prime:'′' };
            const UP = '0⁰1¹2²3³4⁴5⁵6⁶7⁷8⁸9⁹+⁺-⁻=⁼(⁽)⁾nⁿiⁱxˣyʸaᵃbᵇcᶜdᵈkᵏmᵐtᵗ', DOWN = '0₀1₁2₂3₃4₄5₅6₆7₇8₈9₉+₊-₋=₌(₍)₎nₙiᵢjⱼkₖmₘxₓaₐtₜ';
            const small = (t, set, mark) => {
                const out = Array.from(t.trim(), c => { const i = set.indexOf(c); return i >= 0 && i % 2 === 0 ? set[i + 1] : null; });
                return out.length && !out.includes(null) ? out.join('') : mark + (t.trim().length > 1 ? '(' + t.trim() + ')' : t.trim());
            };
            function tex(src) {
                let t = src.replace(/\\(?:left|right|big|Big|bigg|Bigg|displaystyle|limits|,|;|!|:)(?![a-z])/g, m => /[,;:]$/.test(m) ? ' ' : '').replace(/\\(?:begin|end)\{[^}]*\}(?:\{[^}]*\})?/g, '');
                const one = a => /^[\w.\u0370-\u03ff]+$/.test(a.trim()) ? a.trim() : '(' + a.trim() + ')';
                for (let i = 0; i < 8; i++) {
                    const was = t;
                    t = t.replace(/\\(?:text|mathrm|mathbf|mathit|mathbb|mathcal|operatorname|textbf|boxed|bar|hat|vec|overline)\*?\{([^{}]*)\}/g, '$1')
                        .replace(/\\[dt]?frac\{([^{}]*)\}\{([^{}]*)\}/g, (m, a, b) => one(a) + '/' + one(b))
                        .replace(/\\sqrt\[([^\]]*)\]\{([^{}]*)\}/g, (m, a, b) => small(a, UP, '') + '√' + one(b)).replace(/\\sqrt\{([^{}]*)\}/g, (m, a) => '√' + one(a))
                        .replace(/\\([A-Za-z]+)(?![A-Za-z])/g, (m, a) => TEX[a] !== undefined ? TEX[a] : /^(?:frac|dfrac|tfrac|sqrt|text|mathrm|mathbf|mathit|mathbb|mathcal|operatorname|textbf|boxed|bar|hat|vec|overline)$/.test(a) ? m : a)
                        .replace(/\^\{([^{}]*)\}/g, (m, a) => small(a, UP, '^')).replace(/_\{([^{}]*)\}/g, (m, a) => small(a, DOWN, '_'))
                        .replace(/\^([\w′°*])/g, (m, a) => /[°′]/.test(a) ? a : small(a, UP, '^')).replace(/_(\w)/g, (m, a) => small(a, DOWN, '_'));
                    if (t === was) break;
                }
                return t.replace(/\\\\/g, '\n').replace(/\\([%$#&_{}|])/g, '\u0003$1').replace(/&/g, ' ').replace(/(^|[^\u0003])[{}]/g, '$1').replace(/\u0003/g, '').replace(/[ \t]+/g, ' ').trim();
            }
            function formula(n) {
                const box = n.closest('.math-block,.math-inline,[data-math]') || n;
                const note = n.querySelector('annotation[encoding="application/x-tex"]');
                const src = box.getAttribute('data-math') || (note && note.textContent) || '';
                const block = /math-block|katex-display/.test(n.className) || Boolean(n.closest('.katex-display,.math-block'));
                const t = src ? tex(src) : (n.innerText || '').replace(/\s+/g, ' ').trim();
                return block ? '\n\n' + t + '\n\n' : t.replace(/\n/g, ' ');
            }

            // ---- pictures. Only a number goes into the text, and the app fetches the picture by it.
            function picture(n, least) {
                const tag = n.tagName.toUpperCase();
                let src = '';
                if (tag === 'IMG') src = n.currentSrc || n.src || '';
                else if (tag !== 'SVG' && tag !== 'CANVAS') src = ((look(n).backgroundImage || '').match(/url\("?(.*?)"?\)/) || [])[1] || '';
                if (tag === 'IMG' && !src) return '';
                const r = n.getBoundingClientRect();
                const w = Math.round(r.width), h = Math.round(r.height);
                if (w < least || h < least) return '';
                const key = src || n;
                if (drawn.has(key)) return '';
                drawn.add(key);
                let id = Object.keys(pics).find(k => src ? pics[k].src === src : pics[k].el === n);
                if (!id) { id = String(Object.keys(pics).length + 1); pics[id] = { src: src }; }
                pics[id].el = n;
                const alt = (n.getAttribute('alt') || n.getAttribute('aria-label') || '').replace(/[\[\]()"\n<>]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 120);
                return '\n\n![' + alt + '](lime:' + id + ' "' + w + 'x' + h + '")\n\n';
            }
            const pictures = (n, least) => Array.from(n.querySelectorAll('img,canvas')).map(e => shown(e) ? picture(e, least) : '').join('');

            // ---- buttons and forms
            const CHROME = /^(copy|copied|copy code|edit|download|run|share|retry|regenerate|expand|collapse|show more|show less|sources?|read aloud|more|preview|code|save|undo|like|dislike)$/i;
            function answerButton(b) {
                if (!/^(BUTTON|A)$/.test(b.tagName) && b.getAttribute('role') !== 'button') return false;
                if (/^(radio|checkbox|tab|switch|option|menuitem|combobox)$/.test(b.getAttribute('role') || '')) return false;
                if (b.hasAttribute('aria-haspopup') || b.hasAttribute('aria-expanded') || b.closest('pre,code-block,.cm-editor,[role="toolbar"]') || !shown(b)) return false;
                const t = wordsOf(b);
                return t.length >= 2 && t.length <= 200 && !CHROME.test(t);
            }
            const buttonsIn = n => Array.from(n.querySelectorAll('button,[role="button"]')).filter(answerButton);
            const choices = labels => '\n\n<Elicitations>' + labels.map(t => '<Elicitation label="' + esc(t) + '"/>').join('') + '</Elicitations>\n\n';
            function buttonGroup(n) {
                const list = buttonsIn(n);
                if (list.length < 2 || n.querySelector(CONTROLS)) return '';
                const text = wordsOf(n).replace(/\s/g, '').length;
                if (text !== list.reduce((sum, b) => sum + wordsOf(b).replace(/\s/g, '').length, 0)) return '';
                return pictures(n, 40) + choices(list.map(wordsOf));
            }

            const controls = Array.from(root.querySelectorAll(CONTROLS)).filter(c => {
                if (c.closest('pre,code-block,.cm-editor')) return false;
                if (c.closest('li') && c.type === 'checkbox' && c.disabled) return false;
                if (c.parentElement && c.parentElement.closest('[role="radio"],[role="checkbox"]')) return false;
                // The real radio button is often hidden behind a drawn one.
                const box = c.closest('label') || c.parentElement;
                return shown(c) || (box && shown(box));
            });
            const pickable = c => /^(radio|checkbox)$/.test(c.type || '') || /^(radio|checkbox)$/.test(c.getAttribute('role') || '');
            const forms = new Map();
            for (const c of controls) {
                let box = c;
                while (box !== root && !(buttonsIn(box).length && box !== c)) box = box.parentElement;
                if (box === root && !buttonsIn(root).length) {
                    box = c;
                    while (box !== root && !controls.every(o => box.contains(o))) box = box.parentElement;
                }
                forms.set(box, true);
            }
            for (const f of Array.from(forms.keys())) if (Array.from(forms.keys()).some(o => o !== f && o.contains(f))) forms.delete(f);

            function form(box) {
                const mine = controls.filter(c => box.contains(c));
                const rows = new Map();
                for (const c of mine.filter(pickable)) {
                    let row = c;
                    while (row !== box && row.parentElement !== box && !mine.some(o => o !== c && row.parentElement.contains(o)) && !buttonsIn(row.parentElement).some(b => b !== c)) row = row.parentElement;
                    if (row.parentElement === box && wordsOf(row) === '' && row !== box) row = c.closest('label') || row;
                    rows.set(row, c);
                }
                const labelOf = (row, c) => wordsOf(row) || (c.labels && c.labels[0] && wordsOf(c.labels[0])) || c.getAttribute('aria-label') || c.value || '';
                const names = new Set(mine.flatMap(c => Array.from(c.labels || [])).filter(l => !mine.filter(pickable).some(c => l.contains(c))));
                let before = '', after = '', texts = [], fields = [], submit = '', open = null;
                const take = () => { const t = texts.pop() || ''; if (texts.length) { before += '\n\n' + texts.join('\n\n'); texts = []; } return esc(t.replace(/[*#]+/g, '')); };
                (function scan(n) {
                    if (n.nodeType === 3) { const t = n.textContent.replace(/\s+/g, ' ').trim(); if (t) { if (submit) after += ' ' + t; else texts.push(t); open = null; } return; }
                    if (n.nodeType !== 1) return;
                    if (rows.has(n)) {
                        const c = rows.get(n);
                        const kind = c.type === 'checkbox' || c.getAttribute('role') === 'checkbox' ? 'many' : 'one';
                        const group = c.name || c.closest('[role="radiogroup"],fieldset');
                        if (!open || open.kind !== kind || (kind === 'one' && open.group !== group)) fields.push(open = { kind: kind, group: group, label: take(), options: [] });
                        const label = labelOf(n, c);
                        if (label) open.options.push('<LimeOption label="' + esc(label) + '"' + (c.checked || c.getAttribute('aria-checked') === 'true' ? ' on="1"' : '') + '/>');
                        return;
                    }
                    if (/^(SVG|SCRIPT|STYLE|TEMPLATE|MAT-ICON)$/i.test(n.tagName) || hidden(n)) return;
                    if (mine.includes(n)) {
                        open = null;
                        if (n.tagName === 'SELECT') fields.push({ kind: 'one', label: take(), options: Array.from(n.options).filter(o => o.value !== '' && !o.disabled).map(o => '<LimeOption label="' + esc(o.text) + '"' + (o.selected ? ' on="1"' : '') + '/>') });
                        else fields.push({ kind: 'text', label: take() || esc(n.getAttribute('aria-label') || ''), hint: esc(n.getAttribute('placeholder') || n.getAttribute('data-placeholder') || ''), options: [] });
                        return;
                    }
                    if (answerButton(n)) { submit = wordsOf(n); return; }
                    if (n.tagName === 'BUTTON') return;
                    const inner = n.querySelector(CONTROLS) || buttonsIn(n).length;
                    if (inner && !names.has(n)) return Array.from(n.childNodes).forEach(scan);
                    const t = walk(n, false).trim();
                    if (!t || t === '---') return;
                    open = null;
                    if (submit) after += '\n\n' + t; else texts.push(t);
                })(box);
                if (texts.length) after = texts.join('\n\n') + after;
                const body = fields.filter(f => f.kind === 'text' || f.options.length).map(f => '<LimeField kind="' + f.kind + '" label="' + f.label + '"' + (f.hint ? ' hint="' + f.hint + '"' : '') + '>' + f.options.join('') + '</LimeField>').join('');
                return '\n\n' + before + '\n\n' + (body ? '<LimeForm button="' + esc(submit) + '">' + body + '</LimeForm>' : '') + '\n\n' + after + '\n\n';
            }

            // ---- a picture with its text beside it
            function sideBySide(n, bold) {
                const parts = Array.from(n.children).filter(c => !hidden(c));
                if (parts.length !== 2 || n.querySelector('pre,table,code-block,.cm-editor') || Array.from(forms.keys()).some(f => n.contains(f))) return '';
                const pic = parts.find(p => !wordsOf(p) && (p.matches('img') || p.querySelectorAll('img').length === 1));
                const rest = parts.find(p => p !== pic);
                if (!pic || !wordsOf(rest) || rest.querySelector('img')) return '';
                const a = pic.getBoundingClientRect(), b = rest.getBoundingClientRect();
                if (a.right > b.left + 4 && b.right > a.left + 4) return '';
                const image = (pic.matches('img') ? picture(pic, 40) : pictures(pic, 40)).trim();
                const text = walk(rest, bold).trim();
                return image ? '\n\n<LimeRow>\n' + image + '\n' + text + '\n</LimeRow>\n\n' : '\n\n' + text + '\n\n';
            }

            function kids(el, bold) {
                const apart = /flex|grid/.test(look(el).display);
                return Array.from(el.childNodes).map(c => walk(c, bold)).filter(t => t !== '').join(apart ? ' ' : '');
            }
            const wrap = (mark, t) => t.replace(/^(\s*)([\s\S]*?)(\s*)$/, (m, a, b, c) => b ? a + b.split(/\n{2,}/).map(l => mark + l + mark).join('\n\n') + c : m);

            function walk(n, bold) {
                // Signs that the app reads as its own are kept from working in plain text.
                if (n.nodeType === 3) return n.textContent.replace(/\s+/g, ' ').replace(/!\[/g, '!\u200b[').replace(/<(?=\/?(?:Lime|Elicitation))/g, '<\u200b');
                if (n.nodeType !== 1) return '';
                const tag = n.tagName.toUpperCase();
                if (/^(SCRIPT|STYLE|MAT-ICON|TEMPLATE|INPUT|TEXTAREA|SELECT)$/.test(tag)) return tag === 'INPUT' && n.type === 'checkbox' ? (n.checked ? '☑ ' : '☐ ') : '';
                if (n !== root && hidden(n)) return '';
                if (forms.has(n)) { forms.delete(n); const t = form(n); forms.set(n, true); return t; }
                if (n.matches('.katex,.katex-display,.math-block,.math-inline,math')) return formula(n);
                if (n.getAttribute('aria-hidden') === 'true') return tag === 'SVG' ? '' : pictures(n, 100);
                if (tag === 'IMG') return picture(n, 40);
                if (tag === 'SVG' || tag === 'CANVAS') return picture(n, 100);
                if (/^(IFRAME|VIDEO|AUDIO|OBJECT|EMBED)$/.test(tag)) {
                    const r = n.getBoundingClientRect();
                    return tag === 'AUDIO' || (r.width >= 100 && r.height >= 60) ? '\n\n<LimeFrame/>\n\n' : '';
                }
                if (tag === 'BUTTON' || n.getAttribute('role') === 'button') return pictures(n, 40);
                if (n.getAttribute('role') === 'img') { const p = picture(n, 80); if (p) return p; }
                if (tag === 'PRE' || tag === 'CODE-BLOCK' || n.matches('.cm-editor')) return fence(n);
                if (tag === 'BR') return '\n';
                if (tag === 'HR') return '\n\n---\n\n';
                if (tag === 'CODE') return '`' + n.textContent + '`';
                if (tag === 'STRONG' || tag === 'B') return bold ? kids(n, true) : wrap('**', kids(n, true));
                if (tag === 'EM' || (tag === 'I' && wordsOf(n))) return wrap('*', kids(n, bold));
                if (tag === 'DEL' || tag === 'S') return wrap('~~', kids(n, bold));
                if (/^H[1-6]$/.test(tag)) { const t = kids(n, true).replace(/\s+/g, ' ').trim(); return t ? '\n\n' + '#'.repeat(Math.min(3, Math.max(2, +tag[1]))) + ' ' + t + '\n\n' : ''; }
                if (tag === 'A') {
                    const t = kids(n, bold);
                    const label = t.replace(/[\[\]]/g, '').replace(/\s+/g, ' ').trim();
                    if (!/^https?:/.test(n.href || '') || !label || /!\u200b?\[|\n\n/.test(t.trim())) return t;
                    return ' [' + label.replace(/[*`]/g, '') + '](' + n.href.replace(/\(/g, '%28').replace(/\)/g, '%29') + ') ';
                }
                if (tag === 'LI') {
                    const list = n.parentElement;
                    const ordered = list && list.tagName === 'OL';
                    const no = ordered ? (list.start || 1) + Array.from(list.children).indexOf(n) : 0;
                    // \u0001 keeps the depth of a nested list while spaces are cleaned up below.
                    let depth = 0;
                    for (let e = list && list.parentElement; e && e !== root; e = e.parentElement) if (e.tagName === 'LI') depth++;
                    return '\n' + '\u0001'.repeat(depth) + (ordered ? no + '. ' : '- ') + kids(n, bold).trim() + '\n';
                }
                if (tag === 'TABLE') {
                    const rows = Array.from(n.querySelectorAll('tr')).map(tr => '| ' + Array.from(tr.children)
                        .map(c => kids(c, c.tagName === 'TH').trim().replace(/\s*\n\s*/g, ' ').replace(/\|/g, '/')).join(' | ') + ' |');
                    if (!rows.length) return '';
                    const line = '|' + ' --- |'.repeat(n.querySelector('tr').children.length);
                    return '\n\n' + [rows[0], line, ...rows.slice(1)].join('\n') + '\n\n';
                }
                if (tag === 'BLOCKQUOTE') return '\n\n' + kids(n, bold).trim().replace(/\n{2,}/g, '\n').split('\n').map(l => '> ' + l.trim()).join('\n') + '\n\n';
                const group = n === root ? '' : buttonGroup(n);
                if (group) return group;
                const side = sideBySide(n, bold);
                if (side) return side;
                const s = look(n);
                const block = BLOCK.test(tag) || /^(block|flex|grid)$/.test(s.display);
                // Cards draw titles with plain boxes in heavy type instead of real headings.
                if (!bold && n !== root && parseInt(s.fontWeight) >= 600 && !n.querySelector(BLOCKS) && wordsOf(n)) {
                    const t = kids(n, true).trim();
                    const title = block && t.length < 120 && !t.includes('\n') && parseFloat(s.fontSize) >= base * 1.1;
                    return title ? '\n\n### ' + t + '\n\n' : block ? '\n\n' + wrap('**', t) + '\n\n' : wrap('**', kids(n, true));
                }
                if (block) return '\n\n' + kids(n, bold) + '\n\n';
                return kids(n, bold);
            }
            const parts = walk(root, false).split(/(^(`{3,})[^\n]*\n[\s\S]*?\n\2$)/m);
            let out = '';
            for (let i = 0; i < parts.length; i += 3) {
                out += parts[i].replace(/[ \t]+/g, ' ').replace(/ +\n/g, '\n').replace(/\n +/g, '\n').replace(/(\]\([^)\n]*\)) (?=[,.;:!?।)])/g, '$1').replace(/\n{3,}/g, '\n\n');
                if (parts[i + 1]) out += parts[i + 1];
            }
            return out.replace(/^(\u0001*(?:- |\d+\. )[^\n]*)\n\n(?=\u0001*(?:- |\d+\. ))/gm, '$1\n').trim().replace(/\u0001/g, '    ');
        }
    """

    fun buildInitFileTransferJs(fileId: String, fileName: String, mimeType: String): String {
        val idJson = JSONObject.quote(fileId)
        val nameJson = JSONObject.quote(fileName)
        val mimeJson = JSONObject.quote(mimeType)
        return """
            (function() {
                window.__limeFiles = window.__limeFiles || {};
                window.__limeFiles[$idJson] = { name: $nameJson, mime: $mimeJson, chunks: [] };
            })();
        """.trimIndent()
    }

    fun buildAppendChunkJs(fileId: String, base64Chunk: String): String {
        val idJson = JSONObject.quote(fileId)
        val chunkJson = JSONObject.quote(base64Chunk)
        return """
            (function() {
                if (window.__limeFiles && window.__limeFiles[$idJson]) {
                    window.__limeFiles[$idJson].chunks.push($chunkJson);
                }
            })();
        """.trimIndent()
    }

    fun buildCommitFilesJs(fileIds: List<String>): String {
        val idsArray = fileIds.joinToString(",") { JSONObject.quote(it) }
        return """
            (function() {
                try {
                    const ids = [$idsArray];
                    const store = window.__limeFiles || {};
                    const dt = new DataTransfer();
                    for (const id of ids) {
                        const entry = store[id];
                        if (!entry) continue;
                        const b64 = entry.chunks.join('');
                        const bin = atob(b64);
                        const bytes = new Uint8Array(bin.length);
                        for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                        dt.items.add(new File([bytes], entry.name, { type: entry.mime || 'application/octet-stream' }));
                        delete store[id];
                    }
                    if (dt.files.length === 0) return 'NO_FILES';
                    const inputs = Array.from(document.querySelectorAll('input[type="file"]'));
                    for (const input of inputs) {
                        try {
                            input.files = dt.files;
                            input.dispatchEvent(new Event('input', { bubbles: true }));
                            input.dispatchEvent(new Event('change', { bubbles: true }));
                            return 'ATTACHED';
                        } catch (e) {}
                    }
                    const target = document.querySelector('#prompt-textarea, div.ProseMirror[contenteditable="true"], rich-textarea div[contenteditable="true"], textarea, div[contenteditable="true"]') || document.body;
                    target.dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
                    return 'DROPPED';
                } catch (err) {
                    return 'ERR:' + err.message;
                }
            })();
        """.trimIndent()
    }

    /**
     * Gets the Gemini page ready for a message: the preferred model (for example "Neon"), then
     * "Task" instead of "Chat", then the model once more, because Task can have its own choice.
     * Each call does one small step and returns {done, task, model}.
     * Call it again, with the same [run], until "done" is true. Google serves two different
     * pages, so buttons are found by the log numbers that both of them carry.
     */
    fun buildPrepareGeminiJs(modelKeyword: String, run: String): String {
        val kwJson = JSONObject.quote(modelKeyword.trim().lowercase())
        val runJson = JSONObject.quote(run)
        return """
            (function() {
                try {
                    const kw = $kwJson, run = $runJson;
                    let st = window.__limePrep;
                    if (!st || st.run !== run) st = window.__limePrep = { run: run, wait: 0, clicks: 0, noToggle: 0 };
                    const answer = done => JSON.stringify({ done: done, task: st.task || '', model: st.model || st.first || '' });
                    const seen = el => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; };
                    // Never touch chats or messages: one titled "Neon" or "Task" must not be clicked.
                    // (side-navigation-v2 is not in this list: Google wraps the whole page in it.)
                    const inPage = el => !el.closest('nav, mat-sidenav, conversations-list, bard-sidenav, [data-test-id="conversation"], user-query, model-response, [data-test-id="user-query"], [data-test-id="model-response"]');
                    const all = sel => Array.from(document.querySelectorAll(sel)).filter(el => seen(el) && inPage(el));
                    const words = el => ((el.innerText || '') + ' ' + (el.getAttribute('aria-label') || '')).toLowerCase();
                    const isOn = el => el.getAttribute('aria-pressed') === 'true' || el.getAttribute('aria-selected') === 'true';

                    const editor = document.querySelector('rich-textarea [contenteditable="true"], [contenteditable="true"][role="textbox"]');
                    if (!editor) return answer(false);
                    // Give the page a moment after each click.
                    if (st.wait > 0) { st.wait--; return answer(false); }

                    // Returns '' while it is still busy, then how it went.
                    const chooseModel = m => {
                        if (!kw) return 'KEPT';
                        const button = all('[data-test-id="bard-mode-menu-button"]')[0] || all('button[jslog^="314193"], bard-mode-switcher button')[0];
                        const items = all('[role^="menuitem"], [role="option"]');
                        const finish = result => {
                            for (const el of items.length ? [items[0].closest('[role="menu"]') || items[0], document.body] : []) {
                                el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true, cancelable: true }));
                            }
                            if (items.length) st.wait = 1;
                            return result;
                        };
                        if (!button) return m.noButton++ < m.patience ? '' : 'NO_MENU';
                        if (words(button).includes(kw)) return finish('ON');
                        const item = items.find(el => { const t = words(el); return t.includes(kw) && t.length < 140; });
                        if (item) {
                            if (item.getAttribute('aria-checked') === 'true') return finish('ON');
                            const locked = item.getAttribute('aria-disabled') === 'true' || item.disabled ||
                                /(^|\n)\s*lock\s*(\n|$)/.test((item.innerText || '').toLowerCase()) ||
                                item.querySelector('[fonticon*="lock"], [data-mat-icon-name*="lock"]');
                            if (locked) return finish('LOCKED');
                            if (m.picked++ >= 3) return finish('FAILED');
                            item.click();
                            st.wait = 1;
                            return '';
                        }
                        if (items.length) return finish('MISSING');
                        if (m.opens++ >= 4) return m.picked ? 'FAILED' : 'NO_MENU';
                        // Slow phones need time to open the menu. A second click would close it.
                        if (m.opens < 2 || button.getAttribute('aria-expanded') !== 'true') button.click();
                        st.wait = 3;
                        return '';
                    };
                    const task = all('[jslog^="370080"]')[0] ||
                        all('button, [role="tab"]').find(el => (el.innerText || '').trim().toLowerCase() === 'task');

                    // Step 1: the model, while the page is still on Chat.
                    if (!st.task && !st.first && task && !isOn(task)) {
                        // The button can appear a few seconds after the rest of the page.
                        st.before = st.before || { patience: 20, opens: 0, noButton: 0, picked: 0 };
                        st.first = chooseModel(st.before);
                        return answer(false);
                    }

                    // Step 2: Task. The switch goes away once Task is on, and open chats have none.
                    if (!st.task) {
                        const hint = ['data-placeholder', 'aria-placeholder', 'aria-label'].map(k => editor.getAttribute(k) || '').join(' ');
                        if (task && isOn(task)) st.task = 'ON';
                        else if (task && st.clicks < 3) { task.click(); st.clicks++; st.wait = 1; return answer(false); }
                        else if (task) st.task = 'FAILED';
                        else if (st.clicks > 0 || /\btask\b/i.test(hint)) st.task = 'ON';
                        else if (/\/(app|chat)\/[0-9a-f]{8,}/.test(location.pathname)) st.task = 'OPEN_CHAT';
                        else if (st.noToggle++ >= 8) st.task = 'MISSING';
                        else return answer(false);
                    }

                    // Step 3: the model again. No menu here means that the first choice still counts.
                    if (!st.model) {
                        st.after = st.after || { patience: st.first ? 4 : 12, opens: 0, noButton: 0, picked: 0 };
                        const result = chooseModel(st.after);
                        if (!result) return answer(false);
                        st.model = result === 'NO_MENU' && st.first ? st.first : result;
                    }
                    return answer(true);
                } catch (e) {
                    return JSON.stringify({ done: true, task: 'ERROR', model: '' });
                }
            })();
        """.trimIndent()
    }

    fun buildSendPromptJs(promptText: String): String {
        val textJson = JSONObject.quote(promptText)
        return """
            (function() {
                const promptText = $textJson;
                function setNativeValue(el, value) {
                    const proto = Object.getPrototypeOf(el);
                    const desc = Object.getOwnPropertyDescriptor(proto, 'value')
                        || Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value');
                    if (desc && desc.set) desc.set.call(el, value);
                    else el.value = value;
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                }
                function setEditable(el, value) {
                    el.focus();
                    try {
                        const sel = window.getSelection();
                        const range = document.createRange();
                        range.selectNodeContents(el);
                        sel.removeAllRanges();
                        sel.addRange(range);
                        document.execCommand('insertText', false, value);
                    } catch (e) {
                        el.textContent = value;
                    }
                    // "data" is left out on purpose: some editors would type the text a second time.
                    el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText' }));
                }
                const selectors = [
                    '#prompt-textarea',
                    'div.ProseMirror[contenteditable="true"]',
                    'rich-textarea div[contenteditable="true"]',
                    'div.ql-editor[contenteditable="true"]',
                    'textarea#chat-input',
                    'textarea[placeholder]',
                    'textarea',
                    'div[contenteditable="true"][role="textbox"]',
                    'div[contenteditable="true"]'
                ];
                const findInput = () => {
                    for (const sel of selectors) {
                        const el = document.querySelector(sel);
                        if (el) return el;
                    }
                    return null;
                };
                const input = findInput();
                if (!input) return 'NO_INPUT';

                if (input.tagName === 'TEXTAREA' || input.tagName === 'INPUT') {
                    input.focus();
                    setNativeValue(input, promptText);
                } else {
                    setEditable(input, promptText);
                }

                // The button may need time, for example while a file is uploading. Pressed again
                // only if the message is clearly still waiting in the box.
                const btnSelectors = [
                    'button[data-testid="send-button"]',
                    'button[aria-label="Send prompt"]',
                    'button[aria-label="Send message"]',
                    'button[aria-label*="Send" i]',
                    'button[aria-label*="Submit" i]',
                    'button.send-button',
                    'button[jslog^="173899"]',
                    'button[type="submit"]',
                    'div[role="button"][aria-label*="Send" i]'
                ];
                const squeeze = t => t.replace(/\s+/g, '');
                const waiting = () => {
                    const el = findInput();
                    if (!el) return false;
                    return squeeze(el.value || el.innerText || '').includes(squeeze(promptText).slice(0, 40));
                };
                let looks = 0, presses = 0, rest = 0;
                const timer = setInterval(function() {
                    if (++looks > 80 || (presses > 0 && !waiting())) return clearInterval(timer);
                    if (rest > 0) { rest--; return; }
                    if (presses >= 3) return clearInterval(timer);
                    for (const sel of btnSelectors) {
                        for (const b of document.querySelectorAll(sel)) {
                            if (!b.disabled && b.getAttribute('aria-disabled') !== 'true') {
                                presses++;
                                rest = 8;
                                b.click();
                                return;
                            }
                        }
                    }
                    if (looks < 12 || presses > 0 || document.querySelector(btnSelectors.join(','))) return;
                    presses++;
                    rest = 8;
                    (findInput() || input).dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
                }, 350);

                return 'SENT';
            })();
        """.trimIndent()
    }

    /**
     * Reads the newest answer the way it looks on the page. Pictures come as numbers, and
     * [buildGrabPictureJs] gets them.
     */
    fun buildReadLatestResponseJs(engineIndex: Int, promptAnchor: String = ""): String {
        val anchorJson = JSONObject.quote(promptAnchor)
        return """
            (function() {
                try {
                    $TO_MARKDOWN_JS
                    const idx = $engineIndex;
                    const anchor = $anchorJson;
                    const outermost = list => list.filter(n => !list.some(o => o !== n && o.contains(n)));
                    const filled = n => (n.innerText || n.textContent || '').trim().length > 0 || n.querySelector('img,canvas,video,iframe');
                    let nodes = [];
                    if (idx === 0) {
                        // ChatGPT changes its page often, and old and new forms can be in one chat.
                        const own = '[data-user-message-bubble], [data-message-author-role="user"], [data-turn="user"]';
                        nodes = outermost(Array.from(document.querySelectorAll([
                            '[data-chatgpt-assistant-response]',
                            '[data-message-author-role="assistant"]',
                            '[data-content-search-unit-key$=":assistant"]',
                            '[data-turn="assistant"]',
                            '[data-response-body]',
                            '[data-assistant-markdown-root]',
                            '[data-markdown-text-style="assistant-message"]',
                            'div.markdown'
                        ].join(','))).filter(n => !n.closest(own) && !n.querySelector(own) && filled(n)));
                    } else {
                        const selectorList = idx === 1 ? [
                            'model-response .markdown',
                            'model-response message-content',
                            'message-content',
                            '.model-response-text',
                            '.response-content',
                            '[data-test-id="model-response"] [data-model-response-turn-id]'
                        ] : idx === 2 ? [
                            '.font-claude-message',
                            '.font-claude-response',
                            '[data-testid="assistant-message"]',
                            'div[data-is-streaming]',
                            '.standard-markdown',
                            '[data-testid="chat-message-content"]'
                        ] : ['.ds-assistant-message-main-content', '.ds-markdown', '.markdown-body'];
                        for (const sel of selectorList) {
                            nodes = outermost(Array.from(document.querySelectorAll(sel)).filter(filled));
                            if (nodes.length > 0) break;
                        }
                    }

                    let latestText = '';
                    let count = nodes.length;
                    let last = nodes[nodes.length - 1];
                    if (last) latestText = toMarkdown(last) || (last.innerText || '').trim();
                    // Gemini keeps the pictures it makes next to the text, not in it.
                    if (last && idx === 1) {
                        const turn = last.closest('model-response, [data-test-id="model-response"]');
                        const extra = turn ? Array.from(turn.querySelectorAll('generated-image, single-image, .attachment-container, image-carousel, .image-container')).filter(e => !last.contains(e) && !e.contains(last)) : [];
                        for (const e of outermost(extra)) {
                            const pic = (toMarkdown(e).match(/!\[[^\]]*\]\(lime:[^)]*\)/g) || []).filter(p => !latestText.includes(p));
                            if (pic.length) latestText += '\n\n' + pic.join('\n\n');
                        }
                    }

                    // The site may have been renamed. The answer is then what comes after the message.
                    // Not for Gemini: its page text around the answer is buttons and notices.
                    const editor = Array.from(document.querySelectorAll('textarea, [contenteditable="true"]')).filter(e => !(last && last.contains(e))).pop();
                    if (!latestText && idx !== 1 && anchor && anchor.length >= 3) {
                        const container = document.querySelector('main') || document.body;
                        const flat = t => (t || '').replace(/\s+/g, ' ');
                        let at = container;
                        for (let next = at; next; ) { at = next; next = Array.from(at.children).filter(c => flat(c.textContent).includes(flat(anchor)) && !(editor && c.contains(editor) && c.children.length === 0)).pop(); }
                        for (; at && at !== container && !latestText; at = at.parentElement) {
                            const rest = [];
                            for (let e = at.nextElementSibling; e; e = e.nextElementSibling) if (!(editor && (e.contains(editor) || editor.contains(e)))) rest.push(e);
                            latestText = rest.map(toMarkdown).filter(t => t).join('\n\n');
                        }
                        latestText = latestText.replace(/^(?:ChatGPT|Claude|DeepSeek) said:\s*/i, '').replace(/\s*(?:ChatGPT|Claude|DeepSeek) (?:is AI and )?can make mistakes[^\n]*$/i, '').trim();
                        if (latestText) count = Math.max(count, 1);
                    }

                    // Suggested next messages stand between the answer and the box to write in.
                    let next = [];
                    if (last && editor && idx !== 1) {
                        const top = editor.getBoundingClientRect().top;
                        const seen = new Map();
                        for (const b of document.querySelectorAll('main button, main [role="button"]')) {
                            const t = (b.innerText || '').replace(/\s+/g, ' ').trim();
                            if (last.contains(b) || !(last.compareDocumentPosition(b) & 4) || t.length < 8 || t.length > 200 || !t.includes(' ')) continue;
                            if (b.hasAttribute('aria-haspopup') || b.hasAttribute('aria-expanded') || b.closest('nav,aside,header,[role="dialog"],[role="toolbar"]')) continue;
                            const r = b.getBoundingClientRect();
                            if (r.height < 1 || r.bottom > top + 4) continue;
                            let box = b.parentElement;
                            while (box && box.querySelectorAll('button,[role="button"]').length < 2) box = box.parentElement;
                            seen.set(box, (seen.get(box) || []).concat(t));
                        }
                        next = Array.from(seen.values()).filter(l => l.length >= 2).pop() || [];
                    }

                    const stopBtn = document.querySelector(
                        'button[data-testid="stop-button"], button[aria-label="Stop"], button[aria-label="Stop streaming"], button[aria-label="Stop generating"], button[aria-label="Stop response"]'
                    );
                    const marked = Boolean(document.querySelector('div[data-is-streaming="true"], [data-talvt-turn-state="in_progress"], [data-d-streaming-reveal]'));
                    const geminiTurns = document.querySelectorAll('[data-test-id="model-response"][data-turn-status]');
                    const geminiBusy = geminiTurns.length > 0 && geminiTurns[geminiTurns.length - 1].getAttribute('data-turn-status') !== 'settled';

                    return JSON.stringify({
                        count: count,
                        text: latestText,
                        next: next.slice(0, 6),
                        streaming: Boolean(stopBtn) || marked || geminiBusy
                    });
                } catch (e) {
                    return JSON.stringify({ count: 0, text: '', next: [], streaming: false, error: String(e) });
                }
            })();
        """.trimIndent()
    }

    /** Starts to load a picture of the last answer. Called again until its state is OK or FAILED. */
    fun buildGrabPictureJs(id: String): String {
        val idJson = JSONObject.quote(id)
        return """
            (function() {
                const id = $idJson;
                const p = (window.__limePics || {})[id];
                if (!p) return JSON.stringify({ state: 'FAILED', src: '' });
                if (!p.state) {
                    p.state = 'RUNNING';
                    const LIMIT = 2000;
                    const read = blob => new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(String(r.result).split(',')[1] || ''); r.onerror = no; r.readAsDataURL(blob); });
                    const draw = (img, w, h, back) => {
                        const scale = Math.min(1, LIMIT / Math.max(w, h));
                        const c = document.createElement('canvas');
                        c.width = Math.max(1, Math.round(w * scale)); c.height = Math.max(1, Math.round(h * scale));
                        const g = c.getContext('2d');
                        if (back) { g.fillStyle = back; g.fillRect(0, 0, c.width, c.height); }
                        g.drawImage(img, 0, 0, c.width, c.height);
                        return c.toDataURL('image/png').split(',')[1] || '';
                    };
                    const load = url => new Promise((ok, no) => { const i = new Image(); i.onload = () => ok(i); i.onerror = no; i.src = url; });
                    const behind = el => { for (let e = el; e; e = e.parentElement) { const b = getComputedStyle(e).backgroundColor; if (b && !/^(transparent|rgba\(\d+, \d+, \d+, 0\))$/.test(b)) return b; } return '#fff'; };
                    (async () => {
                        const el = p.el, tag = el.tagName.toUpperCase();
                        const r = el.getBoundingClientRect();
                        if (tag === 'CANVAS') return draw(el, el.width, el.height, behind(el));
                        if (tag === 'SVG') {
                            // The colours of a chart come from the page's style sheet, so they go along.
                            const copy = el.cloneNode(true);
                            const from = [el, ...el.querySelectorAll('*')], to = [copy, ...copy.querySelectorAll('*')];
                            from.slice(0, 4000).forEach((e, i) => { const s = getComputedStyle(e); for (const k of ['fill', 'stroke', 'stroke-width', 'stroke-dasharray', 'opacity', 'fill-opacity', 'font-size', 'font-family', 'font-weight', 'text-anchor', 'color', 'display']) to[i].style.setProperty(k, s.getPropertyValue(k)); });
                            copy.setAttribute('xmlns', 'http://www.w3.org/2000/svg');
                            copy.setAttribute('width', r.width * 2); copy.setAttribute('height', r.height * 2);
                            if (!copy.getAttribute('viewBox')) copy.setAttribute('viewBox', '0 0 ' + r.width + ' ' + r.height);
                            const img = await load('data:image/svg+xml;charset=utf-8,' + encodeURIComponent(new XMLSerializer().serializeToString(copy)));
                            return draw(img, r.width * 2, r.height * 2, behind(el));
                        }
                        try {
                            const mine = /^(blob:|data:)/.test(p.src) || new URL(p.src).origin === location.origin;
                            const blob = await (await fetch(p.src, { credentials: mine ? 'include' : 'omit' })).blob();
                            if (/^image\/(png|jpe?g|webp|gif)/.test(blob.type)) return await read(blob);
                        } catch (e) {}
                        if (tag !== 'IMG') throw 0;
                        return draw(el, el.naturalWidth || r.width * 2, el.naturalHeight || r.height * 2, '');
                    })().then(d => { p.data = d; p.state = d ? 'OK' : 'FAILED'; }, () => { p.state = 'FAILED'; });
                }
                return JSON.stringify({ state: p.state, size: (p.data || '').length, src: /^https:/.test(p.src || '') ? p.src : '' });
            })();
        """.trimIndent()
    }

    fun buildReadPictureJs(id: String, from: Int, to: Int): String =
        "((window.__limePics || {})[${JSONObject.quote(id)}] || { data: '' }).data.slice($from, $to)"

    /**
     * Smart Watchdog diagnostic: inspects the live WebView DOM for login screens,
     * Cloudflare/captcha blocks, rate-limit banners, or missing chat input boxes.
     */
    fun buildDiagnosePageJs(): String {
        return """
            (function() {
                try {
                    const url = (window.location.href || '').toLowerCase();
                    const bodyText = (document.body ? document.body.innerText : '').slice(0, 2500).toLowerCase();

                    const inputSelectors = [
                        '#prompt-textarea',
                        'div.ProseMirror[contenteditable="true"]',
                        'rich-textarea div[contenteditable="true"]',
                        'div.ql-editor[contenteditable="true"]',
                        'textarea#chat-input',
                        'textarea[placeholder]',
                        'textarea',
                        'div[contenteditable="true"][role="textbox"]',
                        'div[contenteditable="true"]'
                    ];
                    let hasInput = false;
                    for (const sel of inputSelectors) {
                        if (document.querySelector(sel)) { hasInput = true; break; }
                    }

                    const hasCaptcha = Boolean(
                        document.querySelector('iframe[src*="challenges.cloudflare.com"], iframe[src*="turnstile"], #challenge-running')
                    ) || bodyText.includes('verify you are human') || bodyText.includes('checking if the site connection is secure');

                    const needsLogin = !hasInput && (
                        url.includes('login') || url.includes('signin') || url.includes('auth') ||
                        bodyText.includes('log in') || bodyText.includes('sign in') || bodyText.includes('welcome back')
                    );

                    // ChatGPT and Gemini show a working input box to guests, so an input alone
                    // does not prove that the user is signed in.
                    const visible = el => { const r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; };
                    const guest = Array.from(document.querySelectorAll(
                        'a[href*="ServiceLogin"], a[href*="/auth/login"], [data-testid="login-button"], a, button'
                    )).some(el => visible(el) && (
                        el.matches('a[href*="ServiceLogin"], a[href*="/auth/login"], [data-testid="login-button"]') ||
                        /^(log in|login|sign in)$/i.test((el.innerText || '').trim())
                    ));

                    const rateLimited = bodyText.includes("you've reached") ||
                        bodyText.includes('usage limit') ||
                        bodyText.includes('too many requests') ||
                        bodyText.includes('limit reached');

                    return JSON.stringify({
                        hasInput: hasInput,
                        hasCaptcha: hasCaptcha,
                        needsLogin: needsLogin,
                        guest: guest,
                        rateLimited: rateLimited,
                        url: url.slice(0, 120)
                    });
                } catch (e) {
                    return JSON.stringify({ hasInput: false, hasCaptcha: false, needsLogin: false, rateLimited: false, url: '' });
                }
            })();
        """.trimIndent()
    }

    /**
     * Runs one of the Gemini page's own data requests, with the session of the open page, and
     * returns at once. Call it again until "state" is no longer RUNNING. The page's menus are
     * not involved, so this keeps working when Google moves buttons around.
     */
    private const val GEMINI_REQUEST_JS = """
        const wiz = window.WIZ_global_data || {};
        const jobs = window.__limeJobs = window.__limeJobs || {};
        // Every answer line that starts with "[" is JSON. The data sits in it as a JSON string.
        const payloads = (text, id) => {
            const found = [];
            for (const line of text.split('\n')) {
                if (!line.trim().startsWith('[')) continue;
                try {
                    for (const part of JSON.parse(line)) {
                        if (part[0] === 'wrb.fr' && part[1] === id && typeof part[2] === 'string') found.push(JSON.parse(part[2]));
                    }
                } catch (e) {}
            }
            return found;
        };
        const ask = (id, args) => new Promise((resolve, reject) => {
            const account = (location.pathname.match(/^\/u\/\d+(?=\/)/) || [''])[0];
            const query = new URLSearchParams({
                'rpcids': id, 'source-path': account + '/app', 'bl': wiz.cfb2h || '', 'f.sid': wiz.FdrFJe || '',
                'hl': (document.documentElement.lang || 'en').split('-')[0],
                '_reqid': String(100000 + Math.floor(Math.random() * 800000)), 'rt': 'c'
            });
            const xhr = new XMLHttpRequest();
            xhr.open('POST', account + '/_/BardChatUi/data/batchexecute?' + query);
            xhr.timeout = 15000;
            xhr.setRequestHeader('Content-Type', 'application/x-www-form-urlencoded;charset=UTF-8');
            xhr.setRequestHeader('X-Same-Domain', '1');
            xhr.onload = () => {
                if (xhr.status !== 200) return reject(new Error('H' + xhr.status));
                const data = payloads(xhr.responseText, id);
                // Google sends an error number in place of the data, for example 7 for "not allowed".
                data.length ? resolve(data) : reject(new Error('E' + ((xhr.responseText.match(/null,null,null,\[(\d+)/) || [])[1] || 0)));
            };
            xhr.onerror = () => reject(new Error('NET'));
            xhr.ontimeout = () => reject(new Error('TIME'));
            xhr.send(new URLSearchParams({
                'f.req': JSON.stringify([[[id, JSON.stringify(args), null, 'generic']]]), 'at': wiz.SNlM0e
            }).toString());
        });
        const runJob = (key, work) => {
            if (location.hostname !== 'gemini.google.com' || !window.WIZ_global_data) return JSON.stringify({ state: 'LOADING' });
            if (!wiz.SNlM0e) return JSON.stringify({ state: 'SIGNED_OUT' });
            const job = jobs[key];
            if (job && job.done) { delete jobs[key]; return JSON.stringify(job.done); }
            if (!job) {
                const mine = jobs[key] = {};
                work().then(r => { mine.done = r; }, e => { mine.done = { state: 'FAILED', code: String(e.message || e).slice(0, 40) }; });
            }
            return JSON.stringify({ state: 'RUNNING' });
        };
    """

    /** Newest chats and tasks of the Gemini account. "chats" holds {id, title, url} when "state" is OK. */
    fun buildRequestGeminiChatsJs(limit: Int): String = """
        (function() {
            $GEMINI_REQUEST_JS
            return runJob('list', async () => {
                // One list each for: other chats, pinned chats, tasks, and everything together.
                // Which of them hold tasks depends on the account, so all are asked and merged.
                const filters = [
                    [0, null, 1], [1, null, 1], [0, null, 1, null, null, null, 1], [null, null, 1, null, null, null, null, null, null, 1]
                ];
                const answers = await Promise.all(filters.map(f => ask('MaZiqc', [20, null, f]).catch(e => e)));
                if (answers.every(a => a instanceof Error)) throw answers[0];
                // Google puts rarely used fields into an object at the end of the list.
                const field = (c, no) => {
                    const last = c[c.length - 1];
                    if (last && typeof last === 'object' && !Array.isArray(last) && no in last) return last[no];
                    return c[no - 1];
                };
                const account = (location.pathname.match(/^\/u\/\d+(?=\/)/) || [''])[0];
                const chats = new Map();
                answers.forEach((answer, i) => {
                    if (answer instanceof Error) return;
                    for (const data of answer) {
                        for (const c of (Array.isArray(data[2]) ? data[2] : [])) {
                            const id = String(c[0] || '').replace(/^c_/, '');
                            if (!/^[0-9a-z]{8,}/i.test(id) || chats.has(id)) continue;
                            const task = field(c, 20) === true || field(c, 20) === 1;
                            chats.set(id, { id: id, title: String(c[1] || (task ? 'Untitled task' : 'Untitled chat')), time: (Number((c[5] || [])[0]) || 0) + (Number((c[5] || [])[1]) || 0) / 1e9,
                                url: location.origin + account + (task ? '/spark/chat/' : '/app/') + id });
                        }
                    }
                });
                const newest = [...chats.values()].sort((a, b) => b.time - a.time).slice(0, $limit);
                return { state: newest.length ? 'OK' : 'NONE', chats: newest };
            });
        })();
    """.trimIndent()

    /** The messages of one Gemini chat, oldest first, as {user, text}. */
    fun buildRequestGeminiHistoryJs(chatId: String): String = """
        (function() {
            $GEMINI_REQUEST_JS
            const chat = ${JSONObject.quote(chatId)};
            return runJob('chat ' + chat, async () => {
                const data = await ask('hNvQHb', ['c_' + chat, 30, null, 1, [1], [4], null, 1]);
                const out = [];
                const turns = (data.find(d => Array.isArray(d[0])) || [[]])[0];
                for (const turn of turns.slice().reverse()) {
                    const user = turn[2] && turn[2][0] && turn[2][0][0];
                    const answer = turn[3] && turn[3][0] && turn[3][0][0] && turn[3][0][0][1] && turn[3][0][0][1][0];
                    if (typeof user === 'string' && user.trim()) out.push({ user: true, text: user.trim() });
                    if (typeof answer === 'string' && answer.trim()) {
                        // Pictures are only placeholders in this text.
                        const text = answer.replace(/https?:\/\/googleusercontent\.com\/\w+\/\d+/g, '').trim();
                        out.push({ user: false, text: text || 'This answer has only pictures. Open Gemini under AI accounts to see it.' });
                    }
                }
                return { state: out.some(m => !m.user) ? 'OK' : 'NONE', messages: out };
            });
        })();
    """.trimIndent()

    /**
     * The second way to list chats: read the page's side menu. Opens the menu, and the
     * "Chats" part in it, when they are closed.
     */
    fun buildListGeminiChatsJs(limit: Int): String = """
        (function() {
            try {
                const nav = window.__limeNav = window.__limeNav || { opened: false, calls: 0 };
                const press = selectors => {
                    for (const sel of selectors) {
                        const b = document.querySelector(sel);
                        if (b) { b.click(); return true; }
                    }
                    return false;
                };
                const seen = new Set();
                const chats = [];
                const nodes = document.querySelectorAll(
                    '[data-test-id="conversation"], conversations-list a[href], a[href*="/app/"], a[href*="/spark/chat/"]'
                );
                for (const n of nodes) {
                    const link = n.matches('a[href]') ? n : (n.querySelector('a[href*="/app/"], a[href*="/spark/chat/"]') || n.closest('a[href]'));
                    const href = link ? link.href : '';
                    let id = (href.match(/\/(?:app|spark\/chat)\/(?:c_)?([0-9a-f]{8,})/) || [])[1] || '';
                    if (!id) id = ((n.getAttribute('jslog') || '').match(/c_([0-9a-f]{8,})/) || [])[1] || '';
                    if (!id || seen.has(id)) continue;
                    const titleEl = n.querySelector('.conversation-title') || n;
                    const title = (titleEl.innerText || titleEl.textContent || '').trim().split('\n')[0].trim();
                    if (!title) continue;
                    seen.add(id);
                    chats.push({ id: id, title: title, url: href || (location.origin + '/app/' + id) });
                    if (chats.length >= $limit) break;
                }
                if (chats.length > 0) {
                    if (nav.opened) {
                        nav.opened = false;
                        press(['bard-sidenav .close-sidenav-button button', 'bard-sidenav .close-sidenav-button', '[data-test-id="side-nav-menu-button"]', 'side-nav-sparkle-button > button']);
                    }
                    nav.calls = 0;
                    return JSON.stringify({ state: 'OK', chats: chats });
                }
                if (press([
                    '[data-test-id="chats-expandable-section"] button[aria-expanded="false"]',
                    'button[aria-controls="sidenav-section-content-chats"][aria-expanded="false"]'
                ])) return JSON.stringify({ state: 'OPENING', chats: [] });
                // The menu needs a moment to slide in, so press again only after a few calls.
                if (nav.calls++ % 5 === 0 && press([
                    '[data-test-id="side-nav-menu-button"]', 'side-nav-sparkle-button > button', 'side-nav-menu-button button',
                    'button[aria-label="Main menu"]', 'button[aria-label*="menu" i]'
                ])) {
                    nav.opened = true;
                    return JSON.stringify({ state: 'OPENING', chats: [] });
                }
                return JSON.stringify({ state: nav.opened ? 'EMPTY' : 'NOMENU', chats: [] });
            } catch (e) {
                return JSON.stringify({ state: 'ERROR', chats: [] });
            }
        })();
    """.trimIndent()

    /** Reads every message currently loaded in the open Gemini conversation, oldest first. */
    fun buildReadGeminiHistoryJs(): String = """
        (function() {
            try {
                $TO_MARKDOWN_JS
                const out = [];
                for (const n of document.querySelectorAll('user-query, model-response, [data-test-id="user-query"], [data-test-id="model-response"]')) {
                    const isUser = n.tagName === 'USER-QUERY' || n.getAttribute('data-test-id') === 'user-query';
                    const body = isUser
                        ? (n.querySelector('.query-text') || n.querySelector('[data-testid="user-prompt-content"]') || n)
                        : (n.querySelector('.markdown') || n.querySelector('message-content') || n.querySelector('[data-model-response-turn-id]') || n);
                    const text = isUser
                        ? (Array.from(body.querySelectorAll('.query-text-line')).map(l => l.innerText.trim()).join('\n') || body.innerText || '').trim()
                        : toMarkdown(body);
                    if (text) out.push({ user: isUser, text: text });
                }
                return JSON.stringify({ url: location.href, messages: out });
            } catch (e) {
                return JSON.stringify({ url: '', messages: [] });
            }
        })();
    """.trimIndent()
}
