'use strict';

(function () {
  function byId(id) { return document.getElementById(id); }

  var edition = byId('edition');
  var icon = byId('icon');
  var banner = byId('banner');
  var images = document.querySelectorAll('[data-logo]');
  var square = images[0];
  var selected = images[1];
  var product = byId('product');
  var practice = byId('practice');
  var print = byId('print');
  var note = byId('ready');
  var defaults = { family: 'wink', community: 'sun' };
  var description = note.textContent;
  var inWeChat = typeof navigator !== 'undefined' && /MicroMessenger/i.test(navigator.userAgent);

  // These two parameters only accept the short ASCII names listed in the controls.
  function queryValue(name) {
    var match = new RegExp('(?:^|&)' + name + '=([a-z]+)(?:&|$)').exec(location.search.slice(1));
    return match ? match[1] : '';
  }

  function render(updateUrl) {
    var label = edition.options[edition.selectedIndex].text;
    var variant = icon.options[icon.selectedIndex].text;
    var query = '?edition=' + edition.value + '&icon=' + icon.value;
    var logo = '../media/tv-' + icon.value + '.png';

    document.title = label + ' · ' + variant + '遥控器看图卡';
    product.textContent = label;
    square.src = selected.src = logo;
    banner.src = '../media/banner-' + edition.value + '-' + icon.value + '.png';
    square.alt = label + '，' + variant + '方图标';
    banner.alt = label + '，' + variant + '电视横幅';
    selected.alt = '电视桌面中间，亮框选中' + label + '的' + variant + '图标';
    byId('home').href = '../' + query;
    practice.href = '../practice/' + query;
    note.textContent = description;
    if (updateUrl && (location.protocol === 'https:' || location.protocol === 'http:')) {
      // Some embedded browsers do not permit history changes.
      try { history.replaceState(null, '', query); } catch (error) { /* Keep the current selection. */ }
    }
  }

  if (inWeChat || typeof window.print !== 'function') {
    description = inWeChat
      ? '微信里可直接看图。打印或保存 PDF 时，请点右上角菜单，在浏览器中打开。'
      : '这里可以看图。要打印或保存 PDF，请用系统浏览器或电脑打开本页。';
  }
  edition.value = queryValue('edition') === 'community' ? 'community' : 'family';
  icon.value = queryValue('icon');
  if (!icon.value) icon.value = defaults[edition.value];
  edition.addEventListener('change', function () {
    icon.value = defaults[edition.value];
    render(true);
  });
  icon.addEventListener('change', function () { render(true); });
  print.addEventListener('click', function () {
    var photos = document.querySelectorAll('.paper img');
    for (var i = 0; i < photos.length; i++) {
      if (!photos[i].complete) {
        note.textContent = '图片正在加载，请稍等片刻再点打印。';
        return;
      }
      if (!photos[i].naturalWidth) {
        note.textContent = '有图片没有载入，请刷新页面后再打印。';
        return;
      }
    }
    note.textContent = description;
    if (typeof window.print !== 'function') return;
    try { window.print(); } catch (error) {
      note.textContent = '请在系统浏览器或电脑上打开此页，再打印或保存 PDF。';
    }
  });
  if (typeof window.print !== 'function' || inWeChat) print.hidden = true;
  render(false);
  document.querySelector('.choices').hidden = false;

  // Only the small-screen stylesheet collapses the list. Printing always includes every step.
  var list = byId('instructions');
  var steps = list.children;
  var page = 0;
  var expanded = false;
  var previous = byId('prev');
  var next = byId('next-step');
  var more = byId('continue');
  var expand = byId('expand');
  var controls = byId('paging');

  function show(index, reposition) {
    page = Math.max(0, Math.min(index, steps.length - 1));
    for (var n = 0; n < steps.length; n++) {
      steps[n].classList.toggle('current', n === page);
    }
    list.classList.toggle('single', !expanded);
    byId('progress').textContent = expanded ? '全部步骤' : (page + 1) + ' / ' + steps.length;
    previous.disabled = expanded || page === 0;
    next.disabled = expanded || page === steps.length - 1;
    more.textContent = page === steps.length - 1 ? '回到第一步' : '下一步 · ' + steps[page + 1].querySelector('h3').textContent;
    more.hidden = expanded;
    expand.textContent = expanded ? '分步查看' : '全部展开';
    expand.setAttribute('aria-expanded', String(expanded));
    if (reposition) controls.scrollIntoView(true);
  }

  previous.addEventListener('click', function () { show(page - 1, true); });
  next.addEventListener('click', function () { show(page + 1, true); });
  more.addEventListener('click', function () { show((page + 1) % steps.length, true); });
  expand.addEventListener('click', function () {
    expanded = !expanded;
    show(page, true);
  });
  show(0, false);
  controls.hidden = false;
  byId('more').hidden = false;
})();
