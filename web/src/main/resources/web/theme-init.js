// FastLoginPlus — early theme resolution.
//
// Runs from <head>, before the body paints, so a saved or system theme never
// flashes the default dark one. It has to be a separate same-origin file: the
// panel CSP allows `script-src 'self'` only, so an inline snippet is not an
// option. theme.js reads the result back instead of resolving it twice.

(function () {
    var stored = null;
    try {
        stored = localStorage.getItem('flp-theme');
    } catch (error) {
        // Storage can be blocked (private mode, strict settings): fall back to
        // the system preference instead of failing the page.
        stored = null;
    }

    var theme;
    if (stored === 'light' || stored === 'dark') {
        theme = stored;
    } else if (window.matchMedia
            && window.matchMedia('(prefers-color-scheme: light)').matches) {
        theme = 'light';
    } else {
        theme = 'dark';
    }

    document.documentElement.setAttribute('data-theme', theme);
})();
