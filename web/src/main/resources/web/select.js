// FastLoginPlus — enhanced single-select controls.
//
// The native <select> stays the source of truth: this only adds a styled
// trigger and an animated menu around it, so existing values, change handlers
// and form semantics keep working. Styling and motion follow the panel design
// reference (trigger + chevron, spring menu, checkmark on the chosen option).

const CustomSelect = (function () {
    const menu = document.createElement('div');
    menu.id = 'custom-select-menu';
    menu.className = 'custom-select-menu';
    menu.setAttribute('role', 'listbox');
    menu.setAttribute('aria-hidden', 'true');
    document.body.appendChild(menu);

    // The control whose menu is open: {select, trigger, value, wrap}
    let active = null;
    let activeIndex = -1;
    let activeItem = null;
    // Every enhanced control, so labels can be re-read after a language switch.
    const states = [];

    function available(option) {
        return !!option && !option.disabled && !option.hidden;
    }

    function labelFor(select) {
        const labels = Array.from(select.labels || [])
            .map(label => label.textContent.trim())
            .filter(Boolean);
        return labels.join(' ') || select.getAttribute('aria-label') || '';
    }

    // Size the trigger to its widest option, like a native select: the control
    // never sits wider than its content and never resizes when the picked value
    // changes. Re-run whenever the labels change (language switch).
    function fitTrigger(state) {
        // A single long custom locale must not stretch the whole header.
        if (state.select.id === 'lang-select') return;
        const trigger = state.trigger;
        const value = state.value;
        const probe = document.createElement('span');
        probe.className = 'custom-select-value';
        probe.style.position = 'absolute';
        probe.style.visibility = 'hidden';
        probe.style.whiteSpace = 'nowrap';
        trigger.appendChild(probe);
        let widest = 0;
        Array.from(state.select.options).forEach(option => {
            probe.textContent = option.label;
            widest = Math.max(widest, probe.getBoundingClientRect().width);
        });
        probe.remove();
        // Measure the non-text chrome with the old min-width out of the way:
        // counting it would make the control grow on every re-fit.
        trigger.style.minWidth = '';
        const chrome = trigger.getBoundingClientRect().width - value.getBoundingClientRect().width;
        trigger.style.minWidth = widest > 0
            ? `${Math.ceil(widest + Math.max(chrome, 0))}px`
            : '';
    }

    function sync(state) {
        const selected = state.select.selectedOptions[0];
        const text = selected ? selected.label : '';
        state.value.textContent = text;
        state.trigger.title = selected && selected.title ? selected.title : text;
        state.trigger.disabled = state.select.disabled;
        state.trigger.setAttribute('aria-label', `${labelFor(state.select)}: ${text}`);
        if (state.select.hasAttribute('aria-invalid')) {
            state.trigger.setAttribute('aria-invalid', state.select.getAttribute('aria-invalid'));
        } else {
            state.trigger.removeAttribute('aria-invalid');
        }
        fitTrigger(state);
    }

    // The menu is fixed to the viewport: it opens below the trigger and flips
    // above it when the space underneath is not enough.
    function positionMenu() {
        if (!active) return false;
        const rect = active.trigger.getBoundingClientRect();
        if (!rect.width || !rect.height || rect.bottom <= 0 || rect.top >= window.innerHeight) {
            return false;
        }
        const margin = 8;
        const gap = 6;
        const below = Math.max(0, window.innerHeight - rect.bottom - margin - gap);
        const above = Math.max(0, rect.top - margin - gap);
        const up = below < Math.min(220, menu.scrollHeight) && above > below;
        const space = up ? above : below;
        const minWidth = active.select.id === 'lang-select' ? 180 : 120;
        const width = Math.min(Math.max(rect.width, minWidth), window.innerWidth - margin * 2);
        menu.style.width = `${Math.max(0, width)}px`;
        menu.style.left = `${Math.max(margin, Math.min(rect.left, window.innerWidth - margin - width))}px`;
        menu.style.maxHeight = `${Math.max(0, Math.min(260, space))}px`;
        menu.classList.toggle('opens-up', up);
        if (up) {
            menu.style.top = 'auto';
            menu.style.bottom = `${window.innerHeight - rect.top + gap}px`;
        } else {
            menu.style.bottom = 'auto';
            menu.style.top = `${rect.bottom + gap}px`;
        }
        return true;
    }

    function setActiveOption(index, scroll) {
        const item = menu.querySelector(`[data-index="${index}"]`);
        if (!item || item.getAttribute('aria-disabled') === 'true') {
            return;
        }
        activeIndex = index;
        Array.from(menu.querySelectorAll('.custom-select-option'))
            .forEach(option => option.classList.toggle('is-active', option === item));
        activeItem = item;
        if (active) {
            active.trigger.setAttribute('aria-activedescendant', item.id);
        }
        if (scroll) {
            const top = item.offsetTop;
            const bottom = top + item.offsetHeight;
            if (top < menu.scrollTop) {
                menu.scrollTop = top;
            } else if (bottom > menu.scrollTop + menu.clientHeight) {
                menu.scrollTop = bottom - menu.clientHeight;
            }
        }
    }

    function renderOptions() {
        menu.replaceChildren();
        const options = Array.from(active.select.options);
        options.forEach((option, index) => {
            if (option.hidden) return;
            const item = document.createElement('div');
            item.id = `custom-select-option-${index}`;
            item.className = 'custom-select-option';
            item.dataset.index = String(index);
            item.setAttribute('role', 'option');
            item.setAttribute('aria-selected', String(index === active.select.selectedIndex));
            if (!available(option)) item.setAttribute('aria-disabled', 'true');
            item.title = option.title || option.label;
            const text = document.createElement('span');
            text.textContent = option.label;
            if (option.lang) text.lang = option.lang;
            item.appendChild(text);
            item.addEventListener('pointermove', event => {
                if (event.pointerType === 'mouse') {
                    setActiveOption(index, false);
                }
            });
            item.addEventListener('click', () => choose(index));
            menu.appendChild(item);
        });

        const first = options.findIndex(available);
        const desired = available(options[activeIndex]) ? activeIndex
            : available(options[active.select.selectedIndex]) ? active.select.selectedIndex
                : first;
        if (desired >= 0) {
            setActiveOption(desired, false);
        } else {
            active.trigger.removeAttribute('aria-activedescendant');
        }
        positionMenu();
    }

    function choose(index) {
        const state = active;
        const option = state && state.select.options[index];
        if (!option || !available(option)) return;
        state.select.selectedIndex = index;
        sync(state);
        // Let the owner's change handler run, exactly as a native pick would.
        state.select.dispatchEvent(new Event('change', {bubbles: true}));
        close();
        state.trigger.focus({preventScroll: true });
    }

    // Adds the open state on the next style pass. A forced reflow is enough and
    // it keeps working in tabs that are not being painted (a rAF chain would
    // stall there and leave the menu closed).
    function revealMenu(element) {
        void element.offsetHeight;
        element.classList.add('is-open');
    }

    function open(state) {
        if (active && active !== state) close();
        active = state;
        activeIndex = state.select.selectedIndex;
        state.trigger.setAttribute('aria-expanded', 'true');
        menu.setAttribute('aria-hidden', 'false');
        renderOptions();
        if (!positionMenu()) {
            close();
            return;
        }
        revealMenu(menu);
    }

    function close() {
        if (!active) return;
        active.trigger.setAttribute('aria-expanded', 'false');
        active.trigger.removeAttribute('aria-activedescendant');
        menu.classList.remove('is-open');
        menu.setAttribute('aria-hidden', 'true');
        active = null;
        activeItem = null;
        activeIndex = -1;
    }

    function move(step) {
        const options = Array.from(active.select.options);
        const usable = options.map((option, index) => (available(option) ? index : -1))
            .filter(index => index >= 0);
        if (usable.length === 0) return;
        const current = usable.indexOf(activeIndex);
        const next = usable[((current < 0 ? 0 : current + step) + usable.length) % usable.length];
        setActiveOption(next, true);
    }

    function enhance(select) {
        if (!select || select.dataset.customSelect === 'on') return;
        const hadFocus = document.activeElement === select;
        select.dataset.customSelect = 'on';

        const wrap = document.createElement('div');
        wrap.className = 'custom-select';
        select.parentNode.insertBefore(wrap, select);
        wrap.appendChild(select);

        const trigger = document.createElement('button');
        trigger.type = 'button';
        trigger.className = 'custom-select-trigger';
        trigger.setAttribute('role', 'combobox');
        trigger.setAttribute('aria-haspopup', 'listbox');
        trigger.setAttribute('aria-expanded', 'false');
        trigger.setAttribute('aria-controls', menu.id);
        trigger.innerHTML = '<span class="custom-select-value"></span><span class="custom-select-arrow" aria-hidden="true"></span>';
        wrap.appendChild(trigger);

        const state = {
            select,
            trigger,
            value: trigger.querySelector('.custom-select-value'),
            wrap
        };
        states.push(state);
        sync(state);
        select.addEventListener('change', () => sync(state));

        trigger.addEventListener('click', () => {
            if (active === state) {
                close();
            } else {
                open(state);
            }
        });

        // Opening keys stay here, the rest of the keyboard work happens in the
        // shared handler below: an Enter/Space that both toggled and picked
        // would cancel itself out (the toggle runs first and clears `active`).
        trigger.addEventListener('keydown', event => {
            const isNav = event.key === 'ArrowDown' || event.key === 'ArrowUp';
            const isPick = event.key === 'Enter' || event.key === ' ';
            if (event.key === 'Escape') {
                close();
                return;
            }
            if (!isNav && !isPick) {
                return;
            }
            // Cancel the button's own activation: a keyboard "click" would
            // reopen the menu right after the shared handler picks an option.
            event.preventDefault();
            if (active === state) {
                return;
            }
            // Keep this key to ourselves so the shared handler does not act on
            // the same event that just opened the menu.
            event.stopPropagation();
            open(state);
            if (active && isNav) {
                setActiveOption(state.select.selectedIndex, true);
            }
        });

        // Preserve form submission, with only the combobox exposed to keyboard and AT.
        select.hidden = true;
        select.classList.add('custom-select-native');
        if (hadFocus) trigger.focus({preventScroll: true});
        return state;
    }

    // Shared menu interaction: keyboard navigation while open, closing on
    // outside interaction and on scroll/resize (the menu is viewport-fixed).
    document.addEventListener('keydown', event => {
        if (!active) return;
        switch (event.key) {
            case 'ArrowDown':
                event.preventDefault();
                move(1);
                break;
            case 'ArrowUp':
                event.preventDefault();
                move(-1);
                break;
            case 'Home':
            case 'End': {
                event.preventDefault();
                const options = Array.from(active.select.options);
                const target = event.key === 'Home'
                    ? options.findIndex(available)
                    : options.map((option, index) => (available(option) ? index : -1)).filter(index => index >= 0).pop();
                if (target >= 0) setActiveOption(target, true);
                break;
            }
            case 'Enter':
            case ' ':
                event.preventDefault();
                if (activeIndex >= 0) choose(activeIndex);
                break;
            case 'Escape': {
                event.preventDefault();
                const trigger = active.trigger;
                close();
                trigger.focus({preventScroll: true});
                break;
            }
            case 'Tab':
                close();
                break;
            default:
                break;
        }
    });

    document.addEventListener('pointerdown', event => {
        if (!active) return;
        if (menu.contains(event.target) || active.trigger.contains(event.target)) return;
        close();
    });

    window.addEventListener('resize', () => {
        if (active && !positionMenu()) close();
    });
    window.addEventListener('scroll', () => {
        if (active && !positionMenu()) close();
    }, true);

    // Re-read the option labels and the trigger text after a language switch.
    function refreshAll() {
        states.forEach(sync);
        if (active) {
            renderOptions();
        }
    }

    return {enhance, close, refreshAll};
})();

// Reached from i18n.js, which reloads the option texts after a language switch.
window.CustomSelect = CustomSelect;

function initCustomSelects() {
    document.querySelectorAll('select').forEach(select => CustomSelect.enhance(select));
}

if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', initCustomSelects);
} else {
    initCustomSelects();
}
