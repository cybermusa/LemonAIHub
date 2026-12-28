package com.lemonai.hub

import org.json.JSONObject
import java.util.Locale

/** Makes a page out of the code in an answer, so that it can be looked at. */
object Preview {
    /** An address that cannot exist, so the page never has the rights of a real site. */
    const val ADDRESS = "https://preview.invalid/"

    enum class Kind { HTML, SVG, REACT, MERMAID, MARKDOWN, TABLE }

    private val fullPage = Regex("^\\s*(?:<!--[\\s\\S]*?-->\\s*)?(?:<!doctype html|<html[\\s>])", RegexOption.IGNORE_CASE)
    private val drawing = Regex("^\\s*(?:<\\?xml[^>]*>\\s*)?(?:<!--[\\s\\S]*?-->\\s*|<!DOCTYPE svg[^>]*>\\s*)*<svg[\\s>]", RegexOption.IGNORE_CASE)
    private val component = Regex("(?m)^\\s*(?:export\\s+default\\b|import\\s.+from\\s+[\"']react[\"'])")
    private val markup = Regex("(?:return|=>)\\s*\\(?\\s*<[A-Za-z>]")

    fun kindOf(code: MarkdownText.Code): Kind? {
        val body = code.body
        if (body.isBlank() || code.isWriting || ProjectFiles.isEdit(body)) return null
        val ending = Files.extension(code.fileName.orEmpty()).ifEmpty { code.lang.lowercase(Locale.US) }
        return when (ending) {
            "html", "htm", "xhtml" -> Kind.HTML
            "svg" -> Kind.SVG
            "mermaid", "mmd" -> Kind.MERMAID
            "md", "markdown" -> Kind.MARKDOWN
            "csv", "tsv" -> Kind.TABLE
            "jsx", "tsx", "react" -> Kind.REACT
            "js", "javascript", "ts", "typescript" -> if (component.containsMatchIn(body) && markup.containsMatchIn(body)) Kind.REACT else null
            "xml", "" , "text", "txt" -> if (fullPage.containsMatchIn(body)) Kind.HTML else if (drawing.containsMatchIn(body)) Kind.SVG else null
            else -> null
        }
    }

    /** The name of the file that this code would be. */
    fun nameOf(code: MarkdownText.Code): String {
        code.fileName?.let { return Files.safeName(it) }
        val title = Regex("<title>([^<]{1,80})</title>", RegexOption.IGNORE_CASE).find(code.body)?.groupValues?.get(1).orEmpty()
            .replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()
        val ending = when (kindOf(code)) {
            Kind.HTML -> "html"
            Kind.SVG -> "svg"
            Kind.REACT -> if (code.lang.startsWith("t")) "tsx" else "jsx"
            Kind.MERMAID -> "mmd"
            Kind.MARKDOWN -> "md"
            Kind.TABLE -> code.lang
            null -> ZipPackager.extensionForLanguage(code.lang)
        }
        return Files.safeName("${title.ifEmpty { "code" }}.$ending")
    }

    /** [others] are the other blocks of the same answer, because a page often comes with its styles and scripts apart. */
    fun page(code: MarkdownText.Code, others: List<MarkdownText.Code> = emptyList()): String = when (kindOf(code)) {
        Kind.HTML -> html(code.body, others)
        Kind.SVG -> "$HEAD<style>body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center}svg{max-width:100%;height:auto}</style></head><body>${code.body.replace(Regex("^\\s*<\\?xml[^>]*>"), "")}</body></html>"
        Kind.REACT -> fill(REACT, code.body, others)
        Kind.MERMAID -> fill(MERMAID, code.body)
        Kind.MARKDOWN -> fill(MARKDOWN, code.body)
        Kind.TABLE -> fill(TABLE, code.body)
        null -> ""
    }

