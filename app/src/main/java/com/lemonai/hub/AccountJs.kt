package com.lemonai.hub

import org.json.JSONObject

/**
 * The chats in the user's own ChatGPT and Claude accounts. The scripts run in the page that the
 * user has signed in to and use the page's own requests. Like the ones for Gemini they return at
 * once: call them again until "state" is no longer RUNNING.
 */
object AccountJs {

    private const val JOBS = """
        const jobs = window.__limeJobs = window.__limeJobs || {};
        const get = async (url, options) => {
            const stop = new AbortController();
            const timer = setTimeout(() => stop.abort(), 20000);
            try {
                const r = await fetch(url, Object.assign({ credentials: 'include', signal: stop.signal }, options || {}));
                if (!r.ok) throw new Error('H' + r.status);
                const text = await r.text();
                try { return JSON.parse(text); } catch (e) { return {}; }
            } catch (e) {
                throw /^H\d/.test(e.message) ? e : new Error(e.name === 'AbortError' ? 'TIME' : 'NET');
            } finally { clearTimeout(timer); }
        };
        const runJob = (key, host, work) => {
            if (location.hostname.replace(/^www\./, '') !== host || document.readyState === 'loading') return JSON.stringify({ state: 'LOADING' });
            const job = jobs[key];
            if (job && job.done) { delete jobs[key]; return JSON.stringify(job.done); }
            if (!job) {
                const mine = jobs[key] = {};
                work().then(r => { mine.done = r; }, e => {
                    const code = String(e.message || e).slice(0, 40);
                    mine.done = { state: code === 'SIGNED_OUT' ? code : 'FAILED', code: code };
                });
            }
            return JSON.stringify({ state: 'RUNNING' });
        };
        const token = async () => {
            const known = window.__limeToken;
            if (known && Date.now() - known.at < 300000) return known.value;
            const s = await get('/api/auth/session');
            if (!s.accessToken) throw new Error('SIGNED_OUT');
            window.__limeToken = { value: s.accessToken, at: Date.now() };
            return s.accessToken;
        };
        const chatgpt = async (path, options) => {
            const key = await token();
            const o = options || {};
            o.headers = Object.assign({ Authorization: 'Bearer ' + key }, o.headers || {});
            return get('/backend-api/' + path, o).catch(e => { if (e.message === 'H401') delete window.__limeToken; throw e; });
        };
        const claude = async (path, options) => {
            let all;
            try { all = await get('/api/organizations'); } catch (e) { throw /^H40[13]/.test(e.message) ? new Error('SIGNED_OUT') : e; }
            if (!Array.isArray(all) || !all.length) throw new Error('SIGNED_OUT');
            const last = (document.cookie.match(/(?:^|; )lastActiveOrg=([^;]+)/) || [])[1];
            const org = all.find(o => o.uuid === last) || all.find(o => (o.capabilities || []).includes('chat')) || all[0];
            return get('/api/organizations/' + org.uuid + '/' + path, options);
        };
        const clean = t => String(t || '').replace(/\ue200[^\ue201]*\ue201/g, '').replace(/[\ue000-\uf8ff]/g, '').trim();
        // ChatGPT marks a text in a box of its own like this. The app shows it in a box as well.
        const boxes = t => t.replace(/^:::writing(\{[^\n]*\})?[ \t]*\n([\s\S]*?)\n:::[ \t]*$/gm, (m, a, b) => {
            const about = /subject="([^"]*)"/.exec(a || '');
            const mark = b.includes('```') ? '````' : '```';
            return mark + 'writing\n' + (about ? 'Subject: ' + about[1] + '\n\n' : '') + b.trim() + '\n' + mark;
        });
        const joined = list => {
            const out = [];
            for (const m of list) {
                if (!m.text) continue;
                const last = out[out.length - 1];
                if (last && !last.user && !m.user) last.text += '\n\n' + m.text; else out.push(m);
            }
            return { state: out.some(m => !m.user) ? 'OK' : 'NONE', messages: out };
        };
    """

    fun list(engine: Int, limit: Int): String = if (engine == EngineConfigStore.IDX_CHATGPT) """
        (function() {
            $JOBS
            return runJob('list', 'chatgpt.com', async () => {
                const data = await chatgpt('conversations?offset=0&limit=$limit&order=updated');
                const chats = (data.items || []).slice(0, $limit).map(c => ({ id: c.id, title: c.title || 'New chat', url: 'https://chatgpt.com/c/' + c.id }));
                return { state: chats.length ? 'OK' : 'NONE', chats: chats };
            });
        })();
    """.trimIndent() else """
        (function() {
            $JOBS
            return runJob('list', 'claude.ai', async () => {
                const data = await claude('chat_conversations?limit=$limit');
                const all = (Array.isArray(data) ? data : data.data || []).slice();
                all.sort((a, b) => String(b.updated_at).localeCompare(String(a.updated_at)));
                const chats = all.slice(0, $limit).map(c => ({ id: c.uuid, title: c.name || 'New chat', url: 'https://claude.ai/chat/' + c.uuid }));
                return { state: chats.length ? 'OK' : 'NONE', chats: chats };
            });
        })();
    """.trimIndent()

