/*
 * Jelly5 look and controls for jellyfin-web inside the Android app (Thor build).
 * Styling is in jelly5.css; this file adds the parts CSS can't do:
 * the ambient backdrop from the focused title, a clock, and the
 * controller shortcuts the app calls (window.Jelly5Thor.*).
 */
(() => {
    if (window.Jelly5Thor) return;

    const root = document.documentElement;
    root.classList.add('jelly5-thor');

    // The app sends controller input as keyboard keys; jellyfin-web's own
    // Gamepad API loop would see the same presses a second time.
    try {
        navigator.getGamepads = () => [];
    } catch (e) { /* read-only in some WebViews */ }

    const isShown = (el) => !!el && el.offsetParent !== null && !el.closest('.hide');
    const firstShown = (selector) => Array.from(document.querySelectorAll(selector)).find(isShown);

    /* ---- Ambient backdrop: the focused card's art, blurred behind the page ---- */
    const ambient = document.createElement('div');
    ambient.id = 'jelly5Ambient';
    const ambientLayers = [document.createElement('div'), document.createElement('div')];
    ambientLayers.forEach((l) => ambient.appendChild(l));
    let ambientFront = 0;
    let ambientUrl = '';

    function setAmbient(url) {
        if (!url || url === ambientUrl) return;
        ambientUrl = url;
        const next = ambientLayers[1 - ambientFront];
        next.style.backgroundImage = `url("${url}")`;
        next.classList.add('on');
        ambientLayers[ambientFront].classList.remove('on');
        ambientFront = 1 - ambientFront;
    }

    function cardImageUrl(card) {
        const img = card.querySelector('.cardImageContainer, .cardImage');
        if (!img) return '';
        const bg = img.style.backgroundImage || getComputedStyle(img).backgroundImage;
        const m = /url\(["']?([^"')]+)["']?\)/.exec(bg || '');
        if (m) return m[1];
        return img.getAttribute('data-src') || img.src || '';
    }

    /* ---- The bottom screen shows the highlighted title's details ---- */
    let reportedId = '';
    function reportItem(id) {
        const b = window.Jelly5Bridge;
        if (!id || id === reportedId || !b || !b.onBrowseItem) return;
        reportedId = id;
        b.onBrowseItem(id);
    }
    function itemIdOf(el) {
        const holder = el.closest && el.closest('.card[data-id], .listItem[data-id], [data-id][data-type]');
        return holder ? holder.getAttribute('data-id') : '';
    }
    // An opened details page counts as highlighted
    function reportRoute() {
        const m = /details\?(?:.*&)?id=([0-9a-fA-F-]{32,36})/.exec(location.hash || '');
        if (m) reportItem(m[1]);
    }
    window.addEventListener('hashchange', reportRoute);
    reportRoute();

    document.addEventListener('focusin', (e) => {
        const card = e.target.closest && e.target.closest('.card');
        if (card) setAmbient(cardImageUrl(card));
        reportItem(itemIdOf(e.target));
    }, true);

    /* ---- Clock in the header, as on the PS5 ---- */
    const clock = document.createElement('div');
    clock.className = 'jelly5Clock';
    const TIME_TEXT = /^\s*\d{1,2}[:.]\d{2}(\s?[AaPp]\.?[Mm]\.?)?\s*$/;
    // jellyfin-web's TV layout can show its own clock; then ours stays out of the header
    function webClockShown(header) {
        return Array.from(header.querySelectorAll('*')).some((el) =>
            el !== clock && !el.children.length && isShown(el) && TIME_TEXT.test(el.textContent || ''));
    }
    function tick() {
        const now = new Date();
        clock.textContent = now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
        const header = firstShown('.skinHeader');
        if (header && webClockShown(header)) {
            clock.remove();
            return;
        }
        const right = firstShown('.skinHeader .headerRight');
        if (right && clock.parentNode !== right) right.insertBefore(clock, right.firstChild);
    }

    function attach() {
        if (!document.body) return;
        if (!ambient.parentNode) document.body.insertBefore(ambient, document.body.firstChild);
        tick();
    }
    attach();
    document.addEventListener('DOMContentLoaded', attach);
    setInterval(tick, 15000);
    // Pages re-render the header; put the clock and backdrop back, at most twice a second
    let pending = false;
    new MutationObserver(() => {
        if (pending) return;
        pending = true;
        setTimeout(() => {
            pending = false;
            attach();
        }, 500);
    }).observe(document.documentElement, { childList: true, subtree: true });

    /* ---- Controller shortcuts ---- */
    function clickAndFocus(el) {
        if (!el) return false;
        el.click();
        el.focus && el.focus();
        return true;
    }

    function step(selector, activeClass, dir) {
        const buttons = Array.from(document.querySelectorAll(selector)).filter(isShown);
        if (!buttons.length) return false;
        let i = buttons.findIndex((b) => b.classList.contains(activeClass));
        if (i < 0) i = buttons.indexOf(document.activeElement);
        const next = buttons[Math.max(0, Math.min(buttons.length - 1, (i < 0 ? 0 : i + dir)))];
        if (!next || (i >= 0 && next === buttons[i])) return false;
        return clickAndFocus(next);
    }

    window.Jelly5Thor = {
        /* L1 / R1: the page's tabs (Home/Favourites, Movies/Suggestions/Genres...) */
        tab(dir) {
            step('.emby-tabs .emby-tab-button', 'emby-tab-button-active', dir);
        },
        /* L2 / R2: the A-Z jump in libraries */
        letter(dir) {
            step('.alphaPicker .alphaPickerButton', 'alphaPickerButton-selected', dir);
        },
        /* X */
        search() {
            if (clickAndFocus(firstShown('.headerSearchButton'))) return;
            location.hash = '#/search';
        },
        /* Y */
        sortFilter() {
            clickAndFocus(firstShown('.btnSort') || firstShown('.btnFilter') || firstShown('.btnSortOrder'));
        },
        /* Options: the focused title's menu, as a long press would */
        contextMenu() {
            const target = document.activeElement;
            if (!target || target === document.body) return;
            target.dispatchEvent(new CustomEvent('command', {
                detail: { command: 'menu', originalEvent: null },
                cancelable: true,
                bubbles: true
            }));
        },

        /* ---- the bottom-screen keyboard types here ---- */
        type(s) {
            const el = document.activeElement;
            if (!isTextField(el)) return;
            if (!document.execCommand('insertText', false, s)) editValue(el, s, 0);
        },
        backspace() {
            const el = document.activeElement;
            if (!isTextField(el)) return;
            if (!document.execCommand('delete', false)) editValue(el, '', 1);
        },
        reopenKeyboard() {
            const el = document.activeElement;
            if (isTextField(el) && bridge) bridge.onTextFocus(fieldInfo(el));
        }
    };

    /* ---- Text boxes: typed on the bottom screen instead of a keyboard over the page ---- */
    const bridge = window.Jelly5Bridge;
    const TEXT_TYPES = ['', 'text', 'search', 'email', 'url', 'tel', 'password', 'number'];

    function isTextField(el) {
        if (!el || el.disabled || el.readOnly) return false;
        if (el.tagName === 'TEXTAREA') return true;
        if (el.tagName !== 'INPUT') return false;
        return TEXT_TYPES.includes((el.getAttribute('type') || '').toLowerCase());
    }

    function labelOf(el) {
        const aria = el.getAttribute('aria-label');
        if (aria) return aria;
        if (el.labels && el.labels.length) return el.labels[0].textContent;
        const container = el.closest('.inputContainer, .selectContainer');
        const label = container && container.querySelector('label');
        return label ? label.textContent : '';
    }

    function fieldInfo(el) {
        const type = (el.getAttribute('type') || 'text').toLowerCase();
        return JSON.stringify({
            type,
            label: labelOf(el),
            placeholder: el.placeholder || '',
            value: el.value || '',
            enter: el.enterKeyHint || (type === 'search' ? 'search' : '')
        });
    }

    // Fallback for boxes execCommand can't edit: change the value and tell the page
    function editValue(el, insert, deleteBefore) {
        let start = el.value.length;
        let end = start;
        try {
            start = el.selectionStart ?? start;
            end = el.selectionEnd ?? end;
        } catch (e) { /* number boxes have no selection */ }
        if (deleteBefore && start === end) start = Math.max(0, start - deleteBefore);
        el.value = el.value.slice(0, start) + insert + el.value.slice(end);
        try {
            el.selectionStart = el.selectionEnd = start + insert.length;
        } catch (e) { /* number boxes */ }
        el.dispatchEvent(new Event('input', { bubbles: true }));
    }

    if (bridge) {
        document.addEventListener('focusin', (e) => {
            const el = e.target;
            if (!isTextField(el)) return;
            // Ask before the WebView decides on the system keyboard
            if (bridge.onTextFocus(fieldInfo(el))) {
                el.setAttribute('inputmode', 'none');
            } else if (el.getAttribute('inputmode') === 'none') {
                el.removeAttribute('inputmode');
            }
        }, true);
        document.addEventListener('focusout', (e) => {
            if (isTextField(e.target)) bridge.onTextBlur();
        }, true);
        document.addEventListener('input', (e) => {
            if (e.target === document.activeElement && isTextField(e.target)) bridge.onTextChanged(e.target.value || '');
        }, true);
        // A tap on the box that already has focus brings the keyboard back
        document.addEventListener('pointerdown', (e) => {
            if (isTextField(e.target) && e.target === document.activeElement) bridge.onTextFocus(fieldInfo(e.target));
        }, true);
    }
})();
