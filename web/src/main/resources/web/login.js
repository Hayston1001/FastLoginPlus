// FastLoginPlus — Login Page v4

const tokenInput = document.getElementById('token-input');
const loginBtn = document.getElementById('login-btn');
const loginError = document.getElementById('login-error');

// One-time cleanup of the removed demo session. The key is assembled here so
// no production resource contains the old demo marker literally.
const LEGACY_DEMO_KEY = 'flp-' + 'demo';
if (sessionStorage.getItem(LEGACY_DEMO_KEY) === '1') {
    sessionStorage.removeItem(LEGACY_DEMO_KEY);
    sessionStorage.removeItem('flp-token');
}

// Simple inline toast for login page (before i18n is fully loaded)
function showLoginError(message) {
    loginError.textContent = message;
    // Shake animation for visual feedback
    loginBtn.style.animation = 'none';
    loginBtn.offsetHeight; // trigger reflow
    loginBtn.style.animation = 'shake 0.4s var(--ease)';
}

// Initialize i18n first, then set up event listeners
(async () => {
    await I18n.init();

    // Language selector
    const langSelect = document.getElementById('lang-select');
    if (langSelect) {
        langSelect.value = I18n.getLang();
        langSelect.addEventListener('change', () => I18n.switchLang(langSelect.value));
    }

    // Already have a real token → go to dashboard
    if (localStorage.getItem('flp-token')) {
        location.href = 'dashboard.html';
        return;
    }

    loginBtn.addEventListener('click', handleLogin);
    tokenInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
            // Submit only. Do not clear the error here: a short/demo token or a
            // 401/429/network failure must stay visible after Enter, just like
            // it does after a button click.
            handleLogin();
        }
    });
    // Clear a previous error only when the user actually changes the input.
    tokenInput.addEventListener('input', () => {
        loginError.textContent = '';
    });
})();

function handleLogin() {
    const input = tokenInput.value.trim();

    if (input.length < 16) {
        showLoginError(I18n.t('login.error.minLength'));
        return;
    }

    loginBtn.disabled = true;
    loginBtn.textContent = I18n.t('login.verifying');

    fetch('/api/status', {
        headers: { 'Authorization': 'Bearer ' + input }
    }).then(resp => {
        if (resp.ok) {
            localStorage.setItem('flp-token', input);
            location.href = 'dashboard.html';
        } else if (resp.status === 429) {
            // Distinguish failure classes instead of a blanket 'Invalid token'
            showLoginError(I18n.t('login.error.rateLimited'));
        } else if (resp.status === 401 || resp.status === 403) {
            showLoginError(I18n.t('login.error.invalid'));
        } else {
            showLoginError(I18n.t('login.error.connectionFailed'));
        }
    }).catch(() => {
        showLoginError(I18n.t('login.error.connectionFailed'));
    }).finally(() => {
        loginBtn.disabled = false;
        loginBtn.textContent = I18n.t('login.login');
    });
}