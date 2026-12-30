// Reads and helps the post composer of Meta Business Suite, and the one for reels on facebook.com, which
// is the only one that takes a thumbnail. The app calls it as (this)(op, argument).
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
  const everywhere = selector => [...document.querySelectorAll(selector)].filter(seen);

  // On facebook.com posting goes on in a window over the feed, one step after the other. The steps before
  // and after can lie beside it out of sight, and what is in the feed is never of any interest.
  const onSite = /^(www|web)\.facebook\.com$/.test(location.hostname);
  const live = el => {
    if (!seen(el) || el.closest('[inert],[hidden],[aria-hidden="true"]')) return false;
    const r = el.getBoundingClientRect();
    const box = el.closest('[role=dialog]');
    const b = box ? box.getBoundingClientRect() : { left: 0, right: innerWidth };
    const x = r.left + r.width / 2;
    return x >= b.left && x <= b.right;
  };
  const words = () => [...document.querySelectorAll('[role=dialog] span,[role=dialog] div,[role=dialog] h1,[role=dialog] h2,[role=dialog] h3')].filter(el => el.children.length === 0);
  // The names of some steps are also words on other steps, so each is known by words of its own.
  const steps = [
    ['schedule', /^Choose a date and time in the future|^Schedule for later$/],
    ['thumb', /^Upload your own thumbnail$|^Edit thumbnail$/],
    ['settings', /^Reel settings$/],
    ['edit', /^Edit reel$/],
    ['post', /^Create post$/],
  ];
  const stepNow = () => {
    const all = words();
    for (const [name, re] of steps) {
      const el = all.find(w => re.test(norm(w.textContent)) && live(w));
      if (el) return { name, box: el.closest('[role=dialog]') };
    }
    return { name: '', box: null };
  };
  const step = onSite ? stepNow() : { name: '', box: null };
  const all = selector => !onSite ? everywhere(selector) : !step.box ? [] : [...step.box.querySelectorAll(selector)].filter(live);
  const MIND = /^What['’]s on your mind, (.+?)\?$/;
  const mind = () => [...document.querySelectorAll('span,div')].find(el => el.children.length === 0 && MIND.test(norm(el.textContent)) && seen(el) && !el.closest('[role=dialog]'));
  const pressable = el => el && (el.closest('button,[role=button],[role=menuitem],[role=radio],a[href]') || el);
  // The upload, as long as the window shows how far it is.
  const percent = () => {
    const el = all('span,div').find(w => w.children.length === 0 && /^\d{1,3}\s?%$/.test(norm(w.textContent)));
    return el ? parseInt(norm(el.textContent), 10) : -1;
  };
  // What stands under "Scheduling options" on the last step: "Publish now", or the planned time.
  const planned = () => {
    const lines = step.box ? step.box.innerText.split('\n').map(norm).filter(Boolean) : [];
    const i = lines.indexOf('Scheduling options');
    return step.name === 'settings' && i >= 0 ? lines[i + 1] || '' : '';
  };
  const cover = () => {
    const big = all('img').map(el => [el.getBoundingClientRect(), el]).sort((a, b) => b[0].width * b[0].height - a[0].width * a[0].height)[0];
    return big ? (big[1].currentSrc || big[1].src || '').slice(-120) : '';
  };
  const switchAt = re => { const w = word(re); return w && near(w, '[role=switch],input[type=checkbox]'); };

  const labelOf = el => norm(el.getAttribute('aria-label') || el.innerText || el.value || el.getAttribute('placeholder') || '');
  const things = () => (onSite && !step.box ? everywhere : all)('button,[role=button],a[href],[role=menuitem],[role=switch],[role=checkbox],[role=radio],[role=option],[role=tab],[role=combobox],[role=spinbutton],input,textarea,[contenteditable=true]');
  // On facebook.com a button can have its name in many places, above all one that is only a drawing.
  const labelsOf = el => !onSite ? [labelOf(el)] : [labelOf(el), norm(el.innerText), el.getAttribute('title')]
    .concat((el.getAttribute('aria-labelledby') || '').split(/\s+/).filter(Boolean).map(id => (document.getElementById(id) || {}).textContent))
    .concat([...el.querySelectorAll('[aria-label],[alt],title')].slice(0, 6).map(x => x.getAttribute('aria-label') || x.getAttribute('alt') || x.textContent)).map(norm).filter(Boolean);
  const buttons = re => all('button,[role=button],[role=menuitem],a[href]').filter(el => labelsOf(el).some(t => re.test(t)));
  const middle = el => { const r = el.getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + r.height / 2, r }; };
  // The first drawing to the right of "Add to your post": photos and videos.
  const firstIcon = () => {
    const w = word(/^Add to your post$/i);
    if (!w) return null;
    const at = middle(w);
    // The words can stand in a box that is as wide as the whole row.
    const range = document.createRange();
    range.selectNodeContents(w);
    const end = range.getBoundingClientRect().right;
    const inRow = el => { const m = middle(el); return seen(el) && Math.abs(m.y - at.y) < 24 && m.x > end && m.r.width < 90 && !el.contains(w); };
    for (const selector of ['button,[role=button],label,a,[tabindex]', 'i,img,svg']) {
      const found = [...step.box.querySelectorAll(selector)].filter(inRow).sort((a, b) => middle(a).x - middle(b).x);
      if (found.length) return found[0];
    }
    return null;
  };
  // A button that lies on the picture of the reel.
  const onCover = () => {
    const big = step.name === 'settings' && all('img').sort((a, b) => b.getBoundingClientRect().width * b.getBoundingClientRect().height - a.getBoundingClientRect().width * a.getBoundingClientRect().height)[0];
    if (!big) return null;
    const r = big.getBoundingClientRect();
    return all('button,[role=button]').find(el => { const m = middle(el); return m.x > r.left && m.x < r.right && m.y > r.top && m.y < r.bottom && !el.contains(big); });
  };
  const fileFields = () => step.box ? [...step.box.querySelectorAll('input[type=file]')].filter(el => !el.disabled) : [];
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
  // Some fields are no inputs: they only show their name and what was chosen.
  const inWords = re => onSite && step.name === 'schedule' ? all('[role=combobox],[role=button],button,label').map(el => [el, norm(el.innerText).split(' ').length < 9 && re.exec(norm(el.innerText))]).find(x => x[1]) : null;
  const DATE_IN = /([A-Z][a-z]{2,8} \d{1,2}, \d{4}|\d{1,2}\/\d{1,2}\/\d{4}|\d{1,2} [A-Z][a-z]{2,8},? \d{4})/, TIME_IN = /(\d{1,2}:\d{2}\s?([AP]M)?)/i;
  const dateBox = () => all('input').find(el => dateLike.test(norm(el.value)) || /mm\/dd\/yyyy/i.test(el.placeholder || '')) || (inWords(DATE_IN) || [])[0];
  const dateShown = () => { const el = dateBox(); return !el ? '' : el.value !== undefined && el.tagName === 'INPUT' ? norm(el.value) : (DATE_IN.exec(norm(el.innerText)) || [''])[0]; };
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
    return one ? norm(one.value) : ((inWords(TIME_IN) || [])[1] || [''])[0];
  };
  // The button that sends the post: the lowest one that says so.
  const sender = () => buttons(onSite ? /^(Post|Publish|Schedule|Share|Share now|Schedule (post|reel))$/ : /^(Publish|Schedule)$/).sort((a, b) => b.getBoundingClientRect().top - a.getBoundingClientRect().top)[0];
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
    if (onSite) {
      if (name === 'mind') return pressable(mind());
      if (name === 'profile') return everywhere('[role=button],button').find(el => /^(your profile|account|account controls and settings)$/i.test(norm(el.getAttribute('aria-label')))) || null;
      // The row of a profile in the menu. Its name has to be the very same.
      if (name.startsWith('who:')) {
        const wanted = name.slice(4).toLowerCase();
        const row = [...document.querySelectorAll('[role=dialog] *,[role=menu] *,[role=list] *')].find(el => el.children.length === 0 && live(el) && norm(el.textContent).toLowerCase() === wanted);
        return row ? pressable(row) : everywhere('[role=button],button,[role=radio],a[href]').find(el => norm(el.getAttribute('aria-label')).toLowerCase() === 'switch to ' + wanted);
      }
      if (name === 'allProfiles') return everywhere('[role=button],button,a[href]').find(el => /^see all profiles$/i.test(labelOf(el)));
      if (name === 'addVideo') return buttons(/^Add (photos?|videos?)\s*(\/|and|or)\s*(photos?|videos?)/i)[0] || buttons(/^(photos?|videos?)\s*(\/|and|or)\s*(photos?|videos?)$/i)[0];
      if (name === 'addVideo2') return firstIcon();
      if (name === 'upload2') { const w = word(/^Upload your own thumbnail$/); return w && near(w, 'button,[role=button],label'); }
      if (name === 'next') return buttons(/^Next$/)[0];
      if (name === 'editThumb') return buttons(/^Edit( thumbnail| cover( photo)?| reel cover)?$/i)[0] || onCover();
      if (name === 'upload') return buttons(/^Upload( (image|photo|thumbnail))?$/i)[0];
      if (name === 'save') return buttons(/^Save$/)[0];
      if (name === 'scheduling') return pressable(word(/^Scheduling options$/));
      if (name === 'later') return buttons(/^Schedule for later$/)[0];
      if (name === 'aiLabel') return switchAt(/^Add AI label$/);
      if (name === 'option') return window.__limeOption;
    }
    if (name === 'createPost') return buttons(/^Create post$/)[0];
    if (name === 'addMedia') return buttons(/^Add (photo\/video|video|photos\/videos)$/i)[0];
    if (name === 'fromDevice') return buttons(/upload from (your )?(computer|device)|^upload( video)?$/i)[0];
    if (name === 'textbox') return textbox();
    if (name === 'toggle') return toggle();
    if (name === 'date') return dateBox();
    if (name === 'calendar') return window.__limeDay;
    if (name === 'time') return all('input').find(el => /^\d{1,2}:\d{2}\s*([AP]M)?$/i.test(norm(el.value))) || (inWords(TIME_IN) || [])[0];
    if (name === 'hours' || name === 'minutes' || name === 'meridiem') return parts()[name];
    if (name === 'send') return sender();
    if (/^#\d+$/.test(name)) return things()[+name.slice(1)];
    return null;
  };

  const run = {
    state: () => {
      if (onSite) {
        // Nobody listens to a page behind the chat.
        document.querySelectorAll('video,audio').forEach(v => { v.muted = true; });
        const who = MIND.exec(norm((mind() || {}).textContent));
        const box = step.name === 'settings' ? textbox() : null;
        const send = step.name === 'settings' ? sender() : null;
        const next = named('next');
        // Only what the page itself says about the post counts, not the words of the feed.
        const told = everywhere('[role=alert],[role=status],[role=dialog],[aria-live]').filter(el => el !== step.box && !el.contains(step.box)).map(el => el.innerText || '').join('\n');
        const media = step.name === 'post' && (percent() >= 0 || !!step.box.querySelector('video') || buttons(/^remove (post attachment|video|photo|media)/i).length > 0);
        return {
          login: /\/(login|checkpoint|two_step)/.test(location.pathname) || everywhere('input[type=password]').length > 0,
          who: who ? who[1] : '',
          page: who ? who[1] : '',
          step: step.name,
          windows: [...document.querySelectorAll('[role=dialog]')].filter(live).length,
          media, percent: percent(),
          next: !!next && !off(next),
          text: box ? norm(box.value !== undefined ? box.value : box.innerText) : '',
          textbox: !!box,
          cover: step.name === 'thumb' || step.name === 'settings' ? cover() : '',
          save: !off(named('save')),
          date: step.name === 'schedule' ? dateShown() : '',
          time: step.name === 'schedule' ? timeShown() : '',
          planned: planned(),
          boost: isOn(switchAt(/^Boost (post|reel)$/)),
          ai: isOn(switchAt(/^Add AI label$/)),
          ready: !!send && !off(send),
          send: send ? labelOf(send) : '',
          said: (told.match(/(post|video|reel)[^\n]{0,60}(published|scheduled|processed|processing|shared|posted)/i) || [''])[0],
        };
      }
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
        date: is ? dateShown() : '',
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
      // Sideways, a window of facebook.com would show parts of the step beside this one.
      el.scrollIntoView({ block: 'center', inline: onSite ? 'nearest' : 'center' });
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
    // The time in an open list of times.
    option: () => {
      const flat = t => norm(t).toUpperCase().replace(/\s/g, '').replace(/^0/, '');
      window.__limeOption = everywhere('[role=option],[role=menuitemradio],[role=menuitem]').find(el => flat(el.innerText) === flat(arg)) || null;
      return { ok: !!window.__limeOption };
    },
    // Opens the file window of the step through its own input, for a button that did not open it.
    file: () => {
      const input = fileFields().find(el => arg !== 'video' || /video|\*\/\*|mp4/.test(el.accept) || !el.accept);
      if (input) input.click();
      return { ok: !!input };
    },
    // Presses a button from inside the page, for one that a tap does not reach.
    press: () => {
      const el = named(arg);
      if (el) typeof el.click === 'function' ? el.click() : el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
      return { ok: !!el };
    },
    // What there is to press in the open window, in a few words, to find out why it did not go on.
    here: () => {
      if (!onSite || !step.box) return { text: '' };
      const names = all('button,[role=button]').slice(0, 14).map(el => (labelsOf(el)[0] || '?').slice(0, 24));
      const icon = firstIcon();
      return { text: 'Buttons: ' + names.join(', ') + '. File fields: ' + (fileFields().map(el => (el.accept || 'any').slice(0, 24)).join('; ') || 'none') + '.' + (icon ? ' First icon: ' + icon.tagName.toLowerCase() + ' ' + (labelsOf(icon)[0] || '?').slice(0, 24) + '.' : '') };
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
      let found = everywhere(cells).find(el => !off(el) && whole.test(norm(el.getAttribute('aria-label'))));
      if (found) { window.__limeDay = found; return { at: 'day' }; }
      // Or a calendar with the name of its month over the days.
      const title = new RegExp('^(' + months.join('|') + ') (\\d{4})$');
      const head = everywhere('div,span,h2,h3,h4').find(el => el.children.length === 0 && title.test(norm(el.textContent)));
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
      const popups = everywhere('[role=dialog],[role=grid],[role=listbox]').slice(0, 3).map(el => el.getAttribute('role') + ': ' + norm(el.innerText).slice(0, 200));
      return { text: ['Fields of the page:' + (onSite ? ' step ' + (step.name || 'none') : '')].concat(fields.slice(0, 20), popups).join('\n') };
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
