package com.lemonai.hub

import org.json.JSONObject

object JsInjectionEngine {

    fun buildInitFileTransferJs(fileId: String, fileName: String, mimeType: String): String {
        val idJson = JSONObject.quote(fileId)
        val nameJson = JSONObject.quote(fileName)
        val mimeJson = JSONObject.quote(mimeType)
        return """
            (function() {
                window.__lemonFiles = window.__lemonFiles || {};
                window.__lemonFiles[$idJson] = {
                    name: $nameJson,
                    mime: $mimeJson,
                    chunks: []
                };
            })();
        """.trimIndent()
    }

    fun buildAppendChunkJs(fileId: String, base64Chunk: String): String {
        val idJson = JSONObject.quote(fileId)
        val chunkJson = JSONObject.quote(base64Chunk)
        return """
            (function() {
                if (window.__lemonFiles && window.__lemonFiles[$idJson]) {
                    window.__lemonFiles[$idJson].chunks.push($chunkJson);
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
                    const store = window.__lemonFiles || {};
                    const dt = new DataTransfer();

                    for (const id of ids) {
                        const entry = store[id];
                        if (!entry) continue;
                        const b64 = entry.chunks.join('');
                        const binaryStr = atob(b64);
                        const len = binaryStr.length;
                        const bytes = new Uint8Array(len);
                        for (let i = 0; i < len; i++) {
                            bytes[i] = binaryStr.charCodeAt(i);
                        }
                        const file = new File([bytes], entry.name, {
                            type: entry.mime || 'application/octet-stream',
                            lastModified: Date.now()
                        });
                        dt.items.add(file);
                        delete store[id];
                    }

                    if (dt.files.length === 0) return 'NO_FILES';

                    const fileInputs = Array.from(document.querySelectorAll('input[type="file"]'));
                    let attached = false;
                    for (const input of fileInputs) {
                        try {
                            input.files = dt.files;
                            input.dispatchEvent(new Event('input', { bubbles: true }));
                            input.dispatchEvent(new Event('change', { bubbles: true }));
                            attached = true;
                            break;
                        } catch (e) {}
                    }

                    if (!attached) {
                        const target = document.querySelector(
                            '#prompt-textarea, div.ProseMirror[contenteditable="true"], rich-textarea div[contenteditable="true"], textarea, div[contenteditable="true"]'
                        ) || document.body;

                        const dropEvent = new DragEvent('drop', {
                            bubbles: true,
                            cancelable: true,
                            dataTransfer: dt
                        });
                        target.dispatchEvent(dropEvent);

                        const pasteEvent = new ClipboardEvent('paste', {
                            bubbles: true,
                            cancelable: true,
                            clipboardData: dt
                        });
                        target.dispatchEvent(pasteEvent);
                        attached = true;
                    }
                    return attached ? 'ATTACHED' : 'FAILED';
                } catch (err) {
                    return 'ERR:' + err.message;
                }
            })();
        """.trimIndent()
    }

    fun buildSendPromptJs(promptText: String): String {
        val textJson = JSONObject.quote(promptText)
        return """
            (function() {
                const promptText = $textJson;
                const host = (window.location.hostname || '').toLowerCase();

                function setNativeValue(el, value) {
                    const proto = Object.getPrototypeOf(el);
                    const desc = Object.getOwnPropertyDescriptor(proto, 'value')
                        || Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value');
                    if (desc && desc.set) {
                        desc.set.call(el, value);
                    } else {
                        el.value = value;
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                }

                function setContentEditable(el, value) {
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

                function findInput() {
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
                    for (const sel of selectors) {
                        const el = document.querySelector(sel);
                        if (el && el.offsetParent !== null) return el;
                    }
                    return document.querySelector('textarea, div[contenteditable="true"]');
                }

                function findSendButton() {
                    const selectors = [
                        'button[data-testid="send-button"]',
                        'button[aria-label*="Send" i]',
                        'button[aria-label*="Submit" i]',
                        'button.send-button',
                        'button[type="submit"]',
                        'div[role="button"][aria-label*="Send" i]'
                    ];
                    for (const sel of selectors) {
                        const btns = Array.from(document.querySelectorAll(sel));
                        for (const btn of btns) {
                            if (btn && !btn.disabled && btn.offsetParent !== null) {
                                return btn;
                            }
                        }
                    }
                    return null;
                }

                const input = findInput();
                if (!input) return 'NO_INPUT';

                if (promptText && promptText.length > 0) {
                    if (input.tagName === 'TEXTAREA' || input.tagName === 'INPUT') {
                        input.focus();
                        setNativeValue(input, promptText);
                    } else {
                        setContentEditable(input, promptText);
                    }
                }

                setTimeout(function() {
                    const sendBtn = findSendButton();
                    if (sendBtn) {
                        sendBtn.click();
                    } else {
                        const enterDown = new KeyboardEvent('keydown', {
                            key: 'Enter',
                            code: 'Enter',
                            keyCode: 13,
                            which: 13,
                            bubbles: true,
                            cancelable: true
                        });
                        input.dispatchEvent(enterDown);
                    }
                }, 260);

                return 'OK:' + host;
            })();
        """.trimIndent()
    }
}
