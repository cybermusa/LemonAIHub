package com.lemonai.hub

import org.json.JSONObject

object JsOrchestratorEngine {

    /** Runs before the page itself. The chat of LimeAI lies over the page, which is in use all the same. */
    const val STAY_AWAKE_JS =
        "try{Object.defineProperty(Document.prototype,'visibilityState',{configurable:true,get:()=>'visible'});" +
            "Object.defineProperty(Document.prototype,'hidden',{configurable:true,get:()=>false});" +
            "Document.prototype.hasFocus=()=>true}catch(e){}"

    /** Milliseconds between two pictures of a page that nobody sees. */
    private const val SLOW_FRAME = 180

    /**
     * A page draws nothing while the app is not in view, and some sites wait for that before they
     * go on. Their work then goes on by the clock.
     */
    const val KEEP_GOING_JS =
        "(function(){if(window.__limeGoing)return;window.__limeGoing=true;const draw=window.requestAnimationFrame.bind(window)," +
            "drop=window.cancelAnimationFrame.bind(window),late=new Map();let slow=false;const still=new Set();window.requestAnimationFrame=f=>{let done=false;" +
            // Behind the chat nobody sees the page, and drawing it a few times a second is enough for the site.
            "if(slow){const own=-(++window.__limeCount);late.set(own,setTimeout(()=>{late.delete(own);f(performance.now())},$SLOW_FRAME));return own}" +
            "const go=t=>{if(done)return;done=true;clearTimeout(late.get(id));late.delete(id);f(t)};const id=draw(go);" +
            "late.set(id,setTimeout(()=>{if(!done){drop(id);go(performance.now())}},300));return id};" +
            "window.cancelAnimationFrame=id=>{clearTimeout(late.get(id));late.delete(id);if(id>0)drop(id)};window.__limeCount=0;" +
            // Signs that turn or shimmer without an end keep the phone warm, so they stand still until somebody looks.
            "window.__limePace=on=>{slow=on;try{if(on)document.getAnimations().forEach(a=>{if(a.playState==='running'&&a.effect&&a.effect.getTiming().iterations===Infinity){a.pause();still.add(a)}});" +
            "else{still.forEach(a=>{try{a.play()}catch(e){}});still.clear()}}catch(e){}}})()"

    /** Tells the page whether somebody looks at it. */
    fun buildPaceJs(slow: Boolean) = "window.__limePace&&window.__limePace($slow)"

    const val CATCH_FILES_JS = """
            (function() {
                // Sign-ins and checks that a person is there are left alone.
                if (window.__limeSendFile || /(^|\.)(accounts\.google|cloudflare|recaptcha|hcaptcha|arkoselabs|stripe|auth\.openai|appleid\.apple)\./.test('.' + location.hostname + '.')) return;
                const made = new Map(), make = URL.createObjectURL;
                const text = part => new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(String(r.result).split(',')[1] || ''); r.onerror = no; r.readAsDataURL(part); });
                /** Gives a file to the app in parts. */
                window.__limeSendFile = async (blob, name) => {
                    const id = Math.random().toString(36).slice(2) + Date.now().toString(36), PART = 393216;
                    for (let at = 0; at === 0 || at < blob.size; at += PART) {
                        window.limeFiles.postMessage(JSON.stringify({ id: id, name: String(name || '').slice(0, 200), type: blob.type, size: blob.size, at: at, data: await text(blob.slice(at, at + PART)) }));
                    }
                };
                /** For a page that wants to download an address which only it can read. */
                window.__limeFetchFile = async (url, name) => { try { await window.__limeSendFile(await (await fetch(url)).blob(), name); return 'OK'; } catch (e) { return 'FAILED'; } };
                const taken = new WeakSet();
                const take = a => {
                    if (!a || window.__limePressing || !window.limeFiles || !a.hasAttribute('download') || !/^(blob|data):/.test(a.href)) return false;
                    // Only what a person asked for.
                    if (navigator.userActivation && !navigator.userActivation.hasBeenActive) return false;
                    if (taken.has(a)) return true;
                    taken.add(a); setTimeout(() => taken.delete(a), 500);
                    const kept = made.get(a.href) && made.get(a.href).deref(), name = a.getAttribute('download');
                    (kept ? Promise.resolve(kept) : fetch(a.href).then(r => r.blob())).then(b => window.__limeSendFile(b, name)).catch(() => {});
                    return true;
                };
                // An artifact runs in a frame of its own. The page of the AI itself is only watched while a person looks at it.
                window.__limeCatch = () => {
                    if (window.__limeCatches) return;
                    window.__limeCatches = true;
                    URL.createObjectURL = function(o) {
                        const u = make.call(URL, o);
                        if (o instanceof Blob) { made.set(u, new WeakRef(o)); if (made.size > 200) made.delete(made.keys().next().value); }
                        return u;
                    };
                    const click = HTMLAnchorElement.prototype.click, send = EventTarget.prototype.dispatchEvent;
                    HTMLAnchorElement.prototype.click = function() { if (!take(this)) click.call(this); };
                    HTMLAnchorElement.prototype.dispatchEvent = function(e) { return e && e.type === 'click' && !this.isConnected && take(this) ? true : send.call(this, e); };
                    window.addEventListener('click', e => { const a = e.target && e.target.closest && e.target.closest('a[download]'); if (take(a)) e.preventDefault(); }, true);
                };
                if (window !== window.top || location.hostname === 'preview.invalid') window.__limeCatch();
            })();
    """

