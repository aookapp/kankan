'use strict';

const picker = document.querySelector('.switch');
const choices = picker.querySelectorAll('button');

function chooseGuide(active) {
  choices.forEach((choice) => {
    const selected = active === choice;
    choice.setAttribute('aria-pressed', String(selected));
    document.getElementById(choice.getAttribute('aria-controls')).hidden = !selected;
  });
}

choices.forEach((choice) => {
  choice.addEventListener('click', () => chooseGuide(choice));
});
// Decide once. Rotating the device must not discard an explicit choice.
const tv = /Android TV|GoogleTV|Smart-TV|SmartTV|HbbTV|AFT\w+/i.test(navigator.userAgent);
const phone = !tv && (/iPhone|iPod|Android.+Mobile|Windows Phone/i.test(navigator.userAgent) ||
  (typeof window !== 'undefined' && typeof window.matchMedia === 'function' &&
    window.matchMedia('(max-width: 38rem), (max-width: 56rem) and (max-height: 32rem) and (orientation: landscape)').matches));
if (phone) {
  document.documentElement.classList.add('handheld');
  const guide = document.getElementById('guide');
  const features = document.getElementById('features');
  if (guide && features && guide.parentNode === features.parentNode) {
    features.parentNode.insertBefore(guide, features);
  }
}
chooseGuide(choices[phone ? 1 : 0]);
picker.hidden = false;

if (/iPhone|iPad|iPod/i.test(navigator.userAgent)) {
  document.getElementById('apple').hidden = false;
}

const opener = document.getElementById('open-qr');
const popup = document.getElementById('qr');
if (opener && popup && typeof popup.showModal === 'function') {
  opener.setAttribute('aria-haspopup', 'dialog');
  opener.addEventListener('click', (event) => {
    if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    popup.showModal();
  });
  document.getElementById('dismiss').addEventListener('click', () => popup.close());
  popup.addEventListener('click', (event) => {
    if (event.target !== popup) return;
    const rect = popup.getBoundingClientRect();
    if (event.clientX < rect.left || event.clientX > rect.right ||
        event.clientY < rect.top || event.clientY > rect.bottom) popup.close();
  });
  popup.addEventListener('close', () => opener.focus());
}

if (/MicroMessenger/i.test(navigator.userAgent)) {
  document.getElementById('wechat').hidden = false;
}
