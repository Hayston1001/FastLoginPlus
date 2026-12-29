// FastLoginPlus — i18n Module

// Storage getters themselves can throw, even before getItem runs.
function readLocal(key) {
    try {
        return localStorage.getItem(key);
    } catch {
        return null;
    }
}

function writeLocal(key, value) {
    try {
        if (value === null) localStorage.removeItem(key);
        else localStorage.setItem(key, value);
        return true;
    } catch {
        return false;
    }
}

function clearLegacySession() {
    try {
        sessionStorage.removeItem('flp-' + 'demo');
        sessionStorage.removeItem('flp-token');
    } catch {
        // Session storage is optional; no current credentials live here.
    }
}

function validLanguage(code) {
    return typeof code === 'string' && /^[a-zA-Z0-9_-]+$/.test(code);
}

const languageNames = new Map([
    ['en', 'English'], ['zh', '简体中文'], ['zh_TW', '繁體中文'], ['ja', '日本語'],
    ['ko', '한국어'], ['es', 'Español'], ['pt_BR', 'Português (BR)'],
    ['ru', 'Русский'], ['de', 'Deutsch'], ['fr', 'Français']
]);

function languageTag(code) {
    if (code === 'zh') return 'zh-CN';
    try {
        return Intl.getCanonicalLocales(code.replaceAll('_', '-'))[0];
    } catch {
        return 'und';
    }
}

function languageLabel(code) {
    if (languageNames.has(code)) return languageNames.get(code);
    const tag = languageTag(code);
    if (tag === 'und' || !Intl.DisplayNames) return code;
    const names = new Intl.DisplayNames([tag], {type: 'language', fallback: 'none'});
    return names.of(tag) || code;
}

async function readLanguage(response) {
    const pack = await response.json();
    if (!pack || typeof pack !== 'object' || Array.isArray(pack)) {
        throw new SyntaxError('Invalid language pack');
    }
    return pack;
}

const I18n = {
    _lang: {},
    _fallback: {},
    _currentLang: 'en',

    /**
     * Initialize i18n. Called on page load.
     * 1. Read saved preference from localStorage
     * 2. Fetch language JSON from server
     * 3. Fill all data-i18n elements
     */
    async init() {
        // Determine language: browser preference > server default (web.lang) > 'en'
        let saved = readLocal('flp-lang');
        let defaultLang = 'en';
        let available;
        try {
            const meta = await fetch('/api/lang');
            if (meta.ok) {
                const data = await meta.json();
                if (validLanguage(data.default)) defaultLang = data.default;
                if (Array.isArray(data.available)) available = new Set(data.available.filter(validLanguage));
            }
        } catch (e) {
            console.warn('Failed to load language metadata', e);
        }
        if (saved !== null && (!validLanguage(saved) || (available && !available.has(saved)))) {
            writeLocal('flp-lang', null);
            saved = null;
        }

        try {
            const resp = await fetch('/api/lang/en');
            if (resp.ok) this._fallback = await readLanguage(resp);
        } catch (e) {
            console.warn('Failed to load fallback language', e);
        }

        this._currentLang = 'en';
        this._lang = this._fallback;
        for (const code of new Set([saved, defaultLang, 'en'])) {
            if (!code) continue;
            if (code === 'en') break;
            try {
                const resp = await fetch(`/api/lang/${code}`);
                if (resp.ok) {
                    this._lang = await readLanguage(resp);
                    this._currentLang = code;
                    break;
                }
                if (resp.status === 404 || resp.status === 400) {
                    if (code === saved) writeLocal('flp-lang', null);
                    available?.delete(code);
                }
            } catch (e) {
                if (e instanceof SyntaxError) {
                    if (code === saved) writeLocal('flp-lang', null);
                    available?.delete(code);
                }
            }
        }

        const select = document.getElementById('lang-select');
        if (select) {
            const codes = available || new Set(languageNames.keys());
            codes.add('en').add(this._currentLang);
            const labels = new Set();
            select.replaceChildren(...Array.from(codes, code => {
                const label = languageLabel(code);
                const option = new Option(labels.has(label) ? `${label} (${code})` : label, code);
                labels.add(label);
                option.lang = languageTag(code);
                return option;
            }));
            select.value = this._currentLang;
        }
        this.applyToDom();
    },

    /**
     * Translate a key. Supports {placeholder} substitution.
     * @param {string} key - translation key
     * @param {Object} [params] - placeholder values, e.g. {name: 'Steve'}
     * @returns {string}
     */
    t(key, params) {
        let text = this._lang[key];
        if (!text || typeof text !== 'string') text = this._fallback[key];
        if (!text || typeof text !== 'string') text = key;
        if (params) {
            Object.keys(params).forEach(k => {
                    // Function replacer - a plain string replacement would
                    // interpret $& / $' in the values
                    text = text.replace(new RegExp(`\\{${k}\\}`, 'g'),
                        () => String(params[k]));
            });
        }
        return text;
    },

    /**
     * Apply translations to all elements with data-i18n attribute.
     * Supports data-i18n="key" (textContent) and data-i18n-placeholder="key" (placeholder).
     */
    applyToDom() {
        document.documentElement.lang = languageTag(this._currentLang);
        document.querySelectorAll('[data-i18n]').forEach(el => {
            const key = el.getAttribute('data-i18n');
            el.textContent = this.t(key);
        });
        document.querySelectorAll('[data-i18n-placeholder]').forEach(el => {
            const key = el.getAttribute('data-i18n-placeholder');
            el.placeholder = this.t(key);
        });
        // Translated aria-labels
        document.querySelectorAll('[data-i18n-aria]').forEach(el => {
            const key = el.getAttribute('data-i18n-aria');
            el.setAttribute('aria-label', this.t(key));
        });
        // Translated tooltips (native title attribute)
        document.querySelectorAll('[data-i18n-title]').forEach(el => {
            const key = el.getAttribute('data-i18n-title');
            el.title = this.t(key);
        });
        // Enhanced selects keep their own copy of the selected label
        if (window.CustomSelect && typeof window.CustomSelect.refreshAll === 'function') {
            window.CustomSelect.refreshAll();
        }
    },

    /**
     * Switch language, save preference, reload page.
     */
    async switchLang(lang) {
        if (validLanguage(lang) && writeLocal('flp-lang', lang)) {
            location.reload();
            return;
        }
        const select = document.getElementById('lang-select');
        if (select) select.value = this._currentLang;
        if (window.CustomSelect) window.CustomSelect.refreshAll();
    },

    /**
     * Get the current language code.
     */
    getLang() {
        return this._currentLang;
    }
};
