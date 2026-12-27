package com.lemonai.hub

import org.json.JSONObject

object JsOrchestratorEngine {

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
     * Attempts to open Gemini's model selector menu and pick the model matching keyword (e.g. "Neon").
     * Safely does nothing if the model is already active or not found.
     */
    fun buildSelectGeminiModelJs(modelKeyword: String): String {
        val kwJson = JSONObject.quote(modelKeyword.lowercase())
        return """
            (function() {
                try {
                    const kw = $kwJson;
                    if (!kw) return 'SKIP';
                    const triggers = Array.from(document.querySelectorAll('button, [role="button"]'));
                    const switcher = triggers.find(el => {
                        const t = (el.innerText || el.getAttribute('aria-label') || '').toLowerCase();
                        return t.includes('gemini') || t.includes('model') || t.includes('2.5') || t.includes('flash') || t.includes('pro') || t.includes('neon');
                    });
                    if (!switcher) return 'NO_SWITCHER';
                    if ((switcher.innerText || '').toLowerCase().includes(kw)) return 'ALREADY_SELECTED';
                    switcher.click();
                    setTimeout(function() {
                        const items = Array.from(document.querySelectorAll('[role="menuitem"], [role="option"], button, li'));
                        const target = items.find(el => (el.innerText || '').toLowerCase().includes(kw));
                        if (target) target.click();
                    }, 350);
                    return 'CLICKED';
                } catch (e) {
                    return 'ERR';
                }
            })();
        """.trimIndent()
    }

    /**
     * Injects a prompt into the target AI WebView and clicks Send.
     */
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
                    el.dispatchEvent(new InputEvent('input', { bubbles: true, inputType: 'insertText', data: value }));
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
                let input = null;
                for (const sel of selectors) {
                    const el = document.querySelector(sel);
                    if (el) { input = el; break; }
                }
                if (!input) return 'NO_INPUT';

                if (input.tagName === 'TEXTAREA' || input.tagName === 'INPUT') {
                    input.focus();
                    setNativeValue(input, promptText);
                } else {
                    setEditable(input, promptText);
                }

                setTimeout(function() {
                    const btnSelectors = [
                        'button[data-testid="send-button"]',
                        'button[aria-label*="Send" i]',
                        'button[aria-label*="Submit" i]',
                        'button.send-button',
                        'button[type="submit"]',
                        'div[role="button"][aria-label*="Send" i]'
                    ];
                    for (const sel of btnSelectors) {
                        const btns = Array.from(document.querySelectorAll(sel));
                        for (const b of btns) {
                            if (b && !b.disabled) { b.click(); return; }
                        }
                    }
                    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true, cancelable: true }));
                }, 300);

                return 'SENT';
            })();
        """.trimIndent()
    }

    /**
     * Reads the latest assistant response text and streaming state from ChatGPT, Gemini, Claude, or DeepSeek.
     * Returns JSON: { "count": N, "text": "...", "streaming": true/false }
     */
    fun buildReadLatestResponseJs(engineIndex: Int): String {
        return """
            (function() {
                try {
                    const idx = $engineIndex;
                    let nodes = [];
                    if (idx === 0) {
                        nodes = Array.from(document.querySelectorAll('[data-message-author-role="assistant"], article[data-testid^="conversation-turn"] .markdown'));
                    } else if (idx === 1) {
                        nodes = Array.from(document.querySelectorAll('model-response, message-content, .model-response-text'));
                    } else if (idx === 2) {
                        nodes = Array.from(document.querySelectorAll('.font-claude-message, [data-test-render-count] .grid, div[data-is-streaming]'));
                    } else {
                        nodes = Array.from(document.querySelectorAll('.ds-markdown, .markdown-body'));
                    }

                    const stopBtn = document.querySelector('button[aria-label*="Stop" i], button[data-testid="stop-button"]');
                    const streaming = Boolean(stopBtn && stopBtn.offsetParent !== null);

                    let latestText = '';
                    if (nodes.length > 0) {
                        const last = nodes[nodes.length - 1];
                        latestText = (last.innerText || last.textContent || '').trim();
                    }
                    return JSON.stringify({
                        count: nodes.length,
                        text: latestText,
                        streaming: streaming
                    });
                } catch (e) {
                    return JSON.stringify({ count: 0, text: '', streaming: false });
                }
            })();
        """.trimIndent()
    }
}
