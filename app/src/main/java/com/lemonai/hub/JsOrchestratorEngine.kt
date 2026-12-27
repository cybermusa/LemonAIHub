package com.lemonai.hub

import org.json.JSONObject

object JsOrchestratorEngine {

    /**
     * Converts a rendered reply back to Markdown. Plain innerText drops the ``` fences,
     * and without them neither the ZIP packager nor the chat screen can find the code.
     */
    private val TO_MARKDOWN_JS = """
        function toMarkdown(root) {
            const BLOCK = /^(P|DIV|SECTION|ARTICLE|UL|OL|BLOCKQUOTE|RESPONSE-ELEMENT|MESSAGE-CONTENT)$/;
            function codeText(el) {
                const cm = el.querySelector('.cm-content');
                const src = cm || el.querySelector('code') || el;
                return (src.innerText || src.textContent || '').replace(/\u00a0/g, ' ').replace(/\s+$/, '');
            }
            function codeLang(el) {
                const code = el.querySelector('code');
                const m = ((code && code.className) || '').match(/language-([\w+#.-]+)/);
                if (m) return m[1];
                const label = el.querySelector('.code-block-decoration span') || el.querySelector('.code-block-decoration');
                const t = label ? (label.innerText || '').trim().split('\n')[0].toLowerCase() : '';
                return /^[\w+#.-]{1,20}$/.test(t) ? t : '';
            }
            function fence(el) {
                const body = codeText(el);
                const mark = body.includes('```') ? '````' : '```';
                return '\n\n' + mark + codeLang(el) + '\n' + body + '\n' + mark + '\n\n';
            }
            function kids(el) { return Array.from(el.childNodes).map(walk).join(''); }
            function walk(n) {
                if (n.nodeType === 3) return n.textContent.replace(/\s+/g, ' ');
                if (n.nodeType !== 1) return '';
                const tag = n.tagName;
                if (/^(BUTTON|SCRIPT|STYLE|SVG|MAT-ICON|TEMPLATE)$/i.test(tag)) return '';
                if (n.getAttribute('aria-hidden') === 'true' || n.hidden || n.hasAttribute('data-hide-from-message-actions')) return '';
                if (/(^|\s)(sr-only|cdk-visually-hidden)(\s|$)/.test(n.getAttribute('class') || '')) return '';
                if (tag === 'PRE' || tag === 'CODE-BLOCK') return fence(n);
                if (tag === 'BR') return '\n';
                if (tag === 'HR') return '\n\n';
                if (tag === 'CODE') return '`' + n.textContent + '`';
                if (tag === 'STRONG' || tag === 'B') {
                    const t = kids(n).trim();
                    return t ? '**' + t + '**' : '';
                }
                if (/^H[1-6]$/.test(tag)) return '\n\n## ' + kids(n).trim() + '\n\n';
                if (tag === 'LI') {
                    const list = n.parentElement;
                    const ordered = list && list.tagName === 'OL';
                    const no = ordered ? (list.start || 1) + Array.from(list.children).indexOf(n) : 0;
                    // \u0001 keeps the depth of a nested list while spaces are cleaned up below.
                    let depth = 0;
                    for (let e = list && list.parentElement; e && e !== root; e = e.parentElement) if (e.tagName === 'LI') depth++;
                    return '\n' + '\u0001'.repeat(depth) + (ordered ? no + '. ' : '- ') + kids(n).trim() + '\n';
                }
                if (tag === 'TABLE') {
                    const rows = Array.from(n.querySelectorAll('tr')).map(tr => '| ' + Array.from(tr.children)
                        .map(c => kids(c).trim().replace(/\s*\n\s*/g, ' ').replace(/\|/g, '/')).join(' | ') + ' |');
                    if (!rows.length) return '';
                    const line = '|' + ' --- |'.repeat(n.querySelector('tr').children.length);
                    return '\n\n' + [rows[0], line, ...rows.slice(1)].join('\n') + '\n\n';
                }
                if (BLOCK.test(tag)) return '\n\n' + kids(n) + '\n\n';
                return kids(n);
            }
            const parts = walk(root).split(/(^(`{3,})[^\n]*\n[\s\S]*?\n\2$)/m);
            let out = '';
            for (let i = 0; i < parts.length; i += 3) {
                out += parts[i].replace(/[ \t]+\n/g, '\n').replace(/\n[ \t]+/g, '\n').replace(/\n{3,}/g, '\n\n');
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
     * Reads the latest assistant reply cleanly across ChatGPT, Gemini, Claude, and DeepSeek.
     * Uses exact stop-streaming button selectors to prevent false-positive infinite waiting.
     */
    fun buildReadLatestResponseJs(engineIndex: Int, promptAnchor: String = ""): String {
        val anchorJson = JSONObject.quote(promptAnchor)
        return """
            (function() {
                try {
                    $TO_MARKDOWN_JS
                    const idx = $engineIndex;
                    const anchor = $anchorJson;
                    let selectorList = [];
                    if (idx === 0) {
                        selectorList = [
                            '[data-message-author-role="assistant"] .markdown',
                            '[data-message-author-role="assistant"]',
                            'article[data-turn="assistant"]',
                            'article[data-testid^="conversation-turn"] .markdown',
                            'div.markdown.prose',
                            'div.markdown'
                        ];
                    } else if (idx === 1) {
                        selectorList = [
                            'model-response .markdown',
                            'model-response message-content',
                            'message-content',
                            '.model-response-text',
                            '.response-content',
                            '[data-test-id="model-response"] [data-model-response-turn-id]'
                        ];
                    } else if (idx === 2) {
                        selectorList = [
                            '.font-claude-message',
                            '.font-claude-response',
                            'div[data-is-streaming]',
                            '.standard-markdown',
                            '[data-testid="chat-message-content"]'
                        ];
                    } else {
                        selectorList = ['.ds-markdown', '.markdown-body'];
                    }

                    let nodes = [];
                    for (const sel of selectorList) {
                        const found = Array.from(document.querySelectorAll(sel)).filter(n => {
                            const txt = (n.innerText || n.textContent || '').trim();
                            return txt.length > 0;
                        });
                        if (found.length > 0) {
                            nodes = found;
                            break;
                        }
                    }

                    let latestText = '';
                    let count = nodes.length;
                    if (nodes.length > 0) {
                        const last = nodes[nodes.length - 1];
                        latestText = toMarkdown(last) || (last.innerText || '').trim();
                    }

                    // Layer 2: Universal Prompt-Anchor Text Fallback (immune to CSS class renames!)
                    // Not for Gemini: its page text around the answer is buttons and notices.
                    if (!latestText && idx !== 1 && anchor && anchor.length >= 3) {
                        const container = document.querySelector('main') || document.body;
                        const fullText = (container ? container.innerText : '') || '';
                        const pos = fullText.lastIndexOf(anchor);
                        if (pos !== -1) {
                            let after = fullText.slice(pos + anchor.length).trim();
                            // Strip common bottom UI footer chrome
                            const footers = [
                                'Ask ChatGPT', 'Message ChatGPT', 'ChatGPT can make mistakes',
                                'Ask Gemini', 'Enter a prompt here', 'Gemini can make mistakes',
                                'Reply to Claude', 'How can Claude help', 'Claude can make mistakes',
                                'Message DeepSeek'
                            ];
                            for (const f of footers) {
                                const fi = after.lastIndexOf(f);
                                if (fi !== -1 && fi > after.length - 160) {
                                    after = after.slice(0, fi).trim();
                                }
                            }
                            if (after.length > 0) {
                                latestText = after;
                                count = Math.max(count, 1);
                            }
                        }
                    }

                    const stopBtn = document.querySelector(
                        'button[data-testid="stop-button"], button[aria-label="Stop streaming"], button[aria-label="Stop generating"], button[aria-label="Stop response"]'
                    );
                    const claudeStreaming = Boolean(document.querySelector('div[data-is-streaming="true"]'));
                    const geminiTurns = document.querySelectorAll('[data-test-id="model-response"][data-turn-status]');
                    const geminiBusy = geminiTurns.length > 0 && geminiTurns[geminiTurns.length - 1].getAttribute('data-turn-status') !== 'settled';
                    const streaming = Boolean(stopBtn) || claudeStreaming || geminiBusy;

                    return JSON.stringify({
                        count: count,
                        text: latestText,
                        streaming: streaming
                    });
                } catch (e) {
                    return JSON.stringify({ count: 0, text: '', streaming: false });
                }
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
