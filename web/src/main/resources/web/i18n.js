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
    return typeof code === 'string' && /^[a-zA-Z_-]+$/.test(code);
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
    _supportedLangs: ['en', 'zh'],  // 内置语言
    // BCP 47 tags for the document language, so screen readers and the
    // browser's own line breaking treat the page as the language it shows.
    _langTags: {en: 'en', zh: 'zh-CN'},

    /**
     * Initialize i18n. Called on page load.
     * 1. Read saved preference from localStorage
     * 2. Fetch language JSON from server
     * 3. Fill all data-i18n elements
     */
    async init() {
        // Determine language: browser preference > server default (web.lang) > 'en'
        const saved = readLocal('flp-lang');
        this._currentLang = 'en';
        if (validLanguage(saved)) {
            this._currentLang = saved;
        } else {
            if (saved !== null) writeLocal('flp-lang', null);
            // No browser preference: ask the server for the configured default
            // (`web.lang` in config.yml, exposed on GET /api/lang)
            try {
                const meta = await fetch('/api/lang');
                if (meta.ok) {
                    const data = await meta.json();
                    if (data && validLanguage(data.default)) {
                        this._currentLang = data.default;
                    }
                }
            } catch (e) {
                // Offline / mock preview without the endpoint — keep 'en'
                console.warn('Failed to load default language metadata', e);
            }
        }

        try {
            const resp = await fetch('/api/lang/en');
            if (resp.ok) this._fallback = await readLanguage(resp);
        } catch (e) {
            console.warn('Failed to load fallback language', e);
        }

        // Load current language
        if (this._currentLang !== 'en') {
            try {
                const resp = await fetch(`/api/lang/${this._currentLang}`);
                if (resp.ok) {
                    this._lang = await readLanguage(resp);
                } else {
                    if (saved && (resp.status === 404 || resp.status === 400)) {
                        writeLocal('flp-lang', null);
                    }
                    this._lang = this._fallback;
                    this._currentLang = 'en';
                }
            } catch (e) {
                if (saved && e instanceof SyntaxError) writeLocal('flp-lang', null);
                this._lang = this._fallback;
                this._currentLang = 'en';
            }
        } else {
            this._lang = this._fallback;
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
        document.documentElement.lang = this._langTags[this._currentLang] || this._currentLang;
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
