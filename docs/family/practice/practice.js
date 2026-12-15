'use strict';

(() => {
  const byId = id => document.getElementById(id);
  const apps = Array.from(document.querySelectorAll('.app'));
  const keys = Array.from(document.querySelectorAll('.key'));
  const steps = Array.from(byId('steps').children);
  const icons = Array.from(document.querySelectorAll('[data-icon]'));
  // Some embedded browsers expose location.search but no URLSearchParams.
  const params = typeof URLSearchParams === 'function' ? new URLSearchParams(location.search) : {
    get(name) {
      const pair = location.search.slice(1).split('&').find(item => item.indexOf(name + '=') === 0);
      if (!pair) return null;
      try { return decodeURIComponent(pair.slice(name.length + 1)); }
      catch (error) { return null; }
    }
  };
  const edition = byId('edition');
  const player = apps.indexOf(byId('player'));
  edition.value = params.get('edition') === 'community' ? 'community' : 'family';

  // Screen, key, large instruction, and the short spoken cue. A stamp on the
  // remote is only a marker. Always tell people to press the actual button.
  const sequence = [
    ['desktop', 'ok', '按中间的确认键', '亮框选中小电视了。按中间的确认键，打开节目。'],
    ['panda', 'up', '按一下上键', '看到小熊猫了。按上面的方向键，换个台。'],
    ['town', 'ok', '按中间的确认键', '红灯笼出来了。按中间的确认键，打开选台的单子。'],
    ['list', 'back', '按三角旁的返回键', '按一下三角形旁边的返回键，收起单子。'],
    ['town', null, '练好了！', '节目回来了。上下换台，中间选台，三角旁边是返回。']
  ];
  const shift = {
    left: ['desktop', 'left', '按一下左键', '亮框在右边。按左键，向小电视移。'],
    right: ['desktop', 'right', '按一下右键', '亮框在左边。按右键，向小电视移。']
  };

  let step = 0;
  let picked = player;
  let speaking = false;
  let currentSpeech = null;

  // Do not use the browser's default or network-backed voice as a fallback.
  const synth = window.speechSynthesis;
  function localVoice() {
    if (!synth || typeof window.SpeechSynthesisUtterance !== 'function') return null;
    try {
      return synth.getVoices().find(voice => voice.localService === true && /^zh[-_](Hans[-_])?CN$/i.test(voice.lang));
    } catch (error) {
      return null;
    }
  }

  function stop() {
    if (!currentSpeech) return;
    currentSpeech.onend = currentSpeech.onerror = null;
    currentSpeech = null;
    synth.cancel();
  }

  function updateVoiceState(error = false) {
    const ready = !!localVoice();
    if (!ready || error) {
      speaking = false;
      stop();
    }
    byId('speak').disabled = !ready;
    byId('speak-label').textContent = speaking ? '再听一遍' : '听一听';
    byId('quiet').hidden = !speaking;
    let status = speaking ? '语音已开启，下一步会接着提示。' : '点喇叭后，按步骤听普通话提示。';
    if (!ready) status = '本机暂无普通话语音，跟着粗框练习就好。';
    else if (error) status = '暂时无法播报，跟着粗框练习或再点一次喇叭。';
    byId('voice-state').textContent = status;
  }

  function say(words) {
    if (!speaking || document.hidden) return;
    stop();
    const voice = localVoice();
    if (!voice) return updateVoiceState();
    try {
      const phrase = new SpeechSynthesisUtterance(words);
      phrase.voice = voice;
      phrase.lang = voice.lang;
      phrase.rate = 0.88;
      phrase.onend = () => {
        if (currentSpeech === phrase) currentSpeech = null;
      };
      phrase.onerror = () => {
        if (currentSpeech === phrase) updateVoiceState(true);
      };
      currentSpeech = phrase;
      synth.speak(phrase);
    } catch (error) {
      updateVoiceState(true);
    }
  }

  function cue() {
    if (step === 0 && picked !== player) return picked > player ? shift.left : shift.right;
    return sequence[step];
  }

  function render(tryAgain = false) {
    const [screen, needed, title, words] = cue();
    const done = step === sequence.length - 1;
    for (const id of ['desktop', 'panda', 'town', 'list']) byId(id).hidden = id !== screen;
    apps.forEach((app, i) => {
      app.setAttribute('aria-pressed', String(i === picked));
      app.tabIndex = i === picked ? 0 : -1;
    });
    byId('app-name').textContent = apps[picked].getAttribute('aria-label');
    steps.forEach((item, i) => {
      item.classList.toggle('past', i < step);
      if (i === step) item.setAttribute('aria-current', 'step');
      else item.removeAttribute('aria-current');
    });
    for (const key of keys) {
      key.classList.toggle('want', key.id === needed);
      key.setAttribute('aria-disabled', String(done || (step !== 0 && ['left', 'right'].includes(key.id))));
    }
    byId('restart').classList.toggle('done', done);
    byId('action').textContent = title;
    byId('context').textContent = tryAgain ? '没关系，再试一下。' + words : words;
    say(byId('context').textContent);
  }

  function select(index) {
    const onApp = apps.includes(document.activeElement);
    picked = Math.max(0, Math.min(apps.length - 1, index));
    render();
    if (onApp) apps[picked].focus();
  }

  function press(key) {
    if (step === sequence.length - 1) return;
    if (key === 'left' || key === 'right') {
      if (step === 0) select(picked + (key === 'left' ? -1 : 1));
      return;
    }
    if (step === 0 && picked !== player) return render();
    if (key !== cue()[1]) return render(true);
    step++;
    render();
  }

  function reset() {
    step = 0;
    picked = player;
    render();
  }

  function setIcon(requested) {
    const community = edition.value === 'community';
    const icon = icons.some(b => b.dataset.icon === requested) ? requested : community ? 'sun' : 'wink';
    const label = community ? '看看TV' : '看看电视';
    const selected = icons.find(button => button.dataset.icon === icon);
    const image = selected.querySelector('img').getAttribute('src');
    const suffix = '?edition=' + edition.value + '&icon=' + icon;
    byId('brand').textContent = label;
    byId('logo').src = byId('app-icon').src = byId('favicon').href = image;
    byId('player').setAttribute('aria-label', label);
    byId('home').setAttribute('aria-label', label + '首页');
    byId('home').href = byId('return').href = '../' + suffix;
    byId('cards').href = '../cards/' + suffix;
    icons.forEach(button => button.setAttribute('aria-pressed', String(button === selected)));
    document.title = '遥控器跟练 · ' + label;
    reset();
  }

  apps.forEach((app, i) => app.addEventListener('click', () => select(i)));
  keys.forEach(key => key.addEventListener('click', () => press(key.id)));
  icons.forEach(button => button.addEventListener('click', () => setIcon(button.dataset.icon)));
  edition.addEventListener('change', () => setIcon());
  byId('restart').addEventListener('click', reset);
  byId('speak').addEventListener('click', () => {
    speaking = true;
    updateVoiceState();
    say(cue()[3]);
  });
  byId('quiet').addEventListener('click', () => {
    speaking = false;
    stop();
    updateVoiceState();
    byId('speak').focus();
  });
  if (synth && synth.addEventListener) synth.addEventListener('voiceschanged', () => updateVoiceState());
  document.addEventListener('visibilitychange', () => {
    if (document.hidden) stop();
    else updateVoiceState();
  });
  window.addEventListener('pagehide', stop);

  const keyboard = {
    ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down',
    Enter: 'ok', Select: 'ok', Backspace: 'back', Escape: 'back', BrowserBack: 'back', GoBack: 'back'
  };
  let usingPad = false;
  document.addEventListener('pointerdown', () => { usingPad = false; });
  document.addEventListener('keydown', event => {
    if (event.key === 'Tab') usingPad = false;
    if (event.ctrlKey || event.metaKey || event.altKey || event.isComposing ||
        event.target.closest('header, details, input, textarea, select')) return;
    const key = keyboard[event.key];
    if (!key) return;
    // Leave ordinary link/button keyboard activation and browser navigation intact.
    if (key === 'ok' && !usingPad && event.target.closest('button:not(.app)')) return;
    if (event.key.startsWith('Arrow')) usingPad = true;
    if (key === 'back' && step !== 3) return;
    event.preventDefault();
    if (!event.repeat) press(key);
  });

  setIcon(params.get('icon'));
  updateVoiceState();
})();