    /** The messages of one chat, oldest first, as {user, text}. */
    fun history(engine: Int, chatId: String): String {
        val idJson = JSONObject.quote(chatId)
        return if (engine == EngineConfigStore.IDX_CHATGPT) """
            (function() {
                $JOBS
                const id = $idJson;
                return runJob('chat ' + id, 'chatgpt.com', async () => {
                    const data = await chatgpt('conversation/' + encodeURIComponent(id));
                    const map = data.mapping || {};
                    const list = [];
                    for (let n = map[data.current_node], i = 0; n && i < 2000; n = map[n.parent], i++) {
                        const m = n.message;
                        if (!m || !m.content || (m.metadata || {}).is_visually_hidden_from_conversation) continue;
                        const role = (m.author || {}).role;
                        const parts = m.content.parts || [];
                        const pictures = parts.some(p => p && typeof p === 'object' && /image/.test(p.content_type || ''));
                        // A tool answers only when it made a picture.
                        if (role !== 'user' && role !== 'assistant' && !(role === 'tool' && pictures)) continue;
                        if (role === 'assistant' && m.recipient && m.recipient !== 'all') continue;
                        if (!/^(?:text|multimodal_text)$/.test(m.content.content_type)) continue;
                        let text = boxes(clean(role === 'tool' ? '' : parts.filter(p => typeof p === 'string').join('\n\n')));
                        if (pictures) text = (text + '\n\n*Picture. Open ChatGPT under AI accounts to see it.*').trim();
                        list.unshift({ user: role === 'user', text: text });
                    }
                    return joined(list);
                });
            })();
        """.trimIndent() else """
            (function() {
                $JOBS
                const id = $idJson;
                return runJob('chat ' + id, 'claude.ai', async () => {
                    const data = await claude('chat_conversations/' + encodeURIComponent(id) + '?tree=True&rendering_mode=messages&render_all_tools=true');
                    const all = data.chat_messages || [];
                    const byId = new Map(all.map(m => [m.uuid, m]));
                    let list = [];
                    for (let m = byId.get(data.current_leaf_message_uuid), i = 0; m && i < 2000; m = byId.get(m.parent_message_uuid), i++) list.unshift(m);
                    if (!list.length) list = all;
                    return joined(list.map(m => ({
                        user: m.sender === 'human',
                        text: clean((m.content || []).filter(c => c.type === 'text').map(c => c.text).join('\n\n') || m.text)
                    })));
                });
            })();
        """.trimIndent()
    }

    /** Deletes one chat from the account. "state" is OK when it is gone, also when it was gone before. */
    fun delete(engine: Int, chatId: String): String {
        val idJson = JSONObject.quote(chatId)
        return if (engine == EngineConfigStore.IDX_CHATGPT) """
            (function() {
                $JOBS
                const id = $idJson;
                return runJob('delete ' + id, 'chatgpt.com', async () => {
                    const r = await chatgpt('conversation/' + encodeURIComponent(id), {
                        method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ is_visible: false })
                    }).catch(e => { if (e.message !== 'H404') throw e; return { success: true }; });
                    return r.success === false ? { state: 'FAILED', code: 'NO' } : { state: 'OK' };
                });
            })();
        """.trimIndent() else """
            (function() {
                $JOBS
                const id = $idJson;
                return runJob('delete ' + id, 'claude.ai', async () => {
                    await claude('chat_conversations/' + encodeURIComponent(id), { method: 'DELETE' }).catch(e => { if (e.message !== 'H404') throw e; });
                    return { state: 'OK' };
                });
            })();
        """.trimIndent()
    }

    /** Lets ChatGPT write down a recording, the way its own microphone button does. */
    fun transcribe(fileId: String, language: String): String {
        val idJson = JSONObject.quote(fileId)
        val languageJson = JSONObject.quote(language)
        return """
            (function() {
                $JOBS
                const id = $idJson;
                return runJob('voice ' + id, 'chatgpt.com', async () => {
                    const entry = (window.__limeFiles || {})[id];
                    if (!entry) throw new Error('NO_FILE');
                    const bin = atob(entry.chunks.join(''));
                    const bytes = Uint8Array.from(bin, c => c.charCodeAt(0));
                    delete window.__limeFiles[id];
                    const form = new FormData();
                    form.append('file', new File([bytes], entry.name, { type: entry.mime }));
                    if ($languageJson) form.append('language', $languageJson);
                    const r = await chatgpt('transcribe', { method: 'POST', body: form });
                    return { state: 'OK', text: String(r.text || '') };
                });
            })();
        """.trimIndent()
    }
}
