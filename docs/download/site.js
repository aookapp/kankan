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
chooseGuide(choices[0]);
picker.hidden = false;

const opener = document.getElementById('open-qr');
const popup = document.getElementById('qr');
if (typeof popup.showModal === 'function') {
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