    private fun html(body: String, others: List<MarkdownText.Code>): String {
        fun find(address: String, vararg langs: String): String? {
            if ("//" in address || address.startsWith("data:") || address.endsWith(Film.KIT)) return null
            val name = address.substringBefore('?').substringAfterLast('/')
            val named = others.filter { it.fileName?.substringAfterLast('/') == name }
            val nameless = others.filter { it.fileName == null && it.lang in langs }
            return (named.singleOrNull() ?: nameless.singleOrNull())?.body
        }
        var out = Regex("<link\\b[^>]*\\bhref=[\"']([^\"']+)[\"'][^>]*>", RegexOption.IGNORE_CASE).replace(body) { m ->
            if (!m.value.contains("stylesheet", true)) return@replace m.value
            find(m.groupValues[1], "css")?.let { "<style>\n$it\n</style>" } ?: m.value
        }
        out = Regex("<script\\b([^>]*)\\bsrc=[\"']([^\"']+)[\"']([^>]*)>\\s*</script>", RegexOption.IGNORE_CASE).replace(out) { m ->
            val script = find(m.groupValues[2], "js", "javascript") ?: return@replace m.value
            // It has to run after the page is there, like a script at the end would.
            val later = Regex("\\b(?:defer|async)\\b").containsMatchIn(m.groupValues[1] + m.groupValues[3]) && "module" !in m.value
            val safe = script.replace("</script", "<\\/script", ignoreCase = true)
            if (later) "<script>addEventListener('DOMContentLoaded',()=>{const s=document.createElement('script');s.textContent=${quote(script)};document.body.append(s)})</script>"
            else "<script${if ("module" in m.value) " type=\"module\"" else ""}>\n$safe\n</script>"
        }
        return if (fullPage.containsMatchIn(out)) out else "$HEAD</head><body>$out</body></html>"
    }

    /** Text for a script inside a page. */
    private fun quote(text: String) = JSONObject.quote(text).replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    private fun fill(page: String, body: String, others: List<MarkdownText.Code> = emptyList()): String {
        val rest = JSONObject()
        others.forEach { o -> o.fileName?.let { rest.put(it.substringAfterLast('/').substringBeforeLast('.'), o.body) } }
        val more = rest.toString().replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return page.replace("/*CODE*/", quote(body)).replace("/*OTHERS*/", more)
    }

    private const val HEAD = "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"

    private const val MARKDOWN = "$HEAD<style>body{font:16px/1.6 system-ui,sans-serif;margin:0 auto;padding:20px;max-width:720px;color:#1a1b19}pre{background:#f4f5f2;padding:14px;border-radius:10px;overflow:auto}code{font-size:14px}table{border-collapse:collapse}td,th{border:1px solid #e0e1dc;padding:6px 10px}img{max-width:100%}blockquote{margin:0;padding-left:14px;border-left:3px solid #d9dbd4}</style></head><body><script type=\"module\">" +
        "const text=/*CODE*/;try{const m=await import('https://cdn.jsdelivr.net/npm/marked@15.0.12/lib/marked.esm.js');document.body.innerHTML=m.marked.parse(text)}catch(e){document.body.innerText=text}</script></body></html>"

    private const val MERMAID = "$HEAD<style>body{margin:0;padding:16px;font:15px system-ui,sans-serif}svg{max-width:100%;height:auto}</style></head><body><div id=\"d\"></div><script type=\"module\">" +
        "const text=/*CODE*/;try{const m=(await import('https://cdn.jsdelivr.net/npm/mermaid@11.4.1/dist/mermaid.esm.min.mjs')).default;" +
        // Words as real text of the drawing, because a picture of it could not have them otherwise.
        "m.initialize({startOnLoad:false,theme:'neutral',flowchart:{htmlLabels:false},htmlLabels:false});document.getElementById('d').innerHTML=(await m.render('chart',text)).svg}catch(e){document.getElementById('d').innerText='This chart could not be drawn. '+(e.message||'Check your internet connection.');console.error(e.message||e)}</script></body></html>"

    private const val TABLE = "$HEAD<style>body{margin:0;font:14px system-ui,sans-serif;color:#1a1b19}table{border-collapse:collapse;min-width:100%}td,th{border:1px solid #e0e1dc;padding:8px 12px;text-align:left;white-space:nowrap}th{background:#f4f5f2;position:sticky;top:0}</style></head><body><table id=\"t\"></table><script>" +
        "const text=/*CODE*/.replace(/^\\ufeff/,''),first=text.split('\\n')[0],by=['\\t',';',','].find(c=>first.includes(c))||',';const rows=[];let row=[],cell='',q=false;" +
        "for(let i=0;i<text.length;i++){const c=text[i];if(q){if(c==='\"'){if(text[i+1]==='\"'){cell+=c;i++}else q=false}else cell+=c}else if(c==='\"'&&!cell)q=true;else if(c===by){row.push(cell);cell=''}else if(c==='\\n'){row.push(cell.replace(/\\r$/,''));rows.push(row);row=[];cell=''}else cell+=c}" +
        "if(cell||row.length){row.push(cell);rows.push(row)}rows.slice(0,2000).forEach((r,i)=>{const tr=t.insertRow();r.forEach(v=>{const e=document.createElement(i?'td':'th');e.textContent=v;tr.append(e)})})</script></body></html>"

    /** The code runs as modules. What it imports comes from esm.sh, and parts that are missing become plain boxes. */
    private val REACT = HEAD + """<style>body{margin:0}#lime{white-space:pre-wrap;font:14px/1.5 system-ui,sans-serif;padding:20px;color:#b3261e}</style>
<script src="https://cdn.tailwindcss.com"></script></head><body><div id="root"></div>
<script src="https://cdn.jsdelivr.net/npm/@babel/standalone@7.26.4/babel.min.js"></script>
<script>
(() => {
    const fail = m => { console.error(m); if (document.getElementById('lime')) return; const p = document.createElement('div'); p.id = 'lime'; p.textContent = m; document.body.append(p); };
    window.addEventListener('error', e => fail(e.message || 'Something did not load.'));
    window.addEventListener('unhandledrejection', e => fail(String(e.reason && e.reason.message || e.reason)));
    if (!window.Babel) return fail('The tools for this preview did not load. Check your internet connection.');
    const main = /*CODE*/, others = /*OTHERS*/, REACT = '18.3.1', imports = {}, done = new Set();
    const base = s => s.split('/').pop().replace(/\.\w+$/, '');
    const module = t => URL.createObjectURL(new Blob([t], { type: 'text/javascript' }));
    const web = s => {
        const m = s.match(/^((?:@[^/]+\/)?[^/@]+)(@[^/]+)?(\/.*)?$/) || [s, s];
        if (/^react(-dom)?$/.test(m[1])) return 'https://esm.sh/' + m[1] + '@' + REACT + (m[3] || '') + (m[1] === 'react-dom' ? '?external=react' : '');
        return 'https://esm.sh/' + m[1] + (m[2] || '') + (m[3] || '') + '?external=react,react-dom';
    };
    const stub = (names, whole) => "import * as R from 'react';const make=n=>R.forwardRef((p,ref)=>{const {asChild,variant,size,...q}=p;const t=/button|trigger/i.test(n)?'button':/^input/i.test(n)?'input':/textarea/i.test(n)?'textarea':/^label/i.test(n)?'label':'div';"
        + "const look=n==='Card'?'rounded-xl border bg-white shadow-sm ':/^Card(Header|Content|Footer)$/.test(n)?'p-4 ':n==='CardTitle'?'text-lg font-semibold ':n==='Button'?'px-4 py-2 rounded-md bg-gray-900 text-white ':n==='Input'?'border rounded-md px-3 py-2 w-full ':'';return R.createElement(t,{...q,ref,className:look+(q.className||'')})});"
        + names.map(n => 'export const ' + n + '=make(' + JSON.stringify(n) + ');').join('') + (whole ? 'export default make(' + JSON.stringify(whole) + ');' : '');
    const compile = (text, name) => {
        const out = Babel.transform(text, { filename: name + '.tsx', presets: [['react', { runtime: 'automatic' }], ['typescript', { isTSX: true, allExtensions: true, onlyRemoveTypeImports: false }]] }).code;
        return out.replace(/(^|[;\n])(\s*(?:import|export)\s*(?:([\w$]+)\s*,?\s*)?(?:\{([^}]*)\}|\*\s*as\s+[\w$]+|\*)?\s*(?:from\s*)?)(["'])([^"']+)\5/g, (all, a, head, whole, names, q, from) => {
            if (/\.(css|scss|sass|less)$/.test(from)) return a;
            if (/^https?:/.test(from)) return all;
            if (!/^(\.|@\/|~\/|\/)/.test(from)) { imports[from] = web(from); return all; }
            const key = 'lime-' + base(from);
            if (!done.has(key)) {
                done.add(key);
                const own = others[base(from)];
                imports[key] = module(own !== undefined ? compile(own, base(from)) : stub((names || '').split(',').map(n => n.trim().split(/\s+as\s+/)[0]).filter(n => /^[\w$]+$/.test(n)), whole));
            }
            return a + head + q + key + q;
        });
    };
    let text = main;
    try {
        const mounts = /\bcreateRoot\s*\(|\bReactDOM\s*\.\s*render\s*\(/.test(text);
        if (!mounts && !/\bexport\s+default\b/.test(text)) {
            const all = Array.from(text.matchAll(/(?:^|\n)\s*(?:export\s+)?(?:function|class|const|let)\s+([A-Z][\w$]*)/g)).map(m => m[1]);
            const name = all.includes('App') ? 'App' : all.pop();
            if (name) text += '\nexport default ' + name + ';';
        }
        const own = module(compile(text, 'Page'));
        for (const n of ['react', 'react-dom', 'react-dom/client', 'react/jsx-runtime']) imports[n] = web(n);
        const map = document.createElement('script'); map.type = 'importmap'; map.textContent = JSON.stringify({ imports: imports }); document.head.append(map);
        const start = document.createElement('script'); start.type = 'module';
        start.textContent = "import * as R from 'react';import * as D from 'react-dom/client';window.React=window.React||R;window.ReactDOM=window.ReactDOM||D;"
            + "try{const m=await import(" + JSON.stringify(own) + ");" + (mounts ? '' : "if(m.default)D.createRoot(document.getElementById('root')).render(R.createElement(m.default));else throw new Error('There is nothing to show in this code.');") + "}catch(e){window.dispatchEvent(new ErrorEvent('error',{message:e.message}))}";
        start.onerror = () => fail('The tools for this preview did not load. Check your internet connection.');
        document.body.append(start);
    } catch (e) { fail(e.message); }
})();
</script></body></html>"""
}
