'use strict';
(() => {
  // The chosen artwork belongs to this visit. Do not save a device preference.
  const params = new URLSearchParams(location.search);
  const edition = params.get('edition') === 'community' ? 'community' : 'family';
  const chosen = params.get('icon');
  const icon = ['wink','sun','retro','night','mint'].includes(chosen)
    ? chosen : (edition === 'community' ? 'sun' : 'wink');
  if (edition !== 'family' || icon !== 'wink') {
    for (const link of document.querySelectorAll('a[href="practice/"], a[href="cards/"]')) {
      link.search = '?edition=' + edition + '&icon=' + icon;
    }
  }

  const screen = document.querySelector('#screen');
  const buttons = Array.from(document.querySelectorAll('#keys button'));
  let nature = true;
  let pending = 0;
  function show(button) {
    const action = button.dataset.art;
    const id = ++pending;
    if (action === 'panda') nature = !nature;
    const list = action === 'large';
    const image = action === 'digits' ? 'digits'
      : list ? (nature ? 'large' : 'list') : (nature ? 'panda' : 'town');
    const channel = nature ? '自然观察' : '江南漫游';
    const preview = new Image();
    preview.onload = () => {
      if (id !== pending) return;
      screen.src = preview.src;
      screen.alt = action === 'digits' ? '数字选台示意，输入第 12 台'
        : list ? '频道列表，已选中' + channel : '全屏播放' + channel;
      buttons.forEach(item => item.setAttribute('aria-pressed', String(item === button)));
    };
    preview.src = 'media/' + image + '.webp';
  }
  buttons.forEach(button => button.addEventListener('click', () => show(button)));
})();
