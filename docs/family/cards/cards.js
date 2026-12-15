'use strict';

(() => {
  const edition = document.querySelector('#edition');
  const icon = document.querySelector('#icon');
  const banner = document.querySelector('#banner');
  const [square, selected] = document.querySelectorAll('[data-logo]');
  const product = document.querySelector('#product');
  const practice = document.querySelector('#practice');
  const print = document.querySelector('#print');
  const note = document.querySelector('#ready');
  const description = note.textContent;
  const defaults = { family: 'wink', community: 'sun' };
  const params = new URLSearchParams(location.search);
  const chosenIcon = params.get('icon');

  edition.value = params.get('edition') === 'community' ? 'community' : 'family';
  icon.value = Array.from(icon.options).some(item => item.value === chosenIcon)
    ? chosenIcon : defaults[edition.value];

  function render(updateUrl) {
    const label = edition.options[edition.selectedIndex].text;
    const variant = icon.options[icon.selectedIndex].text;
    const query = '?edition=' + edition.value + '&icon=' + icon.value;
    const logo = '../media/tv-' + icon.value + '.png';

    document.title = label + ' · ' + variant + '遥控器看图卡';
    product.textContent = label;
    square.src = selected.src = logo;
    banner.src = '../media/banner-' + edition.value + '-' + icon.value + '.png';
    square.alt = label + '，' + variant + '方图标';
    banner.alt = label + '，' + variant + '电视横幅';
    selected.alt = '电视桌面中间，亮框选中' + label + '的' + variant + '图标';
    document.getElementById('home').href = '../' + query;
    practice.href = '../practice/' + query;
    note.textContent = description;
    if (updateUrl && (location.protocol === 'https:' || location.protocol === 'http:')) {
      history.replaceState(null, '', query);
    }
  }

  edition.addEventListener('change', () => {
    icon.value = defaults[edition.value];
    render(true);
  });
  icon.addEventListener('change', () => render(true));
  print.addEventListener('click', () => {
    const images = Array.from(document.querySelectorAll('.paper img'));
    if (images.some(image => !image.complete)) {
      note.textContent = '图片正在加载，请稍等片刻再点打印。';
    } else if (images.some(image => !image.naturalWidth)) {
      note.textContent = '有图片没有载入，请刷新页面后再打印。';
    } else {
      note.textContent = description;
      window.print();
    }
  });
  render(false);
  document.querySelector('.choices').hidden = false;
})();
