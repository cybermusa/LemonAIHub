// Reads and helps the post composer of Meta Business Suite. The app calls it as (this)(op, argument).
// Everything is found by the words a person reads, since the page has no steady names for its parts.
(function (op, arg) {
  const norm = t => (t || '').replace(/[\u200b\u00a0\u200e\u200f\u202a-\u202e]/g, ' ').replace(/\s+/g, ' ').trim();
  const seen = el => {
    if (!el) return false;
    const r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return false;
    const s = getComputedStyle(el);
    // Switches and date fields are often see-through, with a drawing over them.
    return s.visibility !== 'hidden' && s.display !== 'none' && (el.tagName === 'INPUT' || +s.opacity > 0.05);
  };
  const all = selector => [...document.querySelectorAll(selector)].filter(seen);
  const labelOf = el => norm(el.getAttribute('aria-label') || el.innerText || el.value || el.getAttribute('placeholder') || '');
  const things = () => all('button,[role=button],a[href],[role=menuitem],[role=switch],[role=checkbox],[role=radio],[role=option],[role=tab],[role=combobox],[role=spinbutton],input,textarea,[contenteditable=true]');
  const buttons = re => all('button,[role=button],[role=menuitem],a[href]').filter(el => re.test(labelOf(el)));
  const word = re => all('span,div,h1,h2,h3,h4,label').find(el => el.children.length === 0 && re.test(norm(el.textContent)));
  // The control that stands closest to some words.
  const near = (el, selector) => {
    for (let p = el, up = 0; p && up < 5; p = p.parentElement, up++) {
      const found = [...p.querySelectorAll(selector)].filter(seen);
      if (found.length) return found[0];
    }
    return null;
  };

  const composer = () => !!word(/^Post details$/) || (!!word(/^Post to$/) && !!word(/^Media$/));
  // There can be more than one box: the one with words in it is the one that was written in.
  const textbox = () => {
    const boxes = ['[contenteditable=true][role=textbox]', '[contenteditable=true]', 'textarea'].flatMap(all);
    return boxes.find(el => norm(el.value !== undefined ? el.value : el.innerText)) || boxes[0];
  };
  const toggle = () => { const w = word(/^Set date and time$/); return w && near(w, '[role=switch],input[type=checkbox]'); };
  const isOn = el => !!el && (el.getAttribute('aria-checked') === 'true' || el.checked === true);
  const dateLike = /^([A-Z][a-z]{2,8} \d{1,2}, \d{4}|\d{1,2}\/\d{1,2}\/\d{4}|\d{1,2} [A-Z][a-z]{2,8},? \d{4})$/;
  const dateBox = () => all('input').find(el => dateLike.test(norm(el.value)) || /mm\/dd\/yyyy/i.test(el.placeholder || ''));
  const fields = () => all('input,[role=spinbutton]');
  const piece = re => fields().find(el => re.test(el.getAttribute('aria-label') || ''));
  // What a field may say about itself. A spinner keeps its value in more than one place, or in only one of them.
  const says = el => [el.value, el.getAttribute('aria-valuetext'), el.innerText, el.getAttribute('aria-valuenow')].map(v => norm(v === null || v === undefined ? '' : String(v)));
  const half = el => {
    if (!el) return '';
    for (const t of says(el).slice(0, 3)) {
      const m = /^([ap])\.?\s?m?\.?$/i.exec(t) || /\b([ap])\.?m\b/i.exec(t);
      if (m) return m[1].toUpperCase() + 'M';
    }
    const n = el.getAttribute('aria-valuenow');
    return n === '0' ? 'AM' : n === '1' ? 'PM' : '?';
  };
  const number = el => {
    const found = says(el).map(t => /\d+/.exec(t)).find(Boolean);
    return found ? found[0].padStart(2, '0') : '';
  };
  const parts = () => ({ hours: piece(/hour/i), minutes: piece(/minute/i), meridiem: piece(/meridiem|am\/pm|am or pm|day ?period/i) || fields().find(el => says(el).slice(0, 2).some(t => /^[AP]M$/i.test(t))) });
  const timeShown = () => {
    const p = parts();
    if (p.hours && p.minutes) return number(p.hours) + ':' + number(p.minutes) + (p.meridiem ? ' ' + half(p.meridiem) : '');
    const one = all('input').find(el => /^\d{1,2}:\d{2}\s*([AP]M)?$/i.test(norm(el.value)));
    return one ? norm(one.value) : '';
  };
  // The button that sends the post: the lowest one that says so.
  const sender = () => buttons(/^(Publish|Schedule)$/).sort((a, b) => b.getBoundingClientRect().top - a.getBoundingClientRect().top)[0];
  const off = el => !el || el.disabled === true || el.getAttribute('aria-disabled') === 'true';
  // The name of the page stands in more than one place: where to post, in the preview, and at the story.
  const pageName = () => {
    const lines = (document.body.innerText || '').split('\n').map(norm).filter(Boolean);
    const ok = t => t && t.length <= 75 && !/^(Post to|Media|Share to|Text|Facebook( Feed preview| story.*)?|Create post|Select.*|Share photos.*)$/i.test(t) ? t : '';
    const after = w => { const i = lines.indexOf(w); return i < 0 ? '' : ok(lines[i + 1]); };
    const now = lines.findIndex(t => /^Just now\b/.test(t));
    return after('Post to') || (now > 0 ? ok(lines[now - 1]) : '') || after('Share to');
  };

  const named = name => {
    if (name === 'createPost') return buttons(/^Create post$/)[0];
    if (name === 'addMedia') return buttons(/^Add (photo\/video|video|photos\/videos)$/i)[0];
    if (name === 'fromDevice') return buttons(/upload from (your )?(computer|device)|^upload( video)?$/i)[0];
    if (name === 'textbox') return textbox();
    if (name === 'toggle') return toggle();
    if (name === 'date') return dateBox();
    if (name === 'calendar') return window.__limeDay;
    if (name === 'time') return all('input').find(el => /^\d{1,2}:\d{2}\s*([AP]M)?$/i.test(norm(el.value)));
    if (name === 'hours' || name === 'minutes' || name === 'meridiem') return parts()[name];
    if (name === 'send') return sender();
    if (/^#\d+$/.test(name)) return things()[+name.slice(1)];
    return null;
  };

  const run = {
    state: () => {
      const is = composer();
      const box = is ? textbox() : null;
      const send = is ? sender() : null;
      return {
        login: /\/(login|checkpoint|two_step)/.test(location.pathname) || all('input[type=password]').length > 0,
        composer: is,
        home: !is && buttons(/^Create post$/).length > 0,
        page: is ? pageName() : '',
        media: is && /\d{3,4}\s*[×x]\s*\d{3,4}/.test(document.body.innerText),
        // Signs that a video is on the post, also when the line with its size is not in the words of the page.
        attached: is && (/your video may not render|publish your video as a reel/i.test(document.body.innerText) || !!document.querySelector('video')),
        textbox: !!box,
        text: box ? norm(box.value !== undefined ? box.value : box.innerText) : '',
        toggle: is && !!toggle(),
        scheduled: is && isOn(toggle()),
        date: is ? norm((dateBox() || {}).value) : '',
        time: is ? timeShown() : '',
        ready: is && !off(send),
        send: send ? labelOf(send) : '',
        said: ((document.body.innerText || '').match(/(your (post|video|reel) (is|was|has been) [^\n.]{0,40}(published|scheduled)|(post|reel|video) (published|scheduled))/i) || [''])[0],
      };
    },
    // Where to put the finger, as parts of the width and height of what is shown.
    spot: () => {
      const el = named(arg);
      if (!el) return { found: false };
      el.scrollIntoView({ block: 'center', inline: 'center' });
      const r = el.getBoundingClientRect();
      const v = window.visualViewport || { offsetLeft: 0, offsetTop: 0, width: innerWidth, height: innerHeight };
      return { found: true, x: (r.left + r.width / 2 - v.offsetLeft) / v.width, y: (r.top + r.height / 2 - v.offsetTop) / v.height };
    },
    // Puts words into the text of the post, the way a paste does. The box of the page keeps its own copy of
    // the text and breaks when its words are changed from outside, so it is only ever handed a paste.
    write: () => {
      const box = textbox();
      if (!box) return { ok: false };
      box.focus();
      if (box.value !== undefined) {
        const set = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(box), 'value').set;
        set.call(box, arg);
        box.dispatchEvent(new Event('input', { bubbles: true }));
        return { ok: true };
      }
      // Text that is there already was marked a moment ago, so that the paste takes its place.
      if (!norm(box.innerText)) {
        const range = document.createRange();
        range.selectNodeContents(box.querySelector('[data-text], br, p') || box);
        range.collapse(true);
        const sel = getSelection();
        sel.removeAllRanges();
        sel.addRange(range);
      }
      const data = new DataTransfer();
      data.setData('text/plain', arg);
      box.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
      return { ok: true };
    },
    // What to press next in an open calendar to reach a day (year-month-day): the day, or an arrow to its month.
    calendar: () => {
      window.__limeDay = null;
      const [y, m, d] = arg.split('-').map(Number);
      const months = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];
      const off = el => el.disabled || el.getAttribute('aria-disabled') === 'true';
      const cells = 'td,[role=gridcell],[role=button],button';
      // A day that says its whole date.
      const month = months[m - 1];
      const whole = new RegExp('(\\b' + month + ' ' + d + '(st|nd|rd|th)?,? ' + y + ')|(\\b' + d + ' ' + month + ',? ' + y + ')', 'i');
      let found = all(cells).find(el => !off(el) && whole.test(norm(el.getAttribute('aria-label'))));
      if (found) { window.__limeDay = found; return { at: 'day' }; }
      // Or a calendar with the name of its month over the days.
      const title = new RegExp('^(' + months.join('|') + ') (\\d{4})$');
      const head = all('div,span,h2,h3,h4').find(el => el.children.length === 0 && title.test(norm(el.textContent)));
      if (!head) return { at: 'none' };
      let box = head;
      const days = () => [...box.querySelectorAll('*')].filter(el => el.children.length === 0 && /^\d{1,2}$/.test(norm(el.textContent)) && seen(el));
      while (box.parentElement && days().length < 28) box = box.parentElement;
      if (days().length < 28) return { at: 'none' };
      const [, name, year] = title.exec(norm(head.textContent));
      const away = (y - Number(year)) * 12 + (m - 1 - months.indexOf(name));
      if (away !== 0) {
        const arrows = [...box.querySelectorAll('button,[role=button]')].filter(el => seen(el) && !off(el) && !/^\d{1,2}$/.test(norm(el.innerText)));
        const named = arrows.find(el => (away > 0 ? /next|forward/i : /prev|back/i).test(labelOf(el)));
        const bare = arrows.filter(el => !norm(el.innerText));
        found = named || (away > 0 ? bare[bare.length - 1] : bare[0]);
        if (!found) return { at: 'none' };
        window.__limeDay = found;
        return { at: away > 0 ? 'next' : 'previous' };
      }
      // Days of the months around may stand there too: low numbers come first for this month, high ones last.
      const same = days().filter(el => Number(norm(el.textContent)) === d && !off(el.closest(cells) || el));
      if (!same.length) return { at: 'none' };
      window.__limeDay = d < 15 ? same[0] : same[same.length - 1];
      return { at: 'day' };
    },
    // The fields of the page, in words, for when something did not work.
    about: () => {
      const line = el => [el.tagName.toLowerCase(), el.type, el.getAttribute('role'), el.getAttribute('aria-label'), el.value !== undefined ? 'value=' + el.value : norm(el.innerText).slice(0, 30), el.getAttribute('aria-valuetext') && 'valuetext=' + el.getAttribute('aria-valuetext'), el.getAttribute('aria-valuenow') && 'valuenow=' + el.getAttribute('aria-valuenow'), el.placeholder, el.readOnly ? 'readonly' : ''].filter(Boolean).join(' | ').slice(0, 120);
      const fields = all('input,textarea,[role=spinbutton],[contenteditable=true]').map(line);
      const popups = all('[role=dialog],[role=grid],[role=listbox]').slice(0, 3).map(el => el.getAttribute('role') + ': ' + norm(el.innerText).slice(0, 200));
      return { text: ['Fields of the page:'].concat(fields.slice(0, 20), popups).join('\n') };
    },
    // Whether the page shows a caption from its beginning to its end, in whatever part of it. The box
    // of the text can change into something else once it is left, while its words stay for all to see.
    holds: () => {
      const flat = t => (t || '').replace(/[^\p{L}\p{N}]/gu, '');
      const wanted = flat(arg);
      if (!wanted) return { ok: false };
      const start = wanted.slice(0, 30), end = wanted.slice(-15);
      const texts = [document.body.innerText].concat(all('textarea').map(el => el.value), all('[contenteditable]').map(el => el.textContent)).map(flat);
      return { ok: texts.some(t => {
        for (let i = t.indexOf(start); i >= 0; i = t.indexOf(start, i + 1)) {
          // The end has to belong to this beginning, not to another copy further on.
          if (t.slice(i, i + wanted.length + 10).includes(end)) return true;
        }
        return false;
      }) };
    },
    // Brings a part of the page into view by its heading. A page may leave out the words of what is far off.
    show: () => {
      const head = [...document.querySelectorAll('div,span,h2,h3,h4')].find(el => el.children.length === 0 && norm(el.textContent) === arg);
      if (head) head.scrollIntoView({ block: 'center' });
      return { ok: !!head };
    },
    // Keeps the page at the size it has. A phone zooms into the field that is written in, and stays there.
    still: () => {
      const wide = document.documentElement.clientWidth;
      const v = window.visualViewport;
      if (!wide || !v) return { ok: false };
      const scale = Math.min(1, v.width * v.scale / wide);
      let meta = document.querySelector('meta[name=viewport]');
      if (!meta) meta = document.head.appendChild(Object.assign(document.createElement('meta'), { name: 'viewport' }));
      meta.content = 'width=' + wide + ', initial-scale=' + scale + ', minimum-scale=' + scale + ', maximum-scale=' + scale + ', user-scalable=no';
      return { ok: true };
    },
    // Lets go of the text box.
    leave: () => {
      if (document.activeElement) document.activeElement.blur();
      return { ok: true };
    },
    // Puts a value into a field: [name, value].
    fill: () => {
      const [name, value] = JSON.parse(arg);
      const el = named(name);
      if (!el) return { ok: false };
      el.focus();
      if (el.isContentEditable) {
        // Such a box keeps its own copy of the text: it only takes a paste.
        const data = new DataTransfer();
        data.setData('text/plain', value);
        el.dispatchEvent(new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }));
        return { ok: true };
      }
      if (el.select) el.select();
      document.execCommand('insertText', false, value);
      if (el.value !== undefined && el.value !== value) {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, value);
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
      }
      return { ok: true };
    },
    // Marks all of a field, so that what is typed next takes its place.
    mark: () => {
      const el = named(arg);
      if (!el) return { ok: false };
      el.focus();
      if (el.select) el.select();
      else document.execCommand('selectAll');
      return { ok: true };
    },
    // What can be pressed or filled, for an AI that is asked to help and for finding faults.
    list: () => ({ things: things().slice(0, 90).map((el, n) => ({ n, what: el.getAttribute('role') || el.tagName.toLowerCase(), label: labelOf(el).slice(0, 60) })).filter(t => t.label || t.what !== 'a') }),
  };
  try {
    return JSON.stringify(run[op]());
  } catch (e) {
    return JSON.stringify({ error: String(e) });
  }
})