    /**
     * Converts a rendered reply back to Markdown. Plain innerText drops the ``` fences,
     * and without them neither the ZIP packager nor the chat screen can find the code.
     */
    private val TO_MARKDOWN_JS = """
        /** Files that an answer offers to download: the part of the page that stands for each, its name and its button. */
        function limeFiles(root) {
            const EXT = 'docx?|xlsx?|pptx?|pdf|csv|tsv|zip|rar|7z|txt|md|rtf|odt|epub|json|xml|ya?ml|html?|css|js|ts|py|ipynb|sql|svg|ics|mp3|wav|m4a|ogg|flac|psd|ttf|apk|srt|vtt|png|jpe?g|webp|gif|mp4';
            const NAMED = new RegExp('[^\\/\\\\\\n:*?"<>|]{1,120}\\.(?:' + EXT + ')(?![\\w.])', 'i');
            const flat = t => (t || '').replace(/\s+/g, ' ').trim();
            const words = e => flat(Array.from(e.childNodes).map(c => c.nodeType === 3 ? c.data : c.nodeType === 1 && !c.matches('mat-icon,svg,style,script,.google-symbols') ? words(c) : '').join(' '));
            const seen = e => { const r = e.getBoundingClientRect(); return r.width > 1 && r.height > 1; };
            const out = new Map();
            const put = (el, name, button) => {
                name = flat(name).replace(/^(?:download|get|save)(?: (?:the|your))?(?: file)?:? +(?=\S+\.\w+$)/i, '').slice(0, 120);
                if (name && !Array.from(out.keys()).some(o => o.contains(el) || el.contains(o))) out.set(el, { name: name, button: button });
            };
            for (const b of root.querySelectorAll('a,button,[role="button"]')) {
                if (b.closest('pre,code-block,.cm-editor,nav,aside,header,form,[role="toolbar"],[role="dialog"]') || !seen(b)) continue;
                const href = b.tagName === 'A' ? b.getAttribute('href') || '' : '', said = words(b), label = flat(b.getAttribute('aria-label') || b.getAttribute('title'));
                const called = (NAMED.exec(b.getAttribute('download') || '') || NAMED.exec(said) || NAMED.exec(label) || [])[0];
                const direct = /^(?:sandbox:|blob:)/.test(href) || /\/mnt\/data\//.test(href) || (b.tagName === 'A' && b.hasAttribute('download') && !b.querySelector('img,video'));
                if (direct || b.matches('.behavior-btn')) {
                    let last = ''; try { last = decodeURIComponent(href.split(/[?#]/)[0].split('/').pop()); } catch (e) {}
                    if (/^blob:/.test(href)) last = '';
                    put(b, called || (NAMED.test(last) ? last : '') || said || label, b);
                    continue;
                }
                if (b.tagName === 'A' && href && !/^(?:#|javascript:)/i.test(href)) {
                    // An ordinary link to a file on the site of the AI itself.
                    let u; try { u = new URL(href, location.href); } catch (e) { continue; }
                    if (called && u.origin === location.origin && /file|download|artifact|attachment|asset/i.test(u.pathname)) put(b, called, b);
                    continue;
                }
                const wants = /^download\b/i.test(said) || /^download\b/i.test(label);
                if (!wants && !(called && said.length < 160 && /\bdownload\b/i.test(label))) continue;
                if (/\b(?:code|image|photo|picture|video|audio|all|as png|chat|table|full size)\b/i.test((said || label).replace(NAMED, ''))) continue;
                if (called) { put(b, called, b); continue; }
                // A card with a name, the kind of file and a button.
                for (let e = b.parentElement, i = 0; e && e !== root && i < 6; e = e.parentElement, i++) {
                    if (e.querySelector('pre,code-block,.cm-editor,table') || Array.from(e.querySelectorAll('img,video,canvas')).some(x => x.getBoundingClientRect().width >= 80)) break;
                    const t = words(e);
                    if (t.length > 200) break;
                    const whole = NAMED.exec(t), kind = t.match(new RegExp('(?:^|[^\\w.])(' + EXT + ')(?![\\w.])', 'i'));
                    if (whole) {
                        const own = Array.from(e.querySelectorAll('*')).filter(x => !x.children.length).map(x => NAMED.exec(flat(x.textContent))).find(x => x);
                        put(e, (own || whole)[0].replace(/ Download$/i, ''), b); break;
                    }
                    if (kind) {
                        const title = Array.from(e.querySelectorAll('*')).filter(x => !x.children.length && !b.contains(x)).map(x => flat(x.textContent)).find(x => x.length > 1);
                        if (title && title.toLowerCase() !== kind[1].toLowerCase()) { put(e, title + '.' + kind[1].toLowerCase(), b); break; }
                    }
                }
            }
            return out;
        }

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
            // Icons are often words in a special font: "content_copy" is drawn as two sheets of paper.
            const icon = el => !el.children.length && /symbol|icon/i.test(look(el).fontFamily) && /^\s*[a-z0-9_]+\s*$/.test(el.textContent);
            const words = el => el.nodeType === 3 ? el.textContent.replace(/\s+/g, ' ')
                : el.nodeType !== 1 || /^(SVG|SCRIPT|STYLE|TEMPLATE|MAT-ICON)$/i.test(el.tagName) || hidden(el) || icon(el) ? ''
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

            // ---- the page's own download buttons
            window.__limeSave = window.__limeSave || (() => {
                const wait = ms => new Promise(ok => setTimeout(ok, ms));
                const label = e => [e.getAttribute('aria-label'), e.getAttribute('title'), e.getAttribute('mattooltip'), e.getAttribute('data-test-id'), e.getAttribute('data-testid'), (e.innerText || '').slice(0, 60)].join(' ');
                const downloads = (root, video) => Array.from(root.querySelectorAll('button,a[download],[role="button"],[role="menuitem"]')).filter(b => {
                    const t = label(b).replace(/[-_]/g, ' ');
                    return (video ? /\bdownload|\bsave (?:video|to (?:device|phone|gallery|camera roll))/i : /\bdownload|\bsave (?:image|photo|picture)/i).test(t) &&
                        !(video ? /\b(code|pdf|csv|zip|app|image|photo|audio|all)\b/i : /\b(code|pdf|csv|zip|app|video|audio|all)\b/i).test(t) && !b.disabled;
                });
                /** Presses a download button and hands every file to [offer] before it is saved. That answers DONE, SOON for the last two seconds, or nothing. */
                const press = async (button, offer, seconds, enough) => {
                    const blobs = [], links = [], make = URL.createObjectURL, click = HTMLAnchorElement.prototype.click, send = HTMLAnchorElement.prototype.dispatchEvent, open = window.open;
                    const was = Object.getOwnPropertyDescriptor(HTMLAnchorElement.prototype, 'dispatchEvent');
                    window.__limePressing = true;
                    const take = a => { if (!a || !a.href || !(a.hasAttribute('download') || /^blob:/.test(a.href))) return false; links.push(a.href); return true; };
                    const stop = e => { const a = e.target && e.target.closest && e.target.closest('a[href]'); if (take(a)) e.preventDefault(); };
                    URL.createObjectURL = function(o) { if (o instanceof Blob) blobs.push(o); return make.call(URL, o); };
                    HTMLAnchorElement.prototype.click = function() { if (!take(this)) click.call(this); };
                    HTMLAnchorElement.prototype.dispatchEvent = function(e) { return e && e.type === 'click' && !this.isConnected && take(this) ? true : send.call(this, e); };
                    window.open = u => { if (u) links.push(String(new URL(u, location.href))); return null; };
                    document.addEventListener('click', stop, true);
                    try {
                        button.click();
                        const most = seconds * 5;
                        for (let i = 0; i < most && !(enough && enough()); i++) {
                            await wait(200);
                            while (blobs.length || links.length) {
                                const said = await offer(blobs.length ? { blob: blobs.shift() } : { url: links.shift() });
                                if (said === 'DONE') return true;
                                if (said === 'SOON') i = Math.max(i, most - 10);
                            }
                        }
                        return false;
                    } finally {
                        URL.createObjectURL = make; HTMLAnchorElement.prototype.click = click; delete HTMLAnchorElement.prototype.dispatchEvent; window.open = open;
                        if (was) Object.defineProperty(HTMLAnchorElement.prototype, 'dispatchEvent', was);
                        window.__limePressing = false;
                        document.removeEventListener('click', stop, true);
                    }
                };
                return { wait: wait, label: label, downloads: downloads, press: press };
            })();

            // ---- videos. Many sites show only a still with a play sign until it is tapped.
            const F = window.__limeFilm = window.__limeFilm || (() => {
                const isVideo = u => typeof u === 'string' && /^(https:|blob:)/.test(u) && u.length < 6000 && (/\.(mp4|webm|mov|m4v)(?:$|[?#&\/])/i.test(u) || /^https:\/\/video[\w.-]*\.fbcdn\.net\//.test(u) || /[?&](?:mime|type)=video/i.test(u));
                const own = v => Array.from(new Set([v.currentSrc, v.src].concat(Array.from(v.querySelectorAll('source')).map(s => s.src)).filter(u => /^(https:|blob:)/.test(u || ''))));
                const path = u => { try { return new URL(u, location.href).pathname; } catch (e) { return u; } };
                // The page's own data next to the still often has the address of the video.
                const search = (data, still) => {
                    const out = []; let steps = 0; const seen = new Set();
                    const walk = (o, key, depth) => {
                        if (steps++ > 4000 || o === null || o === undefined) return { near: false, found: [] };
                        if (typeof o === 'string') {
                            // The site can write its own addresses without its name.
                            if (/^\/[\w]/.test(o) && o.length < 4000 && (/\.(mp4|webm|mov|m4v)(?:$|[?#])/i.test(o) || (/\/.*\d/.test(o) && /(?:^|\.)(?:src|url|uri|href|(?:video|playable|playback|stream|download)_?(?:src|url|uri|href)\w*)$/i.test(key) && /video|media|asset|file|download/i.test(o) && !/thumb|poster|image|preview|cover|\.(png|jpe?g|webp|gif|svg)/i.test(o)))) o = location.origin + o;
                            const video = isVideo(o) || (/^(https:|blob:)/.test(o) && /video|playable|stream/i.test(key) && !/thumb|poster|image|preview[._]?(?:ur[il]|src|image)|cover|icon|avatar|share|page|permalink|captions?/i.test(key) && !/\.(png|jpe?g|webp|gif|svg|js|css|html?)(?:$|\?)/i.test(o));
                            const hit = video ? [{ url: o, rank: /hd|original|download|1080|source/i.test(key) ? 2 : /sd|low|preview/i.test(key) ? 0 : 1, near: false }] : [];
                            out.push(...hit);
                            return { near: Boolean(still) && /^(https:|blob:|data:)/.test(o) && path(o) === still, found: hit };
                        }
                        if (typeof o !== 'object' || depth > 7 || seen.has(o) || o.nodeType || o === window) return { near: false, found: [] };
                        seen.add(o);
                        let near = false, found = [];
                        for (const k of Object.keys(o).slice(0, 80)) {
                            if (/^(_owner|_store|return|child|sibling|stateNode|alternate|ref)$/.test(k)) continue;
                            let v; try { v = o[k]; } catch (e) { continue; }
                            const r = walk(v, Array.isArray(o) ? key : key.split('.').pop() + '.' + k, depth + 1);
                            near = near || r.near; found = found.concat(r.found);
                        }
                        // Only the smallest object with both of them says that they belong together.
                        if (near && found.length) { found.forEach(h => { h.near = true; }); return { near: false, found: [] }; }
                        return { near: near, found: found };
                    };
                    walk(data, '', 0);
                    return out;
                };
                const tile = n => {
                    const r = n.getBoundingClientRect(); let t = n;
                    for (let e = n.parentElement; e && e !== document.body; e = e.parentElement) {
                        const q = e.getBoundingClientRect();
                        if (q.width > r.width * 1.25 + 16 || q.height > r.height * 1.25 + 40) break;
                        t = e;
                    }
                    return t;
                };
                const cache = new WeakMap();
                const links = n => {
                    const src = n.currentSrc || n.src || n.poster || '', was = cache.get(n);
                    if (was && was.src === src && (was.list.length || Date.now() - was.at < 3000)) return was.list;
                    const box = tile(n), still = src || n.poster ? path(n.poster || src) : '';
                    let list = Array.from(box.querySelectorAll('a[href]')).concat(n.closest('a[href]') || []).map(a => a.href).filter(isVideo);
                    const key = Object.keys(n).find(k => /^__react(?:Fiber|InternalInstance)\$/.test(k));
                    let f = key ? n[key] : null, inside = true;
                    for (let i = 0; f && i < 40 && !list.length; i++, f = f.return) {
                        const dom = f.stateNode && f.stateNode.nodeType === 1 ? f.stateNode : null;
                        // Data from further up can belong to another part of the answer.
                        inside = inside && i < 6 && (!dom || box.contains(dom));
                        const hits = search(f.memoizedProps, still);
                        const good = hits.some(h => h.near) ? hits.filter(h => h.near) : inside && new Set(hits.map(h => path(h.url))).size <= 3 ? hits : [];
                        list = good.sort((a, b) => b.rank - a.rank).map(h => h.url);
                    }
                    list = Array.from(new Set(list));
                    cache.set(n, { src: src, list: list, at: Date.now() });
                    return list;
                };
                const playSign = n => {
                    const box = tile(n), r = n.getBoundingClientRect();
                    for (const e of [box].concat(Array.from(box.querySelectorAll('*')).slice(0, 60))) {
                        const name = [e.getAttribute('aria-label'), e.getAttribute('title')].join(' ');
                        if (/\bplay(?:back)?\b|\bwatch\b|\bvideo\b|ভিডিও/i.test(name) || /\bvideo\b|play-?(?:button|icon)/i.test((e.getAttribute('data-testid') || '').replace(/_/g, '-'))) return true;
                        const t = e.children.length ? '' : (e.textContent || '').trim();
                        if (/^\d{1,2}:\d{2}$/.test(t) || /^play_(arrow|circle)/.test(t) || /\.(mp4|mov|webm|m4v)$/i.test(t) || /\.(mp4|mov|webm|m4v)$/i.test(e.getAttribute('alt') || '')) return true;
                        if (e.tagName.toUpperCase() === 'SVG' && e !== n) {
                            const q = e.getBoundingClientRect();
                            if (q.width >= 12 && q.width < r.width * 0.5 && Math.abs(q.x + q.width / 2 - r.x - r.width / 2) < r.width * 0.08 && Math.abs(q.y + q.height / 2 - r.y - r.height / 2) < r.height * 0.08) return true;
                        }
                    }
                    return false;
                };
                return { isVideo: isVideo, own: own, tile: tile, links: links, playSign: playSign };
            })();
            const nameOf = n => (n.getAttribute('alt') || n.getAttribute('aria-label') || '').replace(/[\[\]()"\n<>]/g, ' ').replace(/\s+/g, ' ').trim().slice(0, 120);
            function film(video, still) {
                const el = still || video, src = still ? still.currentSrc || still.src || '' : video.poster || '';
                if (drawn.has(video || el) || drawn.has(src || el)) return '';
                drawn.add(video || el).add(src || el);
                const r = el.getBoundingClientRect();
                let id = Object.keys(pics).find(k => pics[k].film && (pics[k].el === el || (src && pics[k].src === src)));
                if (!id) { id = String(Object.keys(pics).length + 1); pics[id] = { film: true }; }
                Object.assign(pics[id], { el: el, src: src, video: video });
                return '\n\n![' + nameOf(el) + '](film:' + id + ' "' + Math.round(r.width) + 'x' + Math.round(r.height) + '")\n\n';
            }
            /** A VIDEO, or an IMG that stands for one. Returns null for anything else. */
            function filmIn(n) {
                const r = n.getBoundingClientRect();
                if (n.tagName === 'VIDEO') {
                    const still = Array.from(F.tile(n).querySelectorAll('img')).find(i => i.getBoundingClientRect().width > r.width * 0.7 && (i.currentSrc || i.src));
                    return r.width >= 80 && r.height >= 60 ? film(n, still) : '';
                }
                if (n.tagName !== 'IMG' || r.width < 80 || r.height < 60) return null;
                const video = F.tile(n).querySelector('video');
                return video || F.links(n).length || F.playSign(n) ? film(video, n) : null;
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
                const video = filmIn(n);
                if (video !== null) return video;
                const key = src || n;
                if (drawn.has(key)) return '';
                drawn.add(key);
                let id = Object.keys(pics).find(k => !pics[k].film && (src ? pics[k].src === src : pics[k].el === n));
                if (!id) { id = String(Object.keys(pics).length + 1); pics[id] = { src: src }; }
                pics[id].el = n;
                return '\n\n![' + nameOf(n) + '](lime:' + id + ' "' + w + 'x' + h + '")\n\n';
            }
            const pictures = (n, least) => Array.from(n.querySelectorAll('img,canvas,video')).map(e => !shown(e) ? '' : e.tagName === 'VIDEO' ? filmIn(e) : picture(e, least)).join('');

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

            // ---- a text that the AI wrote into a box of its own, such as a prompt or an email. Not a field to fill in.
            const writings = new Map(), written = [];
            for (const c of root.querySelectorAll('textarea,[role="textbox"],[contenteditable="true"],.ProseMirror')) {
                if (c.tagName === 'INPUT' || c.closest('pre,code-block,.cm-editor') || written.some(o => o.contains(c)) || !shown(c)) continue;
                const text = (c.tagName === 'TEXTAREA' ? c.value : c.innerText || '').replace(/\u00a0/g, ' ').trim();
                if (!text) continue;
                // Its card has a title and buttons above the text, and not much else.
                let card = c;
                for (let e = c.parentElement; e && e !== root && card === c; e = e.parentElement) {
                    if (Array.from(e.childNodes).filter(k => !k.contains(c)).map(words).join(' ').trim().length > 60) break;
                    if (Array.from(e.querySelectorAll('button,[role="button"]')).some(b => !c.contains(b))) card = e;
                }
                const copies = Array.from(card.querySelectorAll('button,[role="button"]')).some(b => /copy/i.test([b.getAttribute('aria-label'), b.title, b.getAttribute('data-testid'), b.innerText].join(' ')));
                if (text.length < 80 && !copies && !c.readOnly && c.getAttribute('contenteditable') !== 'false') continue;
                written.push(c);
                writings.set(card, c);
            }
            function writing(c) {
                let t = c.tagName === 'TEXTAREA' ? c.value : '';
                if (!t) {
                    const texts = document.createTreeWalker(c, 4);
                    let plain = !c.querySelector('p,li,div,h1,h2,h3');
                    for (let n = texts.nextNode(); n && !plain; n = texts.nextNode()) plain = /\S[^\S\n]*\n\s*\S/.test(n.data) && /^pre/.test(look(n.parentElement).whiteSpace);
                    t = plain ? c.innerText : tidy(kids(c, false));
                }
                t = t.replace(/\u00a0/g, ' ').replace(/\n{3,}/g, '\n\n').trim();
                const mark = t.includes('```') ? '````' : '```';
                return '\n\n' + mark + 'writing\n' + t + '\n' + mark + '\n\n';
            }

            // ---- the browser of the AI's own computer, and the pages it shows there. The card has a button to look at it.
            const views = new Map();
            const SEE = /^(?:open|view|watch|show|see)(?: (?:the|its|live|my|muse['’]?s|agent['’]?s))* (?:browser|computer|screen|live view|desktop)(?: live)?$|^watch live$|^(?:take (?:over|control)|control)(?: of)?(?: the)? (?:browser|computer)$|^take (?:over|control)$/i;
            const ADDRESS = /https?:\/\/[^\s"'<>]+|\blocalhost(?::\d+)?(?:\/\S*)?|\b(?:[a-z0-9-]+\.)+(?:com|org|net|io|ai|app|dev|co|site|page|info|me|bd|in|uk)\b(?:\/\S*)?/i;
            const atMuse = /(?:^|\.)(?:muse|meta)\.ai$/i.test(location.hostname);
            const linkOf = a => a && /^https?:/.test(a.href || '') ? a.href : '';
            for (const b of root.querySelectorAll('button,[role="button"],a')) {
                if (b.closest('pre,code-block,.cm-editor') || !shown(b) || Array.from(views.keys()).some(o => o.contains(b))) continue;
                const label = (b.getAttribute('aria-label') || '').trim(), said = wordsOf(b);
                const inText = b.closest('p,li,td,h1,h2,h3,h4');
                const keep = (e, title, url) => { for (const o of Array.from(views.keys())) if (e.contains(o)) views.delete(o); views.set(e, { title: (/^https?:/.test(url) || title === url ? title.replace(url, '') : title).trim().slice(0, 140), url: url }); };
                if (SEE.test(said) || SEE.test(label)) {
                    if (b.tagName === 'A' && inText) continue;
                    const own = SEE.test(said) ? '' : said;
                    const rest = n => n === b ? own : Array.from(n.childNodes).map(k => k === b ? own : k.nodeType !== 1 ? words(k) : k.tagName === 'BUTTON' || k.getAttribute('role') === 'button' ? '' : k.querySelector('button,[role="button"]') || k.contains(b) ? rest(k) : words(k)).join(' ').replace(/\s+/g, ' ').trim();
                    const fits = e => e !== root && rest(e).length <= 140 && !e.querySelector('pre,code-block,table,ul,ol');
                    let e = b;
                    while (rest(e).length < 2 && e.parentElement && e.parentElement !== root && fits(e.parentElement)) e = e.parentElement;
                    const title = rest(e);
                    // The picture over the name belongs to the card.
                    while (e.parentElement && e.parentElement !== root && rest(e.parentElement) === title && fits(e.parentElement)) e = e.parentElement;
                    const address = title.match(ADDRESS);
                    keep(e, title, linkOf(b.closest('a')) || linkOf(e.querySelector('a')) || (address ? address[0] : ''));
                } else if (atMuse && !inText && b.tagName === 'A' && linkOf(b) && said && said.length <= 300 && (b.querySelector('img,canvas,video') || Array.from(b.querySelectorAll('div,p,h1,h2,h3,h4')).filter(k => !k.querySelector('div,p,h1,h2,h3,h4') && wordsOf(k)).length > 1)) {
                    keep(b, (b.innerText || '').trim().split('\n').map(l => l.trim()).find(l => l.length > 2) || said, linkOf(b));
                } else if (atMuse && b.tagName !== 'A' && !b.closest('a') && said.length <= 200 && ADDRESS.test(said) && !/\.(?:pdf|docx?|xlsx?|pptx?|zip|csv|txt|png|jpe?g|mp[34])\b/i.test(said)) {
                    keep(b, said, said.match(ADDRESS)[0]);
                }
            }
            const inView = b => Array.from(views.keys()).some(o => o.contains(b));

            const files = limeFiles(root);
            // ---- a small app or a document that the AI made. The page shows a card with its name and a button to open it.
            const apps = new Map();
            for (const b of root.querySelectorAll('button,[role="button"],a')) {
                if (Array.from(files.keys()).some(f => f.contains(b) && !/^(?:open|view|preview)/i.test(wordsOf(b)))) continue;
                if (inView(b) || b.closest('pre,code-block,.cm-editor') || (b.tagName === 'A' && b.closest('p,li,td')) || !shown(b)) continue;
                const label = (b.getAttribute('aria-label') || '').trim(), said = wordsOf(b);
                const whole = /\b(?:artifact|canvas|immersive)\b|^preview contents$/i.test(label) && said.length > 2 && said.length <= 160 && !/^(?:open|view|preview|close)\b.{0,12}$/i.test(said);
                if (whole) { apps.set(b, (b.innerText || '').trim().split('\n').map(l => l.trim()).find(l => l.length > 2) || said); continue; }
                if (!/^(?:open|view|preview|launch|try it)(?: (?:it|app|preview|canvas|artifact|in canvas|document|website))?$/i.test(said || label)) continue;
                let e = b.parentElement;
                const rest = n => Array.from(n.childNodes).map(function take(k) { return k === b || (k.nodeType === 1 && (k.tagName === 'BUTTON' || k.getAttribute('role') === 'button')) ? '' : k.nodeType === 1 && k.contains(b) ? rest(k) : words(k); }).join(' ').replace(/\s+/g, ' ').trim();
                while (e && e !== root && rest(e).length < 2) e = e.parentElement;
                if (!e || e === root || e.closest('pre,code-block') || rest(e).length > 140 || e.querySelector('pre,code-block,.cm-editor,table') || (e.parentElement !== root && e.parentElement.querySelector('pre,.cm-editor'))) continue;
                const title = rest(e);
                // The preview under the name belongs to the card.
                while (e.parentElement && e.parentElement !== root && rest(e.parentElement) === title) e = e.parentElement;
                if (!Array.from(apps.keys()).some(o => o.contains(e))) apps.set(e, title);
            }

            const controls = Array.from(root.querySelectorAll(CONTROLS)).filter(c => {
                if (written.some(w => w.contains(c))) return false;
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
                    if (inner && (!names.has(n) || mine.some(c => n.contains(c)))) return Array.from(n.childNodes).forEach(scan);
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
                if (n !== root && (hidden(n) || icon(n))) return '';
                if (writings.has(n)) return writing(writings.get(n));
                if (views.has(n)) { const v = views.get(n); return pictures(n, 80) + '\n\n<LimeBrowser title="' + esc(v.title) + '" url="' + esc(v.url) + '"/>\n\n'; }
                if (files.has(n)) return '\n\n<LimeFile name="' + esc(files.get(n).name) + '"/>\n\n';
                if (apps.has(n)) return '\n\n<LimeApp title="' + esc(apps.get(n)) + '"/>\n\n';
                if (forms.has(n)) { forms.delete(n); const t = form(n); forms.set(n, true); return t; }
                if (n.matches('.katex,.katex-display,.math-block,.math-inline,math')) return formula(n);
                if (n.getAttribute('aria-hidden') === 'true') return tag === 'SVG' ? '' : pictures(n, 100);
                if (tag === 'IMG') return picture(n, 40);
                if (tag === 'SVG' || tag === 'CANVAS') return picture(n, 100);
                if (tag === 'VIDEO') return filmIn(n);
                if (/^(IFRAME|AUDIO|OBJECT|EMBED)$/.test(tag)) {
                    const r = n.getBoundingClientRect();
                    if (atMuse && tag === 'IFRAME' && /^https:/.test(n.src || '') && r.width >= 100 && r.height >= 60) return '\n\n<LimeBrowser title="' + esc(n.title || '') + '" url="' + esc(n.src) + '"/>\n\n';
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
            function tidy(t) { return t.replace(/[ \t]+/g, ' ').replace(/ +\n/g, '\n').replace(/\n +/g, '\n').replace(/(\]\([^)\n]*\)) (?=[,.;:!?।)])/g, '$1').replace(/\n{3,}/g, '\n\n'); }
            const parts = walk(root, false).split(/(^(`{3,})[^\n]*\n[\s\S]*?\n\2$)/m);
            let out = '';
            for (let i = 0; i < parts.length; i += 3) {
                out += tidy(parts[i]);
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
                    const bin = atob($chunkJson);
                    const bytes = new Uint8Array(bin.length);
                    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
                    window.__limeFiles[$idJson].chunks.push(bytes);
                }
            })();
        """.trimIndent()
    }

    /**
     * Gives the files to the page and waits until it has them. The result is in window.__limeAttach.
     * Some pages keep only the last one of several files, so they get them [oneByOne].
     */
    fun buildCommitFilesJs(fileIds: List<String>, oneByOne: Boolean, run: String): String {
        val idsArray = fileIds.joinToString(",") { JSONObject.quote(it) }
        val runJson = JSONObject.quote(run)
        return """
            (function() {
                const job = window.__limeAttach = { run: $runJson, state: 'RUNNING', got: -1 };
                const store = window.__limeFiles || {};
                const files = [];
                for (const id of [$idsArray]) {
                    const entry = store[id];
                    if (!entry) continue;
                    files.push(new File(entry.chunks, entry.name, { type: entry.mime || 'application/octet-stream' }));
                    delete store[id];
                }
                const sleep = ms => new Promise(r => setTimeout(r, ms));
                const until = async (test, ms) => { for (const end = Date.now() + ms; Date.now() < end; await sleep(150)) if (test()) return true; return test(); };
                const seen = e => { const r = e.getBoundingClientRect(); return r.width >= 16 && r.height >= 16 && getComputedStyle(e).visibility !== 'hidden'; };
                const editor = () => {
                    const all = Array.from(document.querySelectorAll('#prompt-textarea, div.ProseMirror[contenteditable="true"], rich-textarea div[contenteditable="true"], textarea, div[contenteditable="true"]'));
                    return all.filter(e => !e.closest('[data-message-author-role],[data-turn],.markdown,model-response')).filter(seen).pop() || all[0] || null;
                };
                // The part of the page with the box to write in, where the chosen files are shown.
                const tray = () => {
                    let box = editor();
                    for (let e = box, i = 0; e && e !== document.body && !/^(?:MAIN|BODY)/.test(e.tagName) && i < 9; e = e.parentElement, i++) {
                        if (e.getBoundingClientRect().height > innerHeight * 0.6) break;
                        box = e;
                    }
                    return box;
                };
                const count = sel => { const box = tray(); return box ? Array.from(box.querySelectorAll(sel)).filter(seen).length : 0; };
                const pictures = () => count('img,video,canvas,[style*="background-image"]');
                const crosses = () => count('button[aria-label*="remove" i],button[aria-label*="delete" i],button[aria-label*="close" i],button[aria-label*="clear" i],[role="button"][aria-label*="remove" i]');
                const hadPictures = pictures(), hadCrosses = crosses();
                const there = () => Math.max(pictures() - hadPictures, crosses() - hadCrosses, 0);
                const loading = () => count('[role="progressbar"],progress,[aria-busy="true"],[class*="spinner" i],[class*="animate-spin"]') > 0;
                const takes = (input, file) => !input.accept || input.accept.split(',').map(a => a.trim().toLowerCase()).some(a => a === '*/*' || a === file.type || (a.endsWith('/*') && file.type.startsWith(a.slice(0, -1))) || (a.startsWith('.') && file.name.toLowerCase().endsWith(a)));
                const parcel = list => { const dt = new DataTransfer(); list.forEach(f => dt.items.add(f)); return dt; };
                const chosen = list => {
                    const worth = i => (list.every(f => takes(i, f)) ? 4 : 0) + (i.multiple || list.length < 2 ? 2 : 0) + (i.hasAttribute('capture') ? 0 : 1);
                    return Array.from(document.querySelectorAll('input[type="file"]')).sort((a, b) => worth(b) - worth(a));
                };
                const give = list => {
                    const dt = parcel(list);
                    for (const input of chosen(list)) {
                        try {
                            input.files = dt.files;
                            input.dispatchEvent(new Event('input', { bubbles: true }));
                            input.dispatchEvent(new Event('change', { bubbles: true }));
                            return;
                        } catch (e) {}
                    }
                    (editor() || document.body).dispatchEvent(new DragEvent('drop', { bubbles: true, cancelable: true, dataTransfer: dt }));
                };
                const settle = async () => { await sleep(300); await until(() => !loading(), 120000); };
                (async () => {
                    const all = files.length, input = chosen(files)[0];
                    if (all < 2 || !($oneByOne || (input && !input.multiple))) {
                        if (all) give(files);
                        await until(() => there() >= all, 4000);
                        await settle();
                    } else {
                        let shows = true;
                        for (let i = 0; i < all; i++) {
                            give([files[i]]);
                            // A page that shows nothing here gets a moment for each file.
                            const came = await until(() => there() > i, shows ? 5000 : 2500);
                            if (i === 0) shows = came;
                            await settle();
                            await sleep(500);
                        }
                        // The page took the place of one file for the next. Pasted ones are added more often.
                        for (let i = 0; shows && i < all - 1 && there() < all; i++) {
                            const had = there(), box = editor();
                            if (!box) break;
                            box.focus();
                            box.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: parcel([files[i]]) }));
                            if (!await until(() => there() > had, 4000)) break;
                            await settle();
                        }
                    }
                    job.got = there();
                    job.state = 'DONE';
                })().catch(e => { job.why = String(e).slice(0, 80); job.state = 'DONE'; });
                return 'STARTED';
            })();
        """.trimIndent()
    }

    fun buildAttachStateJs(run: String): String =
        "JSON.stringify((window.__limeAttach || {}).run === ${JSONObject.quote(run)} ? window.__limeAttach : { state: 'LOST' })"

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

    /**
     * Opens a new chat with the page's own button, which can be in its menu. Muse calls it a side
     * chat. Called again with the same [run] until "state" is OK or FAILED. LOST pages start over.
     */
    fun buildOpenNewChatJs(run: String): String {
        val runJson = JSONObject.quote(run)
        return """
            (function() {
                const run = $runJson;
                if ((window.__limeFresh || {}).run === run) return JSON.stringify(window.__limeFresh);
                const job = window.__limeFresh = { run: run, state: 'RUNNING', why: '' };
                const wait = ms => new Promise(ok => setTimeout(ok, ms));
                const NEW = /^\W*(?:(?:start|create|open|begin)\s+)?(?:an?\s+)?(?:new\s+(?:side[\s-]*)?(?:chat|conversation|thread)|side[\s-]*chat)(?:\s+(?:button|ctrl|shift|cmd|alt)\b.*)?\W*$|^\W*(?:compose|new)\W*$/i;
                const NEW_ID = /(?:new|create|start|compose)[-_]?(?:side[-_]?)?(?:chat|thread|conversation)|compose/i;
                const MENU = /^\W*(?:open|show|toggle|expand)?\s*(?:the\s+)?(?:main\s+|navigation\s+|chat\s+)?(?:menu|side\s?bar|navigation|chats|chat history|history|conversations)\b/i;
                const box = () => Array.from(document.querySelectorAll('textarea,[contenteditable="true"]')).filter(e => e.getBoundingClientRect().width > 60).pop();
                const seen = e => { const r = e.getBoundingClientRect(), s = getComputedStyle(e); return r.width > 8 && r.height > 8 && r.right > 0 && r.left < innerWidth && s.visibility !== 'hidden' && s.pointerEvents !== 'none' && !e.disabled; };
                const name = e => [e.getAttribute('aria-label'), e.getAttribute('title'), (e.innerText || '').trim()].filter(Boolean)[0] || '';
                const controls = () => Array.from(document.querySelectorAll('button,a,[role="button"],[role="menuitem"],[role="link"]')).filter(seen);
                // The words of the chat itself are no buttons of the page.
                const inChat = e => Boolean(e.closest('p,pre,[role="log"],[role="article"],article,form'));
                const fresh = () => {
                    const all = controls().filter(e => !inChat(e) && !/delete|rename|search/i.test(name(e)));
                    return all.find(e => name(e).length < 40 && NEW.test(name(e))) ||
                        all.find(e => NEW_ID.test((e.getAttribute('data-testid') || '') + ' ' + (e.id || ''))) ||
                        all.find(e => e.tagName === 'A' && /\/(?:new|compose)(?:[\/?#]|$)/.test(e.getAttribute('href') || ''));
                };
                // A pencil in a square is drawn without a name on some pages. It stands at the top of the open menu.
                const pencil = () => controls().filter(e => !inChat(e) && !name(e) && e.querySelector('svg') && /edit|pencil|compose|note|square-?pen/i.test(e.innerHTML.slice(0, 3000).replace(/\sd="[^"]*"/g, '')))[0];
                const menu = () => {
                    const top = controls().filter(e => !inChat(e) && e.getBoundingClientRect().top < 140);
                    return top.find(e => MENU.test(name(e))) || top.filter(e => e.querySelector('svg') && e.getBoundingClientRect().left < 80 && !/back|close|home/i.test(name(e))).sort((a, b) => a.getBoundingClientRect().left - b.getBoundingClientRect().left)[0];
                };
                const until = async (test, ms) => { for (let t = 0; t < ms; t += 150) { const r = test(); if (r) return r; await wait(150); } return test(); };
                const escape = () => (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true }));
                const chat = () => { const b = box(), m = (b && b.closest('main')) || document.querySelector('main') || document.body; return (m.innerText || '').replace(/\s+/g, ' ').trim(); };
                (async () => {
                    const place = location.href, before = chat();
                    let button = fresh(), opened = false;
                    if (!button) {
                        const m = menu();
                        if (m) { m.click(); opened = true; button = await until(() => fresh() || pencil(), 4000); }
                    }
                    if (!button) {
                        job.why = controls().filter(e => !inChat(e)).map(name).map(t => t.split('\n')[0].slice(0, 20)).filter(t => t).slice(0, 8).join(', ') || 'no buttons';
                        if (opened) escape();
                        throw 0;
                    }
                    button.click();
                    // Some pages ask first what kind of chat it should be.
                    const bits = before.length < 200 ? [] : [0.3, 0.5, 0.7].map(p => before.substr(Math.floor(before.length * p), 40));
                    const changed = () => { if (!box()) return false; if (location.href !== place) return true; const now = chat(); return bits.length > 0 && !bits.some(b => now.includes(b)); };
                    let ok = await until(changed, 4000);
                    if (!ok) {
                        const again = fresh();
                        if (again && again !== button) { again.click(); ok = await until(changed, 5000); }
                    }
                    // A chat that was empty before looks the same afterwards.
                    if (!ok && before.length > 400) { job.why = 'the new chat did not open'; throw 0; }
                    await wait(500);
                })().then(() => { job.state = 'OK'; }, () => { job.state = 'FAILED'; });
                return JSON.stringify(job);
            })();
        """.trimIndent()
    }

    /**
     * Presses the button that shows the browser of the AI's own computer. "state" is OK, NONE, or
     * URL when it is a page of its own. [PRESSED_JS] tells later what became of it. An [isLoose]
     * search also takes a card that is only like it, and looks further up in the chat.
     */
    fun buildSeeBrowserJs(title: String, url: String, isLoose: Boolean = false): String {
        val titleJson = JSONObject.quote(title)
        val urlJson = JSONObject.quote(url)
        return """
            (function() {
                // The page before it still stands for a moment when another one loads.
                if (window.__limeOld) return JSON.stringify({ state: 'NONE' });
                const title = $titleJson, address = $urlJson, loose = $isLoose;
                const flat = t => (t || '').replace(/\s+/g, ' ').trim();
                const seen = e => { const r = e.getBoundingClientRect(); return r.width > 8 && r.height > 8 && getComputedStyle(e).visibility !== 'hidden'; };
                const SEE = /^(?:open|view|watch|show|see)(?: (?:the|its|live|my|muse['’]?s|agent['’]?s))* (?:browser|computer|screen|live view|desktop)(?: live)?$|^watch live$|^(?:take (?:over|control)|control)(?: of)?(?: the)? (?:browser|computer)$|^take (?:over|control)$/i;
                const said = b => [flat(b.innerText), flat(b.getAttribute('aria-label'))];
                const all = Array.from(document.querySelectorAll('button,[role="button"],a')).filter(b => seen(b) && !b.closest('nav,aside,header,pre,code-block'));
                const bare = t => (t || '').replace(/\s+/g, '');
                // The card shows its name and what it is in two lines, and here both are one text. So spaces do not count.
                const near = b => { for (let e = b, i = 0; e && i < 7; e = e.parentElement, i++) { const t = bare(e.textContent); if (title && t.includes(bare(title))) return i; if (t.length > 400) break; } return -1; };
                // To watch comes before to take over. The newest one wins.
                const rank = b => said(b).some(t => /^(?:take|control)/i.test(t)) ? 1 : 0;
                let list = all.filter(b => said(b).some(t => SEE.test(t)));
                if (title && list.some(b => near(b) >= 0)) list = list.filter(b => near(b) >= 0);
                let best = list.reverse().sort((a, b) => rank(a) - rank(b))[0];
                if (!best && address) best = all.filter(b => b.href === address || said(b).some(t => t.includes(address.replace(/^https?:\/\//, '')))).pop();
                if (!best) {
                    // Long chats only keep the messages near the screen on the page. This goes up bit by bit.
                    if (loose) {
                        const tall = Array.from(document.querySelectorAll('main,div,section')).filter(e => e.scrollHeight > e.clientHeight + 40 && e.clientHeight > 200 && /auto|scroll/.test(getComputedStyle(e).overflowY)).sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight)[0] || document.scrollingElement;
                        if (tall) tall.scrollTop -= tall.clientHeight * 0.8;
                    }
                    return JSON.stringify({ state: 'NONE' });
                }
                const link = best.closest('a');
                if (link && /^https?:/.test(link.href) && !/#$/.test(link.getAttribute('href'))) return JSON.stringify({ state: 'URL', url: link.href });
                // A second window would take the place of the chat. The app opens it by itself.
                if (!window.__limeOpen) window.__limeOpen = window.open;
                clearTimeout(window.__limeOpenEnd);
                window.__limeOpenEnd = setTimeout(() => { window.open = window.__limeOpen; window.__limeOpen = null; }, 8000);
                window.__limeWindow = '';
                const note = u => { try { const a = new URL(String(u || ''), location.href).href; if (/^https?:/.test(a)) window.__limeWindow = a; } catch (e) {} };
                window.open = u => {
                    if (u) note(u);
                    const place = { assign: note, replace: note, get href() { return window.__limeWindow; }, set href(v) { note(v); } };
                    return { closed: false, focus() {}, blur() {}, close() {}, postMessage() {}, get location() { return place; }, set location(v) { note(v); } };
                };
                best.scrollIntoView({ block: 'center' });
                // What is there before, so that it can be seen whether something opens.
                if (window.__limePress) window.__limePress.watch.disconnect();
                const press = window.__limePress = { button: best, from: location.href, added: [] };
                press.watch = new MutationObserver(list => { for (const m of list) { if (m.type === 'attributes') press.added.push(m.target); else for (const n of m.addedNodes) if (n.nodeType === 1) press.added.push(n); } if (press.added.length > 4000) press.watch.disconnect(); });
                const hiddenBefore = new Set(Array.from(document.querySelectorAll('[role="dialog"],[aria-modal],dialog,aside,[hidden],[data-state],iframe')).filter(e => !seen(e)));
                press.isNew = e => hiddenBefore.has(e);
                press.watch.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['open', 'hidden', 'class', 'style', 'data-state', 'aria-hidden'] });
                best.click();
                return JSON.stringify({ state: window.__limeWindow ? 'URL' : 'OK', url: window.__limeWindow });
            })();
        """.trimIndent()
    }

    /**
     * Whether the pressed button opened something: OPEN, URL, or SAME when nothing happened. The
     * button is then at "x" and "y", as parts of the width and height, for a real tap.
     */
    const val PRESSED_JS = """
            (function() {
                const press = window.__limePress;
                if (!press) return JSON.stringify({ state: 'OPEN' });
                if (window.__limeWindow) return JSON.stringify({ state: 'URL', url: window.__limeWindow });
                const big = e => { if (!e.isConnected || e.contains(press.button)) return false; const r = e.getBoundingClientRect(); return r.width > innerWidth * 0.5 && r.height > innerHeight * 0.3 && r.bottom > 0 && r.top < innerHeight && getComputedStyle(e).visibility !== 'hidden'; };
                const own = e => e.matches('iframe,[role="dialog"],[aria-modal="true"],dialog') || e.querySelector('iframe,[role="dialog"],[aria-modal="true"],dialog') || /fixed|absolute/.test(getComputedStyle(e).position);
                if (location.href !== press.from || !press.button.isConnected || press.added.some(e => big(e) && (own(e) || press.isNew(e)))) return JSON.stringify({ state: 'OPEN' });
                const r = press.button.getBoundingClientRect(), x = r.left + r.width / 2, y = r.top + r.height / 2;
                const top = document.elementFromPoint(x, y);
                if (!top || !(press.button.contains(top) || top.contains(press.button))) return JSON.stringify({ state: top ? 'OPEN' : 'SAME', x: -1, y: -1 });
                const v = window.visualViewport || { offsetLeft: 0, offsetTop: 0, width: innerWidth, height: innerHeight };
                return JSON.stringify({ state: 'SAME', x: (x - v.offsetLeft) / v.width, y: (y - v.offsetTop) / v.height });
            })();
    """

    /** Closes the window with the browser again, so that the page shows its chat. */
    const val LEAVE_BROWSER_JS = """
            (function() {
                const seen = e => { const r = e.getBoundingClientRect(); return r.width > 8 && r.height > 8 && getComputedStyle(e).visibility !== 'hidden'; };
                const flat = t => (t || '').replace(/\s+/g, ' ').trim();
                const CLOSE = /^(?:close|back|go back|minimi[sz]e|exit|done|hide|collapse)(?: (?:the )?(?:browser|computer|viewer|window|dialog|panel|preview|view|full ?screen))?$/i;
                const isClose = b => CLOSE.test(flat(b.getAttribute('aria-label'))) || CLOSE.test(flat(b.innerText));
                const buttons = e => Array.from(e.querySelectorAll('button,[role="button"]')).filter(seen);
                const open = Array.from(document.querySelectorAll('[role="dialog"],[aria-modal="true"],dialog[open]')).filter(seen).reverse();
                // Without a dialog, the window is what has the buttons to steer the browser.
                const steer = buttons(document).find(b => /^(?:take (?:over|control)|stop the task|return control|give back|release)\b/i.test(flat(b.innerText) || flat(b.getAttribute('aria-label'))));
                for (let e = steer && steer.parentElement; e && e !== document.body && !e.contains(document.querySelector('textarea,[contenteditable="true"]')); e = e.parentElement) open.push(e);
                for (const e of open) { const b = buttons(e).find(isClose); if (b) { b.click(); return 'OK'; } }
                if (open.length) (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, bubbles: true }));
                return 'NONE';
            })();
    """

    /** Presses the button that opens the app or document [title] on its page. The answer is as in [buildSeeBrowserJs]. */
    fun buildOpenAppJs(title: String, isLoose: Boolean = false): String {
        val textJson = JSONObject.quote(title)
        return """
            (function() {
                // The page before it still stands for a moment when another one loads.
                if (window.__limeOld) return JSON.stringify({ state: 'NONE' });
                const title = $textJson, loose = $isLoose;
                const flat = t => (t || '').replace(/\s+/g, ' ').trim();
                const seen = e => { const r = e.getBoundingClientRect(); return r.width > 8 && r.height > 8 && getComputedStyle(e).visibility !== 'hidden'; };
                const OPEN = /^(?:open|view|preview|launch|try it)(?: (?:it|app|preview|canvas|artifact|in canvas|document|website))?$/i;
                const name = b => flat(Array.from(b.childNodes).map(c => c.nodeType === 3 ? c.data : c.nodeType === 1 && !c.matches('mat-icon,svg,.google-symbols') && !/symbol|icon/i.test(getComputedStyle(c).fontFamily) ? c.textContent : '').join(' '));
                const all = Array.from(document.querySelectorAll('button,[role="button"],a')).filter(b => seen(b) && !b.closest('nav,aside,header,pre,code-block'));
                const labelled = b => /\b(?:artifact|canvas|immersive)\b|^preview contents$/i.test(b.getAttribute('aria-label') || '');
                const cards = all.filter(b => OPEN.test(name(b)) || OPEN.test(flat(b.getAttribute('aria-label'))) || labelled(b));
                // The button whose card has this name. The newest one wins.
                const bare = t => (t || '').replace(/\s+/g, '');
                // The card shows its name and what it is in two lines, and here both are one text. So spaces do not count.
                const near = b => { for (let e = b, i = 0; e && i < 7; e = e.parentElement, i++) { const t = bare(e.textContent); if (title && t.includes(bare(title))) return i; if (t.length > 400) break; } return -1; };
                let best = title ? cards.filter(b => near(b) >= 0).reverse().sort((a, b) => near(a) - near(b))[0] : cards.pop();
                if (!best && title) {
                    const w = document.createTreeWalker(document.body, 4);
                    for (let t = w.nextNode(); t; t = w.nextNode()) if (flat(t.data) === title && seen(t.parentElement) && !t.parentElement.closest('nav,aside,header')) best = t.parentElement.closest('button,[role="button"],a') || t.parentElement;
                }
                // After a while the card with the most words in common is good enough, and then the newest one.
                if (!best && loose) {
                    const wanted = title.toLowerCase().split(/[^\p{L}\p{N}]+/u).filter(w => w.length > 2);
                    const score = b => { let e = b; while (e.parentElement && bare(e.parentElement.textContent).length < 300) e = e.parentElement; const t = e.textContent.toLowerCase(); return wanted.filter(w => t.includes(w)).length; };
                    const list = cards.map(b => [score(b), b]).reverse().sort((a, b) => b[0] - a[0]);
                    if (list.length && list[0][0] >= Math.max(1, wanted.length / 2)) best = list[0][1];
                }
                if (!best) {
                    // Long chats only keep the messages near the screen on the page. This goes up bit by bit.
                    if (loose) {
                        const tall = Array.from(document.querySelectorAll('main,div,section')).filter(e => e.scrollHeight > e.clientHeight + 40 && e.clientHeight > 200 && /auto|scroll/.test(getComputedStyle(e).overflowY)).sort((a, b) => b.clientWidth * b.clientHeight - a.clientWidth * a.clientHeight)[0] || document.scrollingElement;
                        if (tall) tall.scrollTop -= tall.clientHeight * 0.8;
                    }
                    return JSON.stringify({ state: 'NONE' });
                }
                const link = best.closest('a');
                if (link && /^https?:/.test(link.href) && !/#$/.test(link.getAttribute('href'))) return JSON.stringify({ state: 'URL', url: link.href });
                // A second window would take the place of the chat. The app opens it by itself.
                if (!window.__limeOpen) window.__limeOpen = window.open;
                clearTimeout(window.__limeOpenEnd);
                window.__limeOpenEnd = setTimeout(() => { window.open = window.__limeOpen; window.__limeOpen = null; }, 8000);
                window.__limeWindow = '';
                const note = u => { try { const a = new URL(String(u || ''), location.href).href; if (/^https?:/.test(a)) window.__limeWindow = a; } catch (e) {} };
                window.open = u => {
                    if (u) note(u);
                    const place = { assign: note, replace: note, get href() { return window.__limeWindow; }, set href(v) { note(v); } };
                    return { closed: false, focus() {}, blur() {}, close() {}, postMessage() {}, get location() { return place; }, set location(v) { note(v); } };
                };
                best.scrollIntoView({ block: 'center' });
                // What is there before, so that it can be seen whether something opens.
                if (window.__limePress) window.__limePress.watch.disconnect();
                const press = window.__limePress = { button: best, from: location.href, added: [] };
                press.watch = new MutationObserver(list => { for (const m of list) { if (m.type === 'attributes') press.added.push(m.target); else for (const n of m.addedNodes) if (n.nodeType === 1) press.added.push(n); } if (press.added.length > 4000) press.watch.disconnect(); });
                const hiddenBefore = new Set(Array.from(document.querySelectorAll('[role="dialog"],[aria-modal],dialog,aside,[hidden],[data-state],iframe')).filter(e => !seen(e)));
                press.isNew = e => hiddenBefore.has(e);
                press.watch.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['open', 'hidden', 'class', 'style', 'data-state', 'aria-hidden'] });
                best.click();
                return JSON.stringify({ state: window.__limeWindow ? 'URL' : 'OK', url: window.__limeWindow });
            })();
        """.trimIndent()
    }

    /** Wakes a page up that does not get its message sent. */
    fun buildNudgeJs(): String = """
            (function() {
                // The page can have missed that the phone is online, or offer to try again by itself.
                const again = Array.from(document.querySelectorAll('button,[role="button"]')).filter(b => b.getBoundingClientRect().width > 0 && /^\W*(?:retry|try again|resend|send again|tap to (?:retry|resend))\W*$/i.test(b.getAttribute('aria-label') || b.innerText || '')).pop();
                for (const e of ['online', 'focus', 'pageshow']) window.dispatchEvent(new Event(e));
                document.dispatchEvent(new Event('visibilitychange'));
                if (again) again.click();
                return again ? 'AGAIN' : 'WOKEN';
            })();
    """.trimIndent()

    /**
     * Types a message, sends it and makes sure that the page took it. This goes on after the call:
     * ask [buildSendStateJs] with the same [run] how far it is.
     */
    fun buildSendPromptJs(promptText: String, run: String): String {
        val textJson = JSONObject.quote(promptText)
        val runJson = JSONObject.quote(run)
        return """
            (function() {
                $ASK_JS
                const run = $runJson;
                const promptText = $textJson;
                const job = window.__limeSend = { run: run, state: 'RUNNING', why: '' };
                const sleep = ms => new Promise(r => setTimeout(r, ms));
                // Sites change spaces and marks, so only letters and numbers are compared.
                const letters = /[\p{L}\p{N}]/u.test(promptText);
                const squeeze = t => (t || '').replace(letters ? /[^\p{L}\p{M}\p{N}]+/gu : /\s+/g, '');
                const head = squeeze(promptText).slice(0, 40), tail = squeeze(promptText).slice(-30);
                const seen = e => { const r = e.getBoundingClientRect(); return r.width > 60 && r.height > 8 && getComputedStyle(e).visibility !== 'hidden'; };
                const findInput = () => {
                    const all = [];
                    for (const sel of ['#prompt-textarea', 'div.ProseMirror[contenteditable="true"]', 'rich-textarea div[contenteditable="true"]', 'div.ql-editor[contenteditable="true"]',
                        '[data-lexical-editor="true"]', 'textarea#chat-input', 'div[contenteditable="true"][role="textbox"]', 'textarea[placeholder]', 'textarea', 'div[contenteditable="true"]']) {
                        for (const e of document.querySelectorAll(sel)) {
                            if (e.closest('nav,aside,[role="dialog"]') || e.disabled || e.readOnly) continue;
                            // ChatGPT writes some texts into a box of their own, which can be changed as well.
                            if (e.closest('[data-message-author-role],[data-turn],[data-response-body],[data-chatgpt-assistant-response],.markdown,model-response,.font-claude-response')) continue;
                            if (/search/i.test((e.getAttribute('aria-label') || '') + (e.getAttribute('placeholder') || ''))) continue;
                            all.push(e);
                        }
                    }
                    return all.find(seen) || all[0] || null;
                };
                const textOf = e => e ? squeeze(e.value !== undefined ? e.value : (e.innerText || e.textContent)) : '';
                // A site can change parts of a long text, such as lists and code. Most of it is enough then.
                const whole = squeeze(promptText), samples = [0, .25, .5, .75, 1].map(p => whole.substr(Math.round(p * Math.max(0, whole.length - 24)), 24));
                const inBox = () => { const e = findInput(); return !e ? '' : e.value !== undefined ? squeeze(e.value) : squeeze(e.textContent); };
                const typed = () => {
                    const t = textOf(findInput());
                    if (t.includes(head) && t.includes(tail)) return true;
                    const all = inBox();
                    return all.includes(head) && all.includes(tail) || whole.length > 400 && all.length > whole.length * .8 && samples.filter(p => all.includes(p)).length >= 3;
                };
                // Claude can turn a long text into a card above the box. The message is there all the same.
                const cards = () => {
                    let box = findInput(), n = 0;
                    for (let i = 0; box && box.parentElement && i < 7 && !box.parentElement.matches('main,body') && !box.querySelector('[data-testid="user-message"]'); i++) box = box.parentElement;
                    if (!box || box.querySelector('[data-testid="user-message"]')) return 0;
                    for (const e of box.querySelectorAll('[data-testid],button,h3,p,span,div')) if (!e.children.length && /^pasted(?: (?:text|content))?$/i.test((e.textContent || '').trim())) n++;
                    return n;
                };
                let carded = 0;
                const holds = () => typed() || carded > 0 && cards() >= carded;
                const MINE = 'user-query,[data-message-author-role="user"],[data-turn="user"],[data-testid="user-message"],[data-user-message-bubble]';
                const mine = () => document.querySelectorAll(MINE).length;
                const type = (el, way) => {
                    el.focus();
                    if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') {
                        const desc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value') || Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value');
                        if (desc && desc.set) desc.set.call(el, promptText); else el.value = promptText;
                        el.dispatchEvent(new Event('input', { bubbles: true }));
                        el.dispatchEvent(new Event('change', { bubbles: true }));
                        return;
                    }
                    const sel = window.getSelection();
                    const range = document.createRange();
                    range.selectNodeContents(el);
                    sel.removeAllRanges();
                    sel.addRange(range);
                    if (way === 1) {
                        const data = new DataTransfer();
                        data.setData('text/plain', promptText);
                        el.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: data }));
                        return;
                    }
                    if (way === 2) el.textContent = promptText;
                    else document.execCommand('insertText', false, promptText);
                    // "data" is left out on purpose: some editors would type the text a second time.
                    el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText' }));
                };
                const usable = b => !b.disabled && b.getAttribute('aria-disabled') !== 'true' && b.getBoundingClientRect().width > 0;
                const NAMES = 'button[data-testid="send-button"],button[aria-label="Send prompt"],button[aria-label="Send message"],button.send-button,button[jslog^="173899"]';
                const LOOSE = 'button[aria-label^="Send" i],button[data-testid*="send" i],[role="button"][aria-label^="Send" i],button[aria-label*="Submit" i],button[type="submit"]';
                const button = () => {
                    const known = Array.from(document.querySelectorAll(NAMES));
                    if (known.length) return known.find(usable) || 'WAIT';
                    // Looked for near the box first, so that "Send feedback" somewhere else is not pressed.
                    for (let box = findInput(), i = 0; box && box !== document.body && i < 9; box = box.parentElement, i++) {
                        const near = Array.from(box.querySelectorAll(LOOSE)).filter(b => !/feedback|link|invite/i.test(b.getAttribute('aria-label') || ''));
                        if (near.length) return near.find(usable) || 'WAIT';
                    }
                    return null;
                };
                // How often the end of the message stands on the page, outside the box to write in.
                const shown = () => {
                    const box = findInput();
                    const all = squeeze(document.body.textContent), own = textOf(box);
                    return all.split(tail).length - (own.includes(tail) ? own.split(tail).length - 1 : 0);
                };
                const busy = () => Array.from(document.querySelectorAll('button[data-testid="stop-button"],button[aria-label^="Stop" i]')).some(b => usable(b) && !/shar|dictat|voice|record/i.test(b.getAttribute('aria-label') || ''));
                const until = async (test, ms) => { for (let t = 0; t < ms; t += 150) { if (test()) return true; await sleep(150); } return test(); };

                (async () => {
                    let pressed = false;
                    // The page can be waiting for an answer to its own question. Then the answer goes there.
                    const asked = askCard();
                    if (asked) {
                        const open = () => { const c = askCard(); return c && c.question === asked.question ? c : null; };
                        let left = squeeze(promptText), picked = asked.options.filter(o => squeeze(o.label) === left);
                        if (!picked.length && asked.multi) {
                            picked = asked.options.slice().sort((a, b) => b.label.length - a.label.length).filter(o => { const had = left.includes(squeeze(o.label)); if (had) left = left.replace(squeeze(o.label), ''); return had; });
                            if (left) picked = [];
                        }
                        if (picked.length) {
                            for (const o of picked) { o.press.click(); await sleep(250); }
                            if (await until(() => !open(), asked.multi ? 300 : 2000)) { job.state = 'SENT'; return; }
                            const now = open();
                            if (now && now.submit) now.submit.click();
                            if (await until(() => !open(), 5000)) { job.state = 'SENT'; return; }
                        }
                        const now = open();
                        if (now && now.input) {
                            type(now.input, 0);
                            await sleep(500);
                            const ready = open();
                            if (ready && ready.submit && usable(ready.submit)) ready.submit.click();
                            else now.input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
                            if (await until(() => !open(), 6000)) { job.state = 'SENT'; return; }
                        }
                    }
                    const mineFirst = mine();
                    let left = false, waited = false;
                    for (let round = 0; round < 4; round++) {
                        if (left && mine() > mineFirst) { job.state = 'SENT'; return; }
                        if (!await until(findInput, 10000)) { job.why = 'no box'; break; }
                        const before = shown(), url = location.href, wasBusy = busy();
                        if (!holds()) {
                            const had = cards();
                            type(findInput(), round % 3);
                            // A page that is still starting can empty the box again, and a long text takes its time.
                            await until(() => typed() || cards() > had, 1200 + Math.min(4000, promptText.length / 10));
                            await sleep(350);
                            if (!typed() && await until(() => cards() > had, 600)) carded = cards();
                            if (!holds()) {
                                // The box was emptied by sending before, so a page that takes no more text is at work on it.
                                if (left && (busy() || mine() > mineFirst)) { job.state = 'SENT'; return; }
                                // On a slow phone the site can need a while to draw a long text.
                                if (round === 3 && !waited && await until(typed, 8000)) { waited = true; round--; }
                                else { job.why = 'text did not stay, ' + inBox().length + ' of ' + whole.length; await sleep(700); }
                                continue;
                            }
                        }
                        let gone = false;
                        // A file that is still uploading keeps the button off.
                        for (let t = 0, none = 0; t < 60000 && !gone; ) {
                            const b = button();
                            if (b === 'WAIT') { await sleep(250); t += 250; continue; }
                            if (!b && ++none < 12) { await sleep(250); t += 250; continue; }
                            pressed = true;
                            if (b) b.click();
                            else findInput().dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
                            gone = await until(() => !holds(), 2500);
                            t += 12000;
                        }
                        if (!gone) { job.why = pressed ? 'the button did nothing' : 'no button'; break; }
                        left = job.left = true; carded = 0;
                        // Files that came along can take a while to arrive.
                        if (await until(() => mine() > mineFirst || shown() > before || (busy() && !wasBusy) || location.href !== url, 15000)) { job.state = 'SENT'; return; }
                        // Sent once more at most: it may have arrived without a trace.
                        if (round > 0) { job.state = 'UNSURE'; return; }
                        job.why = 'message did not appear';
                    }
                    job.state = 'FAILED';
                })().catch(e => { job.why = String(e).slice(0, 80); job.state = 'FAILED'; });
                return 'STARTED';
            })();
        """.trimIndent()
    }

    /** "state" is RUNNING, SENT, UNSURE or FAILED, and LOST when the page was loaded again meanwhile. */
    fun buildSendStateJs(run: String): String =
        "JSON.stringify((window.__limeSend || {}).run === ${JSONObject.quote(run)} ? window.__limeSend : { state: 'LOST', why: 'page was reloaded' })"

    /** Presses the page's own stop button. */
    fun buildStopJs(): String =
        "(function() { const b = Array.from(document.querySelectorAll('button[data-testid=\"stop-button\"], button[aria-label^=\"Stop\" i]')).find(b => b.getBoundingClientRect().width > 0 && !/shar|dictat|voice|record/i.test(b.getAttribute('aria-label') || '')); if (b) b.click(); })()"

    private const val ASK_JS = """
        // A card with a question and answers to tap, the way the AIs ask back. Its place and its
        // names differ on every site, so it is known by its shape: a question, rows with the
        // numbers 1, 2, 3 or with round or square boxes, and something to write in or to press.
        const askCard = () => {
            const flat = t => (t || '').replace(/\s+/g, ' ').trim();
            const seen = e => { const r = e.getBoundingClientRect(); return r.width > 0 && r.height > 0 && getComputedStyle(e).visibility !== 'hidden'; };
            // Icons are often words in a special font: "content_copy" is drawn as two sheets of paper.
            const fonts = new Map();
            const icon = e => {
                if (e.closest('mat-icon,svg,style,script,.google-symbols,.material-icons,.material-symbols-outlined,.sr-only,.cdk-visually-hidden')) return true;
                if (!fonts.has(e)) fonts.set(e, /symbol|icon/i.test(getComputedStyle(e).fontFamily));
                return fonts.get(e);
            };
            const parts = e => {
                const out = [];
                const w = document.createTreeWalker(e, 4);
                for (let t = w.nextNode(); t; t = w.nextNode()) {
                    if (flat(t.data) && !/^[a-z]+(?:_[a-z0-9]+)+$/.test(flat(t.data)) && !icon(t.parentElement)) out.push(flat(t.data));
                }
                return out;
            };
            const OFF = 'nav,aside,header,pre,table,[role="toolbar"],[role="menu"],.markdown,message-content,.font-claude-response,.font-claude-message,[data-message-author-role],[data-turn="user"],user-query,[data-test-id="user-query"],[data-testid="user-message"],[data-user-message-bubble]';
            // Buttons that belong to a message and are no answers.
            const TOOL = /^(?:copy|edit|share|retry|redo|regenerate|like|dislike|delete|more|expand|collapse|show (?:more|less)|read aloud|listen|download|save|good response|bad response|undo)(?: (?:text|prompt|message|response|code|options))?$/i;
            const WRITE = 'textarea,input:not([type="radio"]):not([type="checkbox"]):not([type="hidden"]):not([type="file"]),[contenteditable="true"]';
            const PRESS = 'button,[role="button"],label,[role="radio"],[role="checkbox"],[role="option"],[role="menuitemradio"],a';
            const groups = [];
            const no = e => { const m = parts(e)[0]; return m && /^\d{1,2}[.)]?$/.test(m) ? parseInt(m) : 0; };
            for (const badge of document.body.querySelectorAll('*')) {
                if (badge.children.length > 0 || !/^1[.)]?$/.test(flat(badge.textContent)) || badge.closest(OFF) || !seen(badge)) continue;
                for (let row = badge, i = 0; row.parentElement && i < 6; row = row.parentElement, i++) {
                    if (parts(row).length < 2) continue;
                    const rows = Array.from(row.parentElement.children).filter(c => no(c) && parts(c).length > 1);
                    if (rows.length > 1 && rows.every((r, n) => no(r) === n + 1)) { groups.push(rows); break; }
                    if (parts(row).length > 6) break;
                }
            }
            if (!groups.length) {
                const all = Array.from(document.body.querySelectorAll('[role="radio"],[role="checkbox"],[role="option"],input[type="radio"],input[type="checkbox"]'))
                    .map(e => e.tagName === 'INPUT' ? e.closest('label') || e.parentElement : e).filter(e => !e.closest(OFF) && seen(e) && parts(e).length);
                if (all.length > 1) groups.push(all);
            }
            // Plain buttons in a row, when nothing better is there. Suggestions over the usual box are not meant.
            const loose = !groups.length;
            if (loose) {
                const lists = new Map();
                for (const e of document.body.querySelectorAll('button,[role="button"]')) {
                    if (e.closest(OFF) || !seen(e) || !/\p{L}{2}/u.test(parts(e).join(' ')) || TOOL.test(parts(e).join(' '))) continue;
                    let box = e.parentElement;
                    if (box.children.length === 1 && box.parentElement) box = box.parentElement;
                    lists.set(box, (lists.get(box) || []).concat(e));
                }
                lists.forEach(l => { if (l.length > 1) groups.push(l); });
            }
            for (const rows of groups) {
                const inRows = e => rows.some(r => r.contains(e));
                let card = rows[0].parentElement;
                for (let i = 0; card && card !== document.body && i < 7; card = card.parentElement, i++) {
                    if (!rows.every(r => card.contains(r))) continue;
                    const before = [];
                    const w = document.createTreeWalker(card, 4);
                    for (let t = w.nextNode(); t && !rows[0].contains(t); t = w.nextNode()) {
                        const own = t.parentElement;
                        if (flat(t.data) && !own.closest('button,[role="button"],mat-icon,svg,style,script,.sr-only,.cdk-visually-hidden') && !/^\d+ ?(?:of|\/) ?\d+$/i.test(flat(t.data))) before.push(flat(t.data));
                    }
                    const question = before.join(' ').trim();
                    // What the user answered before stands there as a message of the user.
                    if (/^(?:you )?(?:responded|answered|replied) to \d+ questions?\b/i.test(question)) break;
                    if (question.length > 600 || card.querySelector('message-content,.markdown,.font-claude-response,[data-message-author-role]')) break;
                    const input = Array.from(card.querySelectorAll(WRITE)).find(seen) || null;
                    const buttons = Array.from(card.querySelectorAll('button,[role="button"]')).filter(b => !inRows(b) && seen(b));
                    if (loose && card.querySelector('rich-textarea,#prompt-textarea,.ProseMirror,.ql-editor,[data-lexical-editor]')) break;
                    if (question.length < 2 || (!input && !buttons.length)) continue;
                    // Buttons in an answer and the usual box to write in, with the whole chat between them.
                    if (loose && input && card.getBoundingClientRect().height > innerHeight * 0.75) break;
                    if (loose && !input && !buttons.some(b => /submit|skip|dismiss|close/i.test((b.getAttribute('aria-label') || '') + parts(b).join(' ')))) continue;
                    if (!no(rows[0]) && !/[?؟]/.test(question)) break;
                    const name = b => flat((b.getAttribute('aria-label') || '') + ' ' + parts(b).join(' '));
                    const submit = buttons.filter(b => rows[0].compareDocumentPosition(b) & 4).filter(b => !/close|dismiss|cancel|skip|back|previous|mic|voice|attach|upload/i.test(name(b))).pop() || null;
                    const options = rows.filter(r => !r.querySelector(WRITE)).map(r => {
                        const label = parts(r).slice(no(r) ? 1 : 0);
                        return { row: r, press: r.matches(PRESS) ? r : r.querySelector(PRESS + ',input') || r, label: label.join(' ') };
                    }).filter(o => o.label && !/^(?:something else|other|others|skip|add something else)\W*$/i.test(o.label));
                    if (options.length < 1) break;
                    const multi = rows.some(r => r.matches('[role="checkbox"]') || r.querySelector('[role="checkbox"],input[type="checkbox"]'));
                    return { card: card, question: question, options: options, multi: multi, input: input, submit: submit };
                }
            }
            return null;
        };
    """

    /**
     * Reads the newest answer the way it looks on the page. Pictures come as numbers, and
     * [buildGrabPictureJs] gets them. [seenBefore] is how often the end of the message was on the
     * page before it was sent.
     */
    fun buildReadLatestResponseJs(engineIndex: Int, promptAnchor: String = "", seenBefore: Int = 0): String {
        val anchorJson = JSONObject.quote(promptAnchor)
        return """
            (function() {
                try {
                    $TO_MARKDOWN_JS
                    $ASK_JS
                    const idx = $engineIndex;
                    const anchor = $anchorJson;
                    // Reading a long page is a lot of work, so an unchanged one is not read again.
                    const watch = window.__limeWatch = window.__limeWatch || { key: '', left: 0, json: '', dirty: true };
                    const key = idx + '|' + $seenBefore + '|' + anchor;
                    if (!watch.eye) (watch.eye = new MutationObserver(() => { watch.dirty = true; })).observe(document, { subtree: true, childList: true, characterData: true, attributes: true });
                    if (watch.eye.takeRecords().length) watch.dirty = true;
                    if (!watch.dirty && watch.key === key && watch.left-- > 0) return watch.json;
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
                        ] : [];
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
                        const extra = turn ? Array.from(turn.querySelectorAll('generated-image, single-image, .attachment-container, image-carousel, .image-container, generated-video, video-player, video')).filter(e => !last.contains(e) && !e.contains(last)) : [];
                        for (const e of outermost(extra)) {
                            const pic = (toMarkdown(e).match(/!\[[^\]]*\]\((?:lime|film):[^)]*\)/g) || []).filter(p => !latestText.includes(p));
                            if (pic.length) latestText += '\n\n' + pic.join('\n\n');
                        }
                    }

                    // The card of an app that the AI made can stand next to the text as well.
                    if (last && idx !== 3) {
                        const turn = last.closest('model-response, [data-test-id="model-response"], [data-turn="assistant"], [data-message-author-role="assistant"], [data-test-render-count]');
                        if (turn && turn !== last && Array.from(turn.querySelectorAll('button,[role="button"]')).some(b => !last.contains(b) && /\b(?:open|artifact|canvas)\b/i.test((b.getAttribute('aria-label') || '') + ' ' + b.textContent))) {
                            const cards = (toMarkdown(turn).match(/<LimeApp [^\n]*?"\/>/g) || []).filter(c => !latestText.includes(c));
                            if (cards.length) latestText = cards.join('\n\n') + '\n\n' + latestText;
                        }
                    }

                    // So can a file.
                    if (last && idx !== 3) {
                        const turn = last.closest('model-response, [data-test-id="model-response"], [data-turn="assistant"], [data-message-author-role="assistant"], [data-test-render-count]');
                        const attr = t => t.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
                        if (turn && turn !== last) for (const [e, f] of limeFiles(turn)) {
                            if (last.contains(e) || latestText.includes('<LimeFile name="' + attr(f.name) + '"')) continue;
                            latestText += '\n\n<LimeFile name="' + attr(f.name) + '"/>';
                        }
                    }

                    // The site may have been renamed. The answer is then what comes after the message.
                    // Not for Gemini: its page text around the answer is buttons and notices.
                    const editor = Array.from(document.querySelectorAll('textarea, [contenteditable="true"]')).filter(e => !(last && last.contains(e))).pop();
                    const container = document.querySelector('main') || document.body;
                    const flat = t => (t || '').replace(/\s+/g, ' ').trim();
                    // Every place that has the end of the message, oldest first. The same words can stand
                    // there from an earlier time, and an answer can repeat them, so the first new one counts.
                    const places = [];
                    if (anchor) {
                        // Sites change spaces, marks and lists, so only letters and numbers are compared.
                        const letters = /[\p{L}\p{N}]/u.test(anchor);
                        const bare = t => (t || '').replace(letters ? /[^\p{L}\p{M}\p{N}]+/gu : /\s+/g, '');
                        // The last line can be a word or two. Then the lines before it say which message is meant.
                        // It counts alone as well, because a site can make a paragraph of every line.
                        const lines = anchor.split('\n').filter(l => bare(l)), plain = lines.map(l => l.replace(/^\s*(?:[-*+•]|\d+[.)])\s+/, ''));
                        const wanted = Array.from(new Set([lines.join(''), plain.join(''), lines[lines.length - 1], plain[plain.length - 1]].map(t => bare(t).slice(-40)))).filter(t => t);
                        const fits = t => wanted.some(w => w.length < 12 ? t.startsWith(w) && t.length <= w.length + 10 : t.includes(w));
                        const look = at => {
                            let found = false;
                            for (const c of at.children) {
                                if (/^(?:SCRIPT|STYLE|NAV|ASIDE|BUTTON|TEXTAREA|SVG)$/i.test(c.tagName) || c === editor) continue;
                                const t = bare(c.textContent);
                                if (wanted.some(w => t.includes(w))) found = look(c) || found;
                            }
                            if (!found && at !== container && !(editor && (at.contains(editor) || editor.contains(at))) && fits(bare(at.textContent))) { places.push(at); found = true; }
                            return found;
                        };
                        look(container);
                    }
                    const question = places.length ? places[Math.min($seenBefore, places.length - 1)] : null;
                    let after = false, unsent = '';
                    const people = 'user-query, [data-test-id="user-query"], [data-message-author-role="user"], [data-turn="user"], [data-testid="user-message"], [data-user-message-bubble]';
                    const spoke = Array.from(document.querySelectorAll(people)).pop();
                    let card = askCard();
                    // A question from before the last message has its answer already.
                    for (const m of [question, spoke]) if (card && m && (card.card.contains(m) || m.contains(card.card) || card.card.compareDocumentPosition(m) & 4)) card = null;
                    if (last && question) after = Boolean(question.compareDocumentPosition(last) & 4);
                    if (!latestText && idx !== 1 && question) {
                        // Times and "Seen" under a message are no answer.
                        const real = t => t.split('\n').filter(l => {
                            const words = l.replace(/^[\W_]+|[\W_]+$/g, '');
                            if (/^(?:\d{1,2}[:.]\d{2}(?: ?[ap]m)?\W+)?(?:still sending\b.{0,40}|sending|waiting to send)$/i.test(words)) { unsent = unsent || 'WAIT'; return false; }
                            if (/^(?:not (?:sent|delivered)|(?:failed|unable) to send|(?:could ?n.?t|can.?t|could not) (?:be )?sen[dt]|message not sent|tap to (?:retry|resend))(?:[.,!\s]+(?:tap to )?(?:retry|try again|resend))?$/i.test(words)) { unsent = 'FAILED'; return false; }
                            return true;
                        }).join('\n').split('\n').filter(l => !/^\W*(?:(?:today|yesterday)?,? ?\d{1,2}[:.]\d{2}\s*(?:[ap]\.?m\.?)?|just now|sent|seen|delivered|read|edited|sending\W*)\W*$/i.test(l)).join('\n').trim();
                        let at = question;
                        for (; at && at !== container && !latestText; at = at.parentElement) {
                            const rest = [];
                            for (let e = at.nextElementSibling; e; e = e.nextElementSibling) if (!(editor && (e.contains(editor) || editor.contains(e))) && !(card && e.contains(card.card)) && !e.matches('[role="dialog"],[aria-modal="true"],dialog')) rest.push(e);
                            latestText = rest.map(e => real(toMarkdown(e))).filter(t => t).join('\n\n');
                        }
                        latestText = latestText.replace(/^(?:ChatGPT|Claude|Muse) said:\s*/i, '').replace(/\s*(?:ChatGPT|Claude|Muse) (?:is AI and )?can make mistakes[^\n]*$/i, '').trim();
                        // The small round picture next to a name is no part of the answer.
                        latestText = latestText.replace(/!\[[^\]]*\]\(lime:\d+ "(\d+)x(\d+)"\)/g, (m, w, h) => +w <= 72 && +h <= 72 && w === h ? '' : m).replace(/\n{3,}/g, '\n\n').trim();
                        after = latestText.length > 0;
                        if (after) count = Math.max(count, 1);
                    }
                    const guessed = !last && after;

                    const asking = card;
                    let ask = '';
                    if (asking) {
                        const safe = t => t.replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
                        ask = '<LimeAsk question="' + safe(asking.question) + '"' + (asking.multi ? ' many="1"' : '') + '>' +
                            asking.options.map(o => '<LimeOption label="' + safe(o.label) + '"/>').join('') + '</LimeAsk>';
                        latestText = latestText.replace(/^\W*waiting for your (?:answer|response|reply)\W*$/i, '');
                    }

                    // Suggested next messages stand between the answer and the box to write in.
                    let next = [];
                    if (last && editor && !ask && idx !== 1 && idx !== 3) {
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

                    const stopBtn = Array.from(document.querySelectorAll('button[data-testid="stop-button"], button[aria-label^="Stop" i], [role="button"][aria-label^="Stop" i]'))
                        .some(b => !/shar|dictat|voice|record/i.test(b.getAttribute('aria-label') || '') && b.getBoundingClientRect().width > 0);
                    const marked = Boolean(document.querySelector('div[data-is-streaming="true"], [data-talvt-turn-state="in_progress"], [data-d-streaming-reveal]'));
                    const geminiTurns = document.querySelectorAll('[data-test-id="model-response"][data-turn-status]');
                    const geminiBusy = geminiTurns.length > 0 && geminiTurns[geminiTurns.length - 1].getAttribute('data-turn-status') !== 'settled';

                    // While there is only its browser to see, the AI still works in it.
                    const VIEW = /<LimeBrowser title="([^"\n]*)" url="[^"\n]*"\/>/g;
                    const views = guessed ? Array.from(latestText.matchAll(VIEW)).filter(v => !/^(?:https?:|$)/.test(v[1])).map(v => v[1]) : [];
                    const watching = guessed && idx === 3 && /<LimeBrowser /.test(latestText) && !latestText.replace(VIEW, '').replace(/!\[[^\]]*\]\([^)]*\)/g, '').trim() && !/\b(?:done|finished|completed|ended|stopped)\b/i.test(views.join(' '));
                    const steered = idx === 3 && Array.from(document.querySelectorAll('button,[role="button"]')).some(b => /^stop the task$/i.test(flat(b.innerText)) && b.getBoundingClientRect().width > 0);

                    const streaming = stopBtn || marked || geminiBusy || watching || steered;

                    // What the page says while it works: "Thinking", file names, "Creating image" and so on.
                    const activity = [];
                    if (question && guessed) {
                        // The first words are often only "Thinking".
                        if (watching) activity.push(flat(views[views.length - 1] || 'Working in its browser').replace(/&amp;/g, '&').replace(/&quot;/g, '"').replace(/&lt;/g, '<').replace(/&gt;/g, '>'));
                        else if (streaming && latestText.length < 60 && !latestText.includes('\n') && !latestText.includes('<Lime')) { activity.push(latestText.replace(/!\[[^\]]*\]\([^)]*\)/g, '').trim()); latestText = ''; }
                    } else if (idx !== 3) {
                        const mine = spoke;
                        const start = mine && !(question && (mine.contains(question) || mine.compareDocumentPosition(question) & 4)) ? mine : question;
                        if (start) {
                        const answers = nodes.filter(n => start.compareDocumentPosition(n) & 4);
                        const skip = 'nav,aside,header,footer,form,script,style,svg,textarea,[role="toolbar"],[role="dialog"],[role="tooltip"],[aria-hidden="true"],message-actions,.sr-only,.cdk-visually-hidden';
                        const walker = document.createTreeWalker(container, 4);
                        walker.currentNode = start;
                        const blocks = new Set();
                        for (let t = walker.nextNode(), n = 0; t && n < 400; t = walker.nextNode(), n++) {
                            const own = t.parentElement;
                            if (!own || !t.data.trim() || start.contains(own) || (card && card.card.contains(own)) || own.closest(skip) || answers.some(a => a.contains(own)) || (editor && (own.contains(editor) || editor.contains(own)))) continue;
                            let block = own;
                            while (block.parentElement && /^inline/.test(getComputedStyle(block).display) && block.parentElement !== container) block = block.parentElement;
                            if (blocks.has(block)) continue;
                            blocks.add(block);
                            const r = block.getBoundingClientRect();
                            if (r.width < 4 || r.height < 4 || (editor && r.top >= editor.getBoundingClientRect().top - 4)) continue;
                            let said = block.innerText || '';
                            for (const e of block.querySelectorAll('*')) if (!e.children.length && (e.innerText || '').trim() && (e.matches('mat-icon,.google-symbols,.material-icons,.material-symbols-outlined') || /symbol|icon/i.test(getComputedStyle(e).fontFamily))) said = said.replace(e.innerText, '');
                            for (const line of said.split('\n').map(flat)) {
                                if (line.length < 2 || line.length > 160 || activity.includes(line) || !/[\p{L}\p{N}]/u.test(line) || /^[a-z]+(?:_[a-z0-9]+)+$/.test(line)) continue;
                                if (/^(?:show (?:thinking|more|less)|copy|copied|edit|share|retry|regenerate|sources?|good response|bad response|read aloud|more(?: actions)?|(?:chatgpt|gemini|claude)(?: said:?)?|you said:?)$|can make mistakes|double-check/i.test(line) || /^\d{1,2}[:.]\d{2}(?: ?[ap]m)?$/i.test(line)) continue;
                                activity.push(line);
                            }
                        }
                        }
                    }

                    watch.json = JSON.stringify({
                        count: count,
                        text: latestText,
                        next: next.slice(0, 6),
                        ask: ask,
                        asked: places.length,
                        activity: activity.filter(t => t).slice(-40),
                        unsent: unsent,
                        streaming: streaming,
                        after: after,
                        guessed: guessed
                    });
                    // What this script itself marked on the page is no change. A look at everything now and then
                    // finds what changes without a trace, such as a button that a style sheet hides.
                    watch.eye.takeRecords();
                    watch.dirty = false;
                    watch.key = key;
                    watch.left = 7;
                    return watch.json;
                } catch (e) {
                    return JSON.stringify({ count: 0, text: '', next: [], asked: 0, activity: [], streaming: false, error: String(e) });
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
                if (!p) return JSON.stringify({ state: 'FAILED', all: [] });
                if (!p.state) {
                    p.state = 'RUNNING';
                    // The page often shows a small copy. Addresses of bigger ones come first.
                    p.all = [];
                    if (p.src) {
                        const google = p.src.match(/^(https:\/\/[\w.-]+\.(?:googleusercontent|ggpht)\.com\/[^=?]+)=[swh]\d+[\w-]*(?:\?.*)?$/);
                        if (google) p.all.push(google[1] + '=s0' + (/\/(?:rd-)?gg(?:-dl)?\//.test(p.src) ? '?alr=yes' : ''), google[1] + '=s0', google[1] + '=s4096-rj');
                        const wide = (p.el.getAttribute('srcset') || '').split(/,\s+/).map(x => x.trim().split(/\s+/)).filter(x => x[1]).sort((a, b) => parseFloat(b[1]) - parseFloat(a[1]))[0];
                        if (wide) p.all.push(new URL(wide[0], location.href).href);
                        const sources = p.el.parentElement && p.el.parentElement.tagName === 'PICTURE' ? Array.from(p.el.parentElement.querySelectorAll('source[srcset]')) : [];
                        for (const s of sources) { const top = s.srcset.split(/,\s+/).map(x => x.trim().split(/\s+/)).sort((a, b) => parseFloat(b[1] || 1) - parseFloat(a[1] || 1))[0]; if (top && top[0]) p.all.push(new URL(top[0], location.href).href); }
                        // Many sites write the size they want into the address.
                        try {
                            const u = new URL(p.src, location.href), q = u.searchParams;
                            const inner = q.get('url') || q.get('src') || q.get('image') || (u.pathname.match(/\/cdn-cgi\/image\/[^/]+\/(.+)$/) || [])[1];
                            if (inner && /^(?:https:\/\/|\/)\S+$/.test(inner) && /^https?:/.test(u.protocol)) p.all.push(new URL(inner, u).href);
                            if (/^https?:/.test(u.protocol) && !Array.from(q.keys()).some(k => /^(?:sig|signature|token|oh|oe|hash|hmac|s|policy|expires|key-pair-id|x-amz-.*|x-goog-.*|se|sv)$/i.test(k))) {
                                const was = u.href;
                                for (const k of Array.from(q.keys())) if (/^(?:w|width|h|height|size|q|quality|resize|fit|dpr|crop|auto|tr)$/i.test(k)) q.delete(k);
                                u.pathname = u.pathname.replace(/-\d{2,4}x\d{2,4}(?=\.(?:jpe?g|png|webp)$)/i, '').replace(/\/thumb(\/.+\.(?:jpe?g|png|webp))\/\d+px-[^/]+$/i, '$1');
                                if (u.href !== was) p.all.push(u.href);
                            }
                        } catch (e) {}
                        const link = p.el.closest('a[href]');
                        if (link && /\.(?:png|jpe?g|webp)(?:$|\?)/i.test(link.href)) p.all.push(link.href);
                    }
                    const LIMIT = 4096;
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
                    // The biggest copy so far.
                    let best = null, side = 0, shape = 0, most = 0;
                    const keep = async blob => {
                        if (!blob || /^(text|video|audio)\//.test(blob.type)) return false;
                        let w = 0, h = 0;
                        try { const i = await createImageBitmap(blob); w = i.width; h = i.height; i.close(); } catch (e) { return false; }
                        // Another picture of the page has another shape.
                        if (!shape) shape = p.el.naturalWidth && p.el.naturalHeight ? p.el.naturalWidth / p.el.naturalHeight : w / h;
                        if (!w || Math.abs(w / h / shape - 1) > 0.03 || w * h < most || (w * h === most && blob.size <= best.size)) return false;
                        best = blob; side = Math.max(w, h); most = w * h;
                        return true;
                    };
                    const nw = () => p.el.naturalWidth || 0, nh = () => p.el.naturalHeight || 0;
                    const small = () => Math.max(side, nw(), nh()) <= 1100;
                    // How many points the biggest copy has that the page has shown, also when it may not be read here.
                    let known = nw() * nh();
                    const get = async src => {
                        let at = src;
                        for (let hop = 0; hop < 6; hop++) {
                            let r = null, u;
                            try { u = new URL(at, location.href); } catch (e) { return null; }
                            const mine = /^(blob|data):$/.test(u.protocol) || u.origin === location.origin;
                            for (const how of mine ? ['include'] : /\.google\.com$/.test(u.hostname) ? ['include', 'omit'] : ['omit']) {
                                try { r = await fetch(at, { credentials: how, signal: AbortSignal.timeout(20000) }); break; } catch (e) {}
                            }
                            if (!r || !r.ok) return null;
                            const type = r.headers.get('content-type') || '';
                            if (!/^text\/plain/.test(type)) { const b = await r.blob(); return /^image\/(png|jpe?g|webp|gif|avif)/.test(b.type) ? b : null; }
                            // Google answers with the address of the next step.
                            at = (await r.text()).trim();
                            if (!/^https:\/\/[\w.-]+\.(?:google|googleusercontent)\.com\/\S+$/.test(at)) return null;
                        }
                        return null;
                    };
                    // ChatGPT has small copies in some places. The number of the file leads to the original.
                    const original = async () => {
                        const id = (p.src.match(/[?&]id=(file[-_][\w-]+)/) || [])[1];
                        if (!id || (!/thumbnail/i.test(p.src) && !small()) || !/(^|\.)chatgpt\.com$/.test(location.hostname)) return [];
                        try {
                            const me = await (await fetch('/api/auth/session', { credentials: 'include' })).json();
                            const o = await (await fetch('/backend-api/files/download/' + id + '?inline=true', { credentials: 'include', headers: { Authorization: 'Bearer ' + me.accessToken } })).json();
                            return /^https:/.test(o.download_url || '') ? [o.download_url] : [];
                        } catch (e) { return []; }
                    };
                    // The same file in another size, from the data that the page keeps next to the picture.
                    const twins = () => {
                        const telling = /full|orig|large|big|high|hd|hi_?res|max|download|source|raw|native/i;
                        const file = u => { try { return new URL(u).pathname.split('/').pop(); } catch (e) { return ''; } };
                        const mine = file(p.src), found = new Set(), seen = new Set(); let steps = 0;
                        if (!/^(?:https|blob):/.test(p.src)) return [];
                        const image = u => typeof u === 'string' && /^https:/.test(u) && u.length < 4000 && u !== p.src && !/\.(?:mp4|webm|mov|m3u8|js|css|html?)(?:$|[?#])/i.test(u);
                        const walk = (o, depth) => {
                            if (steps++ > 4000 || !o) return;
                            if (typeof o === 'string') { if (/^https:/.test(o) && o.length < 4000 && o !== p.src && mine.length >= 12 && file(o) === mine) found.add(o); return; }
                            if (typeof o !== 'object' || depth > 7 || seen.has(o) || o.nodeType || o === window) return;
                            seen.add(o);
                            const keys = Object.keys(o).slice(0, 80);
                            // Next to the address of the small copy there can be one that says that it is the big one.
                            if (!Array.isArray(o)) try { if (keys.some(k => o[k] === p.src)) for (const k of keys) if (telling.test(k) && image(o[k])) found.add(o[k]); } catch (e) {}
                            for (const k of keys) { if (!/^(_owner|_store|return|child|sibling|stateNode|alternate|ref)$/.test(k)) try { walk(o[k], depth + 1); } catch (e) {} }
                        };
                        const key = Object.keys(p.el).find(k => /^__react(?:Fiber|InternalInstance)\$/.test(k));
                        for (let f = key ? p.el[key] : null, i = 0; f && i < 20; i++, f = f.return) walk(f.memoizedProps, 0);
                        return Array.from(found).slice(0, 4);
                    };
                    const S = window.__limeSave, wait = S.wait, label = S.label, downloads = root => S.downloads(root, false);
                    const press = button => {
                        const before = most;
                        return S.press(button, async f => {
                            await keep(f.blob || await get(f.url));
                            if (f.url && /^https:/.test(f.url)) p.all.unshift(f.url);
                            // A link was it, also when it is not bigger.
                            return most > before ? 'DONE' : f.url ? 'SOON' : '';
                        }, 36);
                    };
                    const askPage = async (el, lookOnly) => {
                        const r = el.getBoundingClientRect();
                        if (!lookOnly) for (let e = el.parentElement, i = 0; e && e !== document.body && i < 10; i++, e = e.parentElement) {
                            if (Array.from(e.querySelectorAll('img')).filter(x => x.getBoundingClientRect().width >= 80).length > 1 || (e.innerText || '').length > 400) break;
                            const b = downloads(e)[0];
                            if (b) return press(b);
                        }
                        // The button, or the picture in full size, can be in the big view.
                        if (el.closest('a[href]') || !lookOnly && r.width < 100) return;
                        const old = new Set(downloads(document)), place = location.href;
                        const boxes = new Set(document.querySelectorAll('[role="dialog"],dialog')), buttons = new Set(document.querySelectorAll('button,[role="button"],a')), images = new Map(Array.from(document.images).map(i => [i, i.currentSrc]));
                        const ratio = nw() && nh() ? nw() / nh() : r.width / r.height;
                        el.click();
                        const isNew = b => !buttons.has(b) && b.getBoundingClientRect().width > 0;
                        const plain = b => /^\W*(?:save|download|export)\W*$/i.test(b.innerText || '') || /^\W*(?:save|download|export)\W*$/i.test(b.getAttribute('aria-label') || '');
                        const button = () => downloads(document).find(x => !old.has(x)) || Array.from(document.querySelectorAll('button,[role="button"],a')).find(x => isNew(x) && plain(x));
                        const bigger = () => Array.from(document.images).filter(i => i !== el && (!images.has(i) || images.get(i) !== i.currentSrc) && i.naturalWidth * i.naturalHeight > Math.max(most, nw() * nh()) * 1.05 && Math.abs(i.naturalWidth / i.naturalHeight / ratio - 1) < 0.03).sort((a, b) => b.naturalWidth * b.naturalHeight - a.naturalWidth * a.naturalHeight)[0];
                        let b = null, img = null;
                        // The big one comes a moment after the view.
                        for (let i = 0; i < 25; i++) { await wait(200); b = b || button(); img = bigger() || img; if (img && Math.max(img.naturalWidth, img.naturalHeight) > 1100) break; if (b && i > 7) break; if (i > 12 && !b && !img && document.querySelectorAll('[role="dialog"],dialog').length === boxes.size && !Array.from(document.images).some(x => !images.has(x))) break; }
                        if (img) {
                            known = Math.max(known, img.naturalWidth * img.naturalHeight);
                            const src = img.currentSrc || img.src;
                            if (/^https:/.test(src)) p.all.unshift(src);
                            await keep(await get(src));
                        }
                        if (!lookOnly && side <= 1100 && !(img && Math.max(img.naturalWidth, img.naturalHeight) > 1100)) {
                            // Some views have it in a small menu.
                            const more = b ? null : Array.from(document.querySelectorAll('button,[role="button"]')).find(x => isNew(x) && (/\b(?:more|options|menu|actions)\b/i.test(label(x)) || x.getAttribute('aria-haspopup') === 'menu'));
                            if (more) { more.click(); for (let i = 0; i < 8 && !b; i++) { await wait(200); b = button() || Array.from(document.querySelectorAll('[role="menuitem"]')).find(plain); } }
                            if (b) await press(b);
                        }
                        const box = Array.from(document.querySelectorAll('[role="dialog"],dialog')).filter(d => !boxes.has(d)).pop();
                        const close = box && Array.from(box.querySelectorAll('button,[role="button"]')).find(x => /\b(close|back|dismiss)\b/i.test(label(x)));
                        if (close) close.click();
                        await wait(300);
                        if (box ? box.isConnected : b || img) (document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true }));
                        if (location.href !== place) history.back();
                    };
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
                        if (p.src) {
                            p.all = Array.from(new Set((await original()).concat(p.all, twins(), p.src)));
                            for (const src of p.all.slice(0, 9)) { await keep(await get(src)); if (side > 1600) break; }
                            // Gemini and Muse show a copy of about 1000 pixels and give the original only to their own button.
                            // Some pages may not read their own pictures, and the phone can. It has to know the address then.
                            const others = /(^|\.)(chatgpt\.com|openai\.com|claude\.ai)$/.test(location.hostname);
                            // There only a really small copy is worth a look at the big view.
                            if (small() && side <= Math.max(nw(), nh()) && el.isConnected && r.width >= 150 && !(others && Math.max(side, nw(), nh()) >= 1000)) try { await askPage(el, others); } catch (e) {}
                            p.want = known;
                            p.shape = nw() && nh() ? nw() / nh() : 0;
                            p.full = Boolean(best) && most >= known * 0.95 && (side > 1100 || side > Math.max(nw(), nh()) || !p.all.some(u => /^https:/.test(u)));
                            if (best) return await read(best);
                        }
                        if (tag !== 'IMG') throw 0;
                        return draw(el, el.naturalWidth || r.width * 2, el.naturalHeight || r.height * 2, '');
                    })().then(d => { p.data = d; p.state = d ? 'OK' : 'FAILED'; }, () => { p.state = 'FAILED'; });
                }
                return JSON.stringify({ state: p.state, size: (p.data || '').length, full: Boolean(p.full), want: p.want || 0, shape: p.shape || 0, all: (p.all || []).filter(u => /^https:/.test(u)) });
            })();
        """.trimIndent()
    }

    fun buildReadPictureJs(id: String, from: Int, to: Int): String =
        "((window.__limePics || {})[${JSONObject.quote(id)}] || { data: '' }).data.slice($from, $to)"

    /**
     * Presses the button of the file [name] in an answer and takes the file. NONE means that the page
     * does not show it (yet). "link" is where the app has to load it, otherwise the page has the data.
     */
    fun buildGrabFileJs(name: String, run: String): String {
        val textJson = JSONObject.quote(name)
        val runJson = JSONObject.quote(run)
        return """
            (function() {
                $TO_MARKDOWN_JS
                if (window.__limeOld) return JSON.stringify({ state: 'NONE' });
                const name = $textJson, run = $runJson;
                let job = window.__limeFile;
                if (!job || job.run !== run) {
                    // The newest file with this name.
                    const el = Array.from(limeFiles(document.querySelector('main') || document.body).entries()).filter(f => f[1].name === name).pop();
                    if (!el) return JSON.stringify({ state: 'NONE' });
                    toMarkdown(document.createElement('p'));
                    job = window.__limeFile = { run: run, state: 'RUNNING', data: '', link: '', type: '', name: name };
                    const S = window.__limeSave;
                    const read = blob => new Promise((ok, no) => { const f = new FileReader(); f.onload = () => ok(String(f.result).split(',')[1] || ''); f.onerror = no; f.readAsDataURL(blob); });
                    const keep = async blob => { if (!blob || !blob.size || blob.size > 60e6) return false; job.type = blob.type; job.data = await read(blob); return true; };
                    const button = el[1].button;
                    (async () => {
                        button.scrollIntoView({ block: 'center' });
                        await S.press(button, async f => {
                            if (f.blob) return await keep(f.blob) ? 'DONE' : '';
                            if (/^(blob|data):/.test(f.url)) { try { return await keep(await (await fetch(f.url)).blob()) ? 'DONE' : ''; } catch (e) { return ''; } }
                            if (/^https:/.test(f.url)) { job.link = f.url; return 'DONE'; }
                        }, 25, () => job.stop);
                        if (!job.data && !job.link && /^https:/.test(button.href || '')) job.link = button.href;
                    })().then(() => { job.state = job.data || job.link ? 'OK' : 'FAILED'; }, () => { job.state = 'FAILED'; });
                }
                return JSON.stringify({ state: job.state, size: job.data.length, link: job.link, type: job.type });
            })();
        """.trimIndent()
    }

    fun buildReadFileJs(from: Int, to: Int): String = "((window.__limeFile || { data: '' }).data.slice($from, $to))"

    /**
     * Makes a big PNG of the page in the preview: all of it, or only the design on it. The result is
     * in window.__limeSnap. Without [wholePage] it only says how big the design is.
     */
    fun buildSnapJs(wholePage: Boolean?, name: String): String {
        val nameJson = JSONObject.quote(name)
        return """
            (async function() {
                const whole = $wholePage;
                const seen = e => { const s = getComputedStyle(e), r = e.getBoundingClientRect(); return s.display !== 'none' && s.visibility !== 'hidden' && r.width > 1 && r.height > 1; };
                const own = e => { const s = getComputedStyle(e); return s.backgroundImage !== 'none' || !/^(transparent|rgba\(\d+, \d+, \d+, 0\))$/.test(s.backgroundColor) || s.boxShadow !== 'none' || parseFloat(s.borderTopWidth) > 0; };
                const parts = e => Array.from(e.children).filter(c => !/^(SCRIPT|STYLE|LINK|TEMPLATE|NOSCRIPT)$/i.test(c.tagName) && seen(c));
                const words = e => Array.from(e.childNodes).some(n => n.nodeType === 3 && n.data.trim());
                /** The one thing that the page is about, such as a banner, or the page itself. */
                const design = () => {
                    let e = document.body;
                    while (parts(e).length === 1 && !words(e) && !(e !== document.body && own(e))) e = parts(e)[0];
                    const r = e.getBoundingClientRect();
                    return r.width >= 60 && r.height >= 40 && !e.closest('svg') ? e : e.closest('svg') ? e.closest('svg') : document.body;
                };
                const page = document.documentElement, one = design();
                if (whole === null) {
                    const r = one.getBoundingClientRect();
                    return { state: 'OK', design: one !== document.body && (r.width < page.scrollWidth * 0.97 || r.height < page.scrollHeight * 0.97) ? Math.round(r.width) + ' × ' + Math.round(r.height) : '' };
                }
                const el = whole ? document.body : one;
                const data = blob => new Promise((ok, no) => { const r = new FileReader(); r.onload = () => ok(r.result); r.onerror = no; r.readAsDataURL(blob); });
                const got = new Map();
                const inline = u => {
                    if (/^data:/.test(u)) return Promise.resolve(u);
                    if (!got.has(u)) got.set(u, fetch(u, { signal: AbortSignal.timeout(12000) }).then(r => r.ok ? r.blob() : Promise.reject()).then(data).catch(() => ''));
                    return got.get(u);
                };
                const inCss = async (css, base) => {
                    for (const m of Array.from(css.matchAll(/url\((["']?)(.*?)\1\)/g))) {
                        if (/^(data:|#)/.test(m[2])) continue;
                        let u; try { u = new URL(m[2], base || document.baseURI).href; } catch (e) { continue; }
                        css = css.split(m[0]).join('url("' + await inline(u) + '")');
                    }
                    return css;
                };
                await document.fonts.ready;
                const used = new Set();
                const jobs = [], extra = [];
                let n = 0;
                const styled = (from, to) => {
                    const s = getComputedStyle(from);
                    let css = '';
                    for (const k of s) if (!/^(?:transition|animation|-webkit-locale|cursor|will-change|user-select)/.test(k)) css += k + ':' + s.getPropertyValue(k) + ';';
                    css += 'animation:none;transition:none;';
                    s.fontFamily.split(',').forEach(f => used.add(f.trim().replace(/^["']|["']$/g, '').toLowerCase()));
                    if (/url\(/.test(css)) jobs.push(inCss(css).then(c => to.setAttribute('style', c)));
                    else to.setAttribute('style', css);
                    for (const p of ['::before', '::after']) {
                        const q = getComputedStyle(from, p);
                        if (!q.content || q.content === 'none' || q.content === 'normal') continue;
                        const name = 'lime' + n++; to.classList.add(name);
                        let rule = ''; for (const k of q) if (!/^(?:transition|animation)/.test(k)) rule += k + ':' + q.getPropertyValue(k) + ';';
                        jobs.push(inCss(rule).then(c => extra.push('.' + name + p + '{' + c + '}')));
                    }
                };
                const copy = from => {
                    const tag = from.tagName.toUpperCase();
                    if (/^(SCRIPT|NOSCRIPT|LINK|TEMPLATE|STYLE|IFRAME)$/.test(tag) && !from.closest('svg')) return null;
                    let to;
                    if (tag === 'CANVAS' || tag === 'VIDEO') {
                        to = document.createElement('img');
                        try {
                            let c = from;
                            if (tag === 'VIDEO') { c = document.createElement('canvas'); c.width = from.videoWidth; c.height = from.videoHeight; c.getContext('2d').drawImage(from, 0, 0); }
                            to.src = c.toDataURL('image/png');
                        } catch (e) {}
                    } else to = from.cloneNode(false);
                    styled(from, to);
                    if (tag === 'IMG') { to.removeAttribute('srcset'); to.removeAttribute('loading'); jobs.push(inline(from.currentSrc || from.src).then(u => { to.src = u; })); }
                    if (tag === 'IMAGE') { const u = from.getAttribute('href') || from.getAttribute('xlink:href'); if (u && !/^data:/.test(u)) jobs.push(inline(new URL(u, document.baseURI).href).then(x => to.setAttribute('href', x))); }
                    if (tag === 'INPUT') to.setAttribute('value', from.value);
                    if (tag === 'TEXTAREA') { to.textContent = from.value; return to; }
                    for (const c of from.childNodes) {
                        if (c.nodeType === 3) to.appendChild(document.createTextNode(c.data));
                        else if (c.nodeType === 1) { const k = copy(c); if (k) to.appendChild(k); }
                    }
                    return to;
                };
                const r = el.getBoundingClientRect();
                const w = Math.ceil(whole ? Math.max(page.scrollWidth, r.width) : r.width), h = Math.ceil(whole ? Math.max(page.scrollHeight, r.height) : r.height);
                const body = copy(el);
                // It stands alone now, so its place on the page has to go.
                body.style.margin = whole ? getComputedStyle(el).margin : '0';
                if (!whole) for (const k of ['position', 'left', 'top', 'right', 'bottom', 'transform', 'inset']) body.style.setProperty(k, k === 'position' ? 'relative' : k === 'transform' ? 'none' : 'auto');
                if (!whole) { body.style.boxSizing = 'border-box'; body.style.width = r.width + 'px'; body.style.height = r.height + 'px'; }
                // Letters of the web have to go along.
                const faces = [];
                const sheets = async (list, base) => {
                    for (const rule of list) {
                        if (rule.type === 5) { const f = rule.style.getPropertyValue('font-family').trim().replace(/^["']|["']$/g, '').toLowerCase(); if (used.has(f) && document.fonts.check('12px "' + f + '"')) faces.push(await inCss(rule.cssText, base)); }
                        else if (rule.type === 3 && rule.styleSheet) await sheet(rule.styleSheet);
                    }
                };
                const sheet = async s => {
                    let rules = null;
                    try { rules = s.cssRules; } catch (e) {
                        try { const t = await (await fetch(s.href, { signal: AbortSignal.timeout(12000) })).text(); const x = new CSSStyleSheet(); x.replaceSync(t); rules = x.cssRules; } catch (f) {}
                    }
                    if (rules) await sheets(rules, s.href);
                };
                for (const s of document.styleSheets) await sheet(s);
                await Promise.all(jobs);
                const back = whole ? [getComputedStyle(page), getComputedStyle(document.body)].map(s => s.backgroundColor).find(c => !/^(transparent|rgba\(\d+, \d+, \d+, 0\))$/.test(c)) || '#fff' : '';
                const box = document.createElement('div');
                box.setAttribute('xmlns', 'http://www.w3.org/1999/xhtml');
                box.setAttribute('style', 'margin:0;width:' + w + 'px;height:' + h + 'px;overflow:hidden;' + (back ? 'background:' + back : ''));
                const css = document.createElement('style'); css.textContent = faces.join('\n') + extra.join('\n');
                box.append(css, body);
                const scale = Math.max(1, Math.min(3, 3000 / Math.max(w, h), Math.sqrt(16e6 / (w * h)), 8192 / Math.max(w, h)));
                const least = Math.min(scale, Math.sqrt(24e6 / (w * h)));
                const svg = '<svg xmlns="http://www.w3.org/2000/svg" width="' + w * least + '" height="' + h * least + '" viewBox="0 0 ' + w + ' ' + h + '"><foreignObject x="0" y="0" width="' + w + '" height="' + h + '">' + new XMLSerializer().serializeToString(box) + '</foreignObject></svg>';
                const img = new Image();
                img.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, ''));
                await img.decode();
                // The first drawing can come before the letters are there.
                await new Promise(ok => setTimeout(ok, 200));
                const c = document.createElement('canvas'); c.width = Math.round(w * least); c.height = Math.round(h * least);
                c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
                const png = await new Promise(ok => c.toBlob(ok, 'image/png'));
                if (!png) throw 0;
                await window.__limeSendFile(png, $nameJson);
                return { state: 'OK', size: c.width + ' × ' + c.height };
            })().then(o => { window.__limeSnap = JSON.stringify(o); }, e => { window.__limeSnap = JSON.stringify({ state: 'FAILED', why: String(e).slice(0, 80) }); });
        """.trimIndent()
    }

    /**
     * Finds the video behind number [id]. "links" are its addresses. Only when there are none, or
     * with [inPage], the page reads the video itself, and [buildReadPictureJs] gets it. With
     * [maybe] it is not sure that there is a video at all.
     */
    fun buildGrabFilmJs(id: String, inPage: Boolean, maybe: Boolean = false): String {
        val idJson = JSONObject.quote(id)
        return """
            (function() {
                const id = $idJson, inPage = $inPage, maybe = $maybe;
                const p = (window.__limePics || {})[id], F = window.__limeFilm;
                if (!p || !F) return JSON.stringify({ state: 'FAILED', links: [], size: 0, why: 'not on the page' });
                const key = inPage ? 'inPage' : 'film';
                const jobs = p.jobs = p.jobs || {};
                const web = list => list.filter(u => /^https:/.test(u));
                if (!jobs[key]) {
                    const job = jobs[key] = { state: 'RUNNING', links: [], data: '', why: [] };
                    const S = window.__limeSave, wait = S.wait, label = S.label;
                    const read = blob => new Promise((ok, no) => { const f = new FileReader(); f.onload = () => ok(String(f.result).split(',')[1] || ''); f.onerror = no; f.readAsDataURL(blob); });
                    const fits = blob => blob && blob.size < 80e6 && blob.size > 1000 && !/^(text|image|application\/json)/.test(blob.type);
                    const take = async u => {
                        try {
                            const mine = /^blob:/.test(u) || new URL(u).origin === location.origin;
                            const r = await fetch(u, { credentials: mine ? 'include' : 'omit' });
                            const blob = r.ok ? await r.blob() : null;
                            if (!fits(blob)) { job.why.push('page ' + (r.ok ? blob.type || 'empty' : r.status)); return false; }
                            job.data = await read(blob);
                        } catch (e) { job.why.push('page ' + (/^blob:/.test(u) ? 'stream' : 'blocked')); }
                        return Boolean(job.data);
                    };
                    /** The page's own download button in one of the [places], which can be in a menu there. */
                    const viaButton = async places => {
                        let b = places.map(e => S.downloads(e, true)[0]).find(x => x);
                        if (!b) for (const e of places) {
                            const more = Array.from(e.querySelectorAll('button,[role="button"]')).find(x => x.getAttribute('aria-haspopup') === 'menu' || /^(?:more|options|more (?:options|actions))\b/i.test(label(x).trim()));
                            if (!more) continue;
                            const known = new Set(S.downloads(document, true));
                            for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup']) more.dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, { bubbles: true, cancelable: true, button: 0 }));
                            if (!document.querySelector('[role="menu"]')) more.click();
                            for (let i = 0; i < 8 && !b; i++) { await wait(150); b = S.downloads(document, true).find(x => !known.has(x)); }
                            if (b) break;
                            escape(more);
                        }
                        if (!b) { job.why.push('no button'); return; }
                        const got = await S.press(b, async f => {
                            if (f.blob) { if (!fits(f.blob)) return ''; job.data = await read(f.blob); return job.data ? 'DONE' : ''; }
                            if (/^https:/.test(f.url)) { job.links.unshift(f.url); return 'DONE'; }
                            return await take(f.url) ? 'DONE' : 'SOON';
                        }, 15);
                        if (!got) job.why.push('button gave nothing');
                    };
                    const escape = at => {
                        const esc = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true };
                        (at || document.activeElement || document.body).dispatchEvent(new KeyboardEvent('keydown', esc));
                        document.dispatchEvent(new KeyboardEvent('keyup', esc));
                    };
                    /** The parts of the page around [el] that belong to it alone. */
                    const around = el => {
                        const out = [];
                        for (let e = el.parentElement, i = 0; e && e !== document.body && i < 10; i++, e = e.parentElement) {
                            if (Array.from(e.querySelectorAll('img,video')).filter(x => x !== el && !el.contains(x) && x !== p.video && x.getBoundingClientRect().width >= 80).length > 1 || (e.innerText || '').length > 400) break;
                            out.push(e);
                        }
                        return out;
                    };
                    // Taps the still the way the user would, takes the address of the video that opens, and closes it again.
                    const probe = async el => {
                        const target = el.closest('button,a,[role="button"]') || el;
                        if (target.tagName === 'A' && target.href && new URL(target.href, location.href).origin !== location.origin) return [];
                        const videos = () => Array.from(document.querySelectorAll('video'));
                        const before = new Map(videos().map(v => [v, F.own(v).join()]));
                        const boxes = new Set(document.querySelectorAll('[role="dialog"],dialog'));
                        const place = location.href, since = performance.now();
                        const at = el.getBoundingClientRect();
                        const spot = { bubbles: true, cancelable: true, composed: true, view: window, clientX: at.x + at.width / 2, clientY: at.y + at.height / 2, button: 0 };
                        for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup']) (el.isConnected ? el : target).dispatchEvent(new (t[0] === 'p' ? PointerEvent : MouseEvent)(t, spot));
                        (el.click ? el : target).click();
                        let found = null, links = [];
                        for (let i = 0; i < (maybe ? 18 : 40) && !links.length; i++) {
                            await wait(200);
                            found = videos().find(v => F.own(v).length && before.get(v) !== F.own(v).join()) || found;
                            if (found) { found.muted = true; links = F.links(found).concat(F.own(found)); }
                        }
                        const loaded = performance.getEntriesByType('resource').filter(r => r.startTime >= since && F.isVideo(r.name) && !/[?&]byte(start|end)=/.test(r.name)).map(r => r.name);
                        if (links.length || !maybe) links = links.concat(loaded);
                        if (found) { try { found.pause(); } catch (e) {} }
                        const box = Array.from(document.querySelectorAll('[role="dialog"],dialog')).filter(d => !boxes.has(d)).pop();
                        const opened = box || (found && found.closest('[role="dialog"],dialog'));
                        // What plays is only a stream, so the button in the big view has to give the file.
                        if ((found || !maybe) && !web(links).length && opened && !(found && F.own(found).length && await take(F.own(found)[0]))) await viaButton([opened]);
                        if (box) {
                            const close = Array.from(box.querySelectorAll('button,[role="button"]')).find(b => /^(close|back|dismiss|x|×)\b/i.test(label(b)) || /close/i.test(b.getAttribute('data-testid') || ''));
                            if (close) close.click();
                            await wait(300);
                        }
                        if (box ? box.isConnected : !found) {
                            escape();
                            await wait(200);
                        }
                        if (location.href !== place) { history.back(); await wait(400); }
                        return links;
                    };
                    (async () => {
                        let el = p.el;
                        if (!el.isConnected && p.src) el = Array.from(document.images).find(i => (i.currentSrc || i.src) === p.src) || el;
                        job.links = inPage && jobs.film ? jobs.film.links.slice() : F.links(el).concat(p.video ? F.own(p.video) : []);
                        const add = list => { job.links = Array.from(new Set(job.links.concat(list))); };
                        add([]);
                        const before = web(job.links).join();
                        if (!web(job.links).length && !inPage) {
                            // Only the page itself can read what it keeps in its memory.
                            for (const u of job.links) if (await take(u)) return;
                            if (!maybe && el.isConnected) await viaButton(around(el));
                            if (!job.data && !web(job.links).length && el.isConnected) add(await probe(el));
                        }
                        if (inPage) {
                            for (const u of job.links.slice(0, 4)) if (await take(u)) return;
                            if (el.isConnected) await viaButton(around(el));
                            if (!job.data && web(job.links).join() === before && el.isConnected) add(await probe(el));
                            if (!job.data && web(job.links).join() === before) throw 0;
                        }
                        if (!job.data && !job.links.length) throw 0;
                        if (!job.data && !web(job.links).length) for (const u of job.links) if (await take(u)) return;
                    })().then(() => { p.data = job.data || p.data; job.state = 'OK'; }, () => { job.state = 'FAILED'; });
                }
                const job = jobs[key];
                // The still can have been read from the same number since then.
                if (job.state === 'OK' && job.data) p.data = job.data;
                return JSON.stringify({ state: job.state, links: web(job.links), size: job.data.length, why: Array.from(new Set(job.why)).slice(-4).join(', ') });
            })();
        """.trimIndent()
    }

    /**
     * Smart Watchdog diagnostic: inspects the live WebView DOM for login screens,
     * Cloudflare/captcha blocks, rate-limit banners, or missing chat input boxes.
     */
    fun buildDiagnosePageJs(): String {
        return """
            (function() {
                try {
                    $ASK_JS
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
                    // A page that is about to be replaced must not get the message any more.
                    const old = window.__limeOld === true;
                    // A question card can take the place of the box.
                    const hasInput = !old && document.readyState !== 'loading' && (inputSelectors.some(sel => document.querySelector(sel)) || Boolean(askCard()));

                    // Sites also keep hidden checks on pages that work well.
                    const hasCaptcha = !old && !hasInput && (Boolean(
                        document.querySelector('iframe[src*="challenges.cloudflare.com"], iframe[src*="turnstile"], #challenge-running')
                    ) || bodyText.includes('verify you are human') || bodyText.includes('checking if the site connection is secure'));

                    const needsLogin = !old && !hasInput && document.readyState !== 'loading' && (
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
                        /^(log in|login|sign in|continue with (?:facebook|instagram|email|meta))$/i.test((el.innerText || '').trim())
                    ));

                    // Only looked at when no answer comes, because old chats can hold these words too.
                    // The notice stands under the last message, which is far down on the page.
                    const lastText = (document.body ? document.body.innerText : '').slice(-2500).toLowerCase();
                    const LIMIT = /you(?:[\u2019']ve| have) (?:reached|hit) (?:your|the|our|a)\b[^.\n]{0,60}\b(?:limit|cap|quota)|you(?:[\u2019']re| are) (?:now )?out of (?:free |your )?(?:messages|requests|usage)|usage limit (?:reached|exceeded|resets)|too many requests|limit reached/;
                    const rateLimited = LIMIT.test(bodyText) || LIMIT.test(lastText);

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
                        const text = answer.replace(/https?:\/\/googleusercontent\.com\/immersive_entry_chip\/\d+/g, '\n\n<LimeApp title=""/>\n\n').replace(/https?:\/\/googleusercontent\.com\/\w+\/\d+/g, '').replace(/\n{3,}/g, '\n\n').trim();
                        out.push({ user: false, text: text || 'This answer has only pictures. Open Gemini under AI accounts to see it.' });
                    }
                }
                return { state: out.some(m => !m.user) ? 'OK' : 'NONE', messages: out };
            });
        })();
    """.trimIndent()

    /** Deletes one chat from the Gemini account. "state" is OK when it is gone. */
    fun buildDeleteGeminiChatJs(chatId: String): String = """
        (function() {
            $GEMINI_REQUEST_JS
            const chat = ${JSONObject.quote(chatId)};
            return runJob('delete ' + chat, async () => {
                // The answer to this request can be empty, so the list tells whether it worked.
                let problem = null;
                await ask('GzXR5e', ['c_' + chat]).catch(e => { problem = e; });
                if (problem && problem.message !== 'E0') throw problem;
                const left = await ask('hNvQHb', ['c_' + chat, 1, null, 1, [1], [4], null, 1])
                    .catch(e => { if (problem && !/^E/.test(e.message)) throw e; return []; });
                return left.some(d => Array.isArray(d[0]) && d[0].length) ? { state: 'FAILED', code: 'STILL' } : { state: 'OK' };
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
