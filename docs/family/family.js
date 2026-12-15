'use strict';
(function () {
  // 老电视内置浏览器缺少 URLSearchParams 时，仍能用默认图标练习。
  if (typeof URLSearchParams === 'function') {
    var params = new URLSearchParams(location.search);
    var edition = params.get('edition') === 'community' ? 'community' : 'family';
    var chosen = params.get('icon');
    var icon = ['wink','sun','retro','night','mint'].indexOf(chosen) >= 0
      ? chosen : (edition === 'community' ? 'sun' : 'wink');
    if (edition !== 'family' || icon !== 'wink') {
      var links = document.querySelectorAll('a[href="practice/"], a[href="cards/"]');
      for (var i = 0; i < links.length; i++) {
        links[i].search = '?edition=' + edition + '&icon=' + icon;
      }
    }
  }

  var screen = document.querySelector('#screen');
  var buttons = document.querySelectorAll('#keys button');
  var hint = document.querySelector('#key-hint');
  var error = document.querySelector('#demo-error');
  var nature = true;
  var requestedNature = nature;
  var pending = 0;

  function describe(button) {
    var title = button.querySelector('strong').textContent;
    var help = button.querySelector('.key-detail span').textContent;
    hint.textContent = '';
    var heading = document.createElement('strong');
    heading.textContent = title;
    hint.appendChild(heading);
    hint.appendChild(document.createTextNode(help));
    for (var i = 0; i < buttons.length; i++) {
      buttons[i].setAttribute('aria-pressed', String(buttons[i] === button));
    }
  }

  function show() {
    var action = this.getAttribute('data-art');
    var id = ++pending;
    // 快速换台后马上按确认，列表应指向刚选择的台。
    if (action === 'panda') requestedNature = !requestedNature;
    var nextNature = requestedNature;
    var list = action === 'large';
    var image = action === 'digits' ? 'digits'
      : list ? (nextNature ? 'large' : 'list') : (nextNature ? 'panda' : 'town');
    var channel = nextNature ? '自然观察' : '江南漫游';
    var preview = new Image();

    describe(this);
    error.hidden = true;
    screen.setAttribute('aria-busy', 'true');
    preview.onload = function () {
      if (id !== pending) return;
      nature = nextNature;
      screen.src = preview.src;
      screen.alt = action === 'digits' ? '数字选台示意，输入第 12 台'
        : list ? '频道列表，已选中' + channel : '全屏播放' + channel;
      screen.removeAttribute('aria-busy');
    };
    preview.onerror = function () {
      if (id !== pending) return;
      requestedNature = nature;
      screen.removeAttribute('aria-busy');
      error.hidden = false;
    };
    preview.src = 'media/' + image + '.webp';
  }

  for (var j = 0; j < buttons.length; j++) {
    buttons[j].setAttribute('aria-label', buttons[j].querySelector('strong').textContent);
    buttons[j].addEventListener('click', show);
  }
  describe(buttons[0]);
  document.querySelector('.learn').classList.add('interactive');
})();
