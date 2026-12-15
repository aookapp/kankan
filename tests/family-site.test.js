'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {test} = require('node:test');
const {Script} = require('node:vm');

const docs = path.resolve(__dirname, '../docs');
const home = new URL('https://aookapp.github.io/kankan/');
const pages = ['family/', 'family/cards/', 'family/practice/'];
const read = key => fs.readFileSync(path.join(docs, key), 'utf8');
const resolve = url => url.pathname.slice(home.pathname.length) +
    (url.pathname.endsWith('/') ? 'index.html' : '');

test('the family site is a self-contained guide and only links to the Community download page', () => {
    const intro = read('family/index.html');
    assert.match(intro, /橙色「看看电视」暂未开放下载/);
    assert.match(intro, /需自行添加/);
    assert.match(intro, /href="\.\.\/".*下载看看TV 通用版/);
    const download = read('index.html');
    assert.match(download, /href="family\/"/);
    assert.match(download, /family\/practice\/\?edition=community/);
    assert.match(download, /family\/cards\/\?edition=community/);
    for (const folder of pages) {
        const page = read(folder + 'index.html');
        const base = new URL(folder, home);
        assert.doesNotMatch(page, /\.(?:apk|m3u8?|xml|gz|zip)\b|<iframe|<form|<script[^>]*\bsrc="https?:/i);
        const ids = [...page.matchAll(/\bid="([^"]+)"/g)].map(m => m[1]);
        assert.equal(ids.length, new Set(ids).size);
        for (const [, attr, ref] of page.matchAll(/\b(href|src|srcset|content)="([^"]+)"/g)) {
            if (attr === 'content' && !ref.startsWith('https:')) continue;
            const url = new URL(ref, base);
            if (url.origin !== home.origin) {
                assert.equal(attr,'href');
                assert.equal(url.href, 'https://github.com/aookapp/kankan');
                continue;
            }
            assert.ok(url.pathname.startsWith(home.pathname));
            const file = resolve(url);
            assert.ok(fs.statSync(path.join(docs, file)).isFile(), ref);
            if (url.hash) assert.ok(read(file).includes('id="' + url.hash.slice(1) + '"'), ref);
        }
        const js = read(folder + folder.split('/').at(-2) + '.js');
        new Script(js);
        assert.doesNotMatch(js, /\b(?:fetch|sendBeacon|XMLHttpRequest|WebSocket|localStorage|sessionStorage|indexedDB|getUserMedia)\b|document\.cookie/);
        const css = read(folder + folder.split('/').at(-2) + '.css');
        assert.doesNotMatch(css, /@import\b|url\s*\(\s*['"]?https?:/i);
    }
});

test('practice and print expose the two editions and the same five real launcher designs', () => {
    const guide = read('family/practice/index.html');
    const cards = read('family/cards/index.html');
    for (const edition of ['family', 'community']) {
        for (const content of [guide, cards]) assert.ok(content.includes('value="' + edition + '"'));
        for (const icon of ['wink', 'sun', 'night', 'mint', 'retro']) {
            assert.ok(cards.includes('value="' + icon + '"'));
            assert.ok(guide.includes('data-icon="' + icon + '"'));
            for (const art of ['tv-' + icon, 'banner-' + edition + '-' + icon]) {
                const bytes = fs.readFileSync(path.join(docs, 'family/media', art + '.png'));
                assert.equal(bytes.toString('hex', 0, 8), '89504e470d0a1a0a');
                assert.ok(bytes.length > 1024);
            }
        }
    }
    assert.match(read('family/cards/cards.css'), /@page[\s\S]*A4/i);
    assert.match(read('family/practice/practice.js'), /localService/);
});

function cardsPage({ua = '', print = null, query = ''} = {}) {
    const html = read('family/cards/index.html');
    const elements = {};
    for (const [, id] of html.matchAll(/\bid="([^"]+)"/g)) {
        elements[id] = {
            textContent: '', hidden: false,
            addEventListener(type, handler) { this[type] = handler; },
            setAttribute(name, value) { this[name] = value; },
            scrollIntoView() { this.scrolled = true; }
        };
    }
    for (const name of ['edition','icon']) {
        const select = html.split('<select id="' + name + '">')[1].split('</select>')[0];
        const opts = [...select.matchAll(/<option value="([^"]+)"[^>]*>([^<]+)</g)];
        const el = elements[name];
        el.options = opts.map(([,value,text]) => ({value,text}));
        Object.defineProperty(el, 'value', {
            set(value) { this.selectedIndex = this.options.findIndex(opt => opt.value === value); },
            get() { return this.options[this.selectedIndex]?.value || ''; }
        });
    }
    function flags() {
        const values = new Set();
        return {
            toggle(key, on) { if (on) values.add(key); else values.delete(key); },
            contains(key) { return values.has(key); }
        };
    }
    const list = elements.instructions;
    list.classList = flags();
    list.children = [...html.matchAll(/<h3>([^<]+)<\/h3>/g)].map(([,title]) => ({
        classList: flags(), querySelector: () => ({textContent: title})
    }));
    const logos = [{complete:true,naturalWidth:192},{complete:true,naturalWidth:192}];
    const document = {
        getElementById: id => elements[id],
        querySelector: name => name === '.choices' && {},
        querySelectorAll: name => ['[data-logo]','.paper img'].includes(name) ? logos : []
    };
    new Script(read('family/cards/cards.js')).runInNewContext({
        document, navigator: {userAgent:ua}, location: {protocol:'https:',search:query},
        history: {replaceState() { throw new Error('Browser disallows history changes'); }},
        window: {print}
    });
    return {...elements, logos};
}

test('one step at a time, all steps, and restart use the same four card illustrations', () => {
    const ui = cardsPage({query:'?edition=community&icon=retro'});
    assert.match(ui.practice.href, /edition=community&icon=retro$/);
    assert.equal(ui.instructions.children.length, 4);
    assert.equal(ui.prev.disabled, true);
    for (let n=0; n<4; n++) {
        assert.equal(ui.progress.textContent, (n+1)+' / 4');
        assert.equal(ui.instructions.children[n].classList.contains('current'), true);
        if (n<3) ui['next-step'].click();
    }
    assert.equal(ui['next-step'].disabled,true);
    ui.continue.click();
    assert.equal(ui.progress.textContent,'1 / 4');
    ui['next-step'].click();
    ui.expand.click();
    assert.equal(ui.instructions.classList.contains('single'),false);
    assert.equal(ui.continue.hidden,true);
    ui.expand.click();
    assert.equal(ui.instructions.classList.contains('single'),true);
    assert.equal(ui.progress.textContent,'2 / 4');
    ui.prev.click();
    assert.equal(ui.progress.textContent,'1 / 4');
    assert.equal(ui.paging.scrolled,true);
});

test('embedded browsers keep the card usable even without printing or history changes', () => {
    const ui=cardsPage({ua:'Mobile MicroMessenger', print() {}, query:'?edition=unknown&icon=unknown'});
    assert.equal(ui.print.hidden,true);
    assert.match(ui.ready.textContent,/微信/);
    assert.equal(ui.icon.value,'wink');
    ui.edition.value='community';
    ui.edition.change();
    assert.equal(ui.icon.value,'sun');
    assert.equal(ui.logos[1].src,ui.logos[0].src);
    assert.match(ui.banner.src,/banner-community-sun\.png$/);
    assert.equal(cardsPage().print.hidden,true);
});

test('print waits for usable images and reports a blocked native print dialog', () => {
    let attempts=0;
    const ui=cardsPage({print() { attempts++; throw new Error('Unavailable'); }});
    ui.logos[1].complete=false;
    ui.print.click();
    assert.match(ui.ready.textContent,/加载/);
    ui.logos[1].complete=true;
    ui.logos[1].naturalWidth=0;
    ui.print.click();
    assert.match(ui.ready.textContent,/没有载入/);
    assert.equal(attempts,0);
    ui.logos[1].naturalWidth=192;
    ui.print.click();
    assert.equal(attempts,1);
    assert.match(ui.ready.textContent,/浏览器/);
});
