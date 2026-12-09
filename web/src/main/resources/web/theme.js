// FastLoginPlus — Theme Module
// Handles dark/light theme switching with localStorage persistence

const Theme = {
    _currentTheme: 'dark',
    // True once the visitor picked a theme themselves; until then the panel
    // keeps following the system preference.
    _explicit: false,

    /**
     * Initialize the theme. theme-init.js already resolved and applied it
     * before the first paint, so this only reads the result back, wires the
     * toggle and keeps following the system while no choice was saved.
     */
    init() {
        const applied = document.documentElement.getAttribute('data-theme');
        this._currentTheme = applied === 'light' ? 'light' : 'dark';

        let saved = null;
        try {
            saved = localStorage.getItem('flp-theme');
        } catch (error) {
            saved = null;
        }
        this._explicit = saved === 'light' || saved === 'dark';

        this._apply();
        this._setupToggle();
        this._followSystem();
        // Enable theme-change transitions only after the first paint — applying
        // them earlier makes the initial render fade in (flash)
        requestAnimationFrame(() => {
            requestAnimationFrame(() => document.documentElement.classList.add('theme-anim'));
        });
    },

    /**
     * Apply theme to document.
     */
    _apply() {
        document.documentElement.setAttribute('data-theme', this._currentTheme);
    },

    /**
     * Set up theme toggle button listener.
     */
    _setupToggle() {
        const toggleBtn = document.getElementById('theme-toggle');
        if (toggleBtn) {
            toggleBtn.addEventListener('click', () => this.toggle());
        }
    },

    /**
     * Follow system changes while the visitor has not chosen a theme.
     */
    _followSystem() {
        if (!window.matchMedia) {
            return;
        }
        const media = window.matchMedia('(prefers-color-scheme: dark)');
        const onChange = (event) => {
            if (this._explicit) {
                return;
            }
            this._currentTheme = event.matches ? 'dark' : 'light';
            this._apply();
        };
        if (media.addEventListener) {
            media.addEventListener('change', onChange);
        } else if (media.addListener) {
            media.addListener(onChange);
        }
    },

    /**
     * Toggle between dark and light themes.
     */
    toggle() {
        this._currentTheme = this._currentTheme === 'dark' ? 'light' : 'dark';
        this._explicit = true;
        try {
            localStorage.setItem('flp-theme', this._currentTheme);
        } catch (error) {
            // The choice still applies to this page; only persistence is lost.
        }
        this._apply();
    },

    /**
     * Get current theme.
     */
    getTheme() {
        return this._currentTheme;
    }
};

// Initialize theme immediately
Theme.init();
