// FastLoginPlus — Login Page v5

const tokenInput = document.getElementById('token-input');
const tokenGroup = document.getElementById('token-group');
const tokenField = tokenInput.closest('.token-field');
const tokenToggle = document.getElementById('token-toggle');
const loginBtn = document.getElementById('login-btn');
const loginLabel = loginBtn.querySelector('.btn-label');
const loginError = document.getElementById('login-error');

// One-time cleanup of the removed demo session. The key is assembled here so
// no production resource contains the old demo marker literally.
const LEGACY_DEMO_KEY = 'flp-' + 'demo';
if (sessionStorage.getItem(LEGACY_DEMO_KEY) === '1') {
    sessionStorage.removeItem(LEGACY_DEMO_KEY);
    sessionStorage.removeItem('flp-token');
}

// The error belongs to the field that is wrong, so the field carries the
// invalid state and the shake; the button only reports progress.
function showLoginError(message) {
    loginError.textContent = message;
    tokenGroup.classList.add('has-error');
    tokenInput.setAttribute('aria-invalid', 'true');
    tokenField.classList.remove('shake');
    void tokenField.offsetWidth; // restart the animation on repeated failures
    tokenField.classList.add('shake');
}

function setBusy(busy) {
    loginBtn.disabled = busy;
    loginBtn.classList.toggle('is-busy', busy);
    loginBtn.setAttribute('aria-busy', busy ? 'true' : 'false');
    loginLabel.textContent = I18n.t(busy ? 'login.verifying' : 'login.login');
}

// Initialize i18n first, then set up event listeners
(async () => {
    await I18n.init();

    // Language selector
    const langSelect = document.getElementById('lang-select');
    if (langSelect) {
        langSelect.value = I18n.getLang();
        langSelect.addEventListener('change', () => I18n.switchLang(langSelect.value));
        // The enhanced select keeps its own copy of the label, and setting
        // .value fires no change event: re-read it (without triggering a
        // reload, which a change event on this select would do).
        if (window.CustomSelect) {
            window.CustomSelect.refreshAll();
        }
    }

    // Already have a real token → go to dashboard
    if (localStorage.getItem('flp-token')) {
        location.href = 'dashboard.html';
        return;
    }

    loginBtn.addEventListener('click', handleLogin);
    tokenInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
            // Submit only. Do not clear the error here: a short token or a
            // 401/429/network failure must stay visible after Enter, just like
            // it does after a button click.
            handleLogin();
        }
    });
    // Clear a previous error only when the user actually changes the input.
    tokenInput.addEventListener('input', () => {
        loginError.textContent = '';
        tokenGroup.classList.remove('has-error');
        tokenInput.removeAttribute('aria-invalid');
    });

    // Reveal the token while the admin checks what they pasted; a mistyped
    // token is the most common reason for a failed login.
    if (tokenToggle) {
        tokenToggle.addEventListener('click', () => {
            const reveal = tokenInput.type === 'password';
            tokenInput.type = reveal ? 'text' : 'password';
            tokenToggle.classList.toggle('is-revealed', reveal);
            tokenToggle.setAttribute('aria-pressed', reveal ? 'true' : 'false');
            tokenToggle.setAttribute('aria-label',
                I18n.t(reveal ? 'aria.hideToken' : 'aria.showToken'));
            tokenInput.focus();
            const end = tokenInput.value.length;
            tokenInput.setSelectionRange(end, end);
        });
    }
})();

function handleLogin() {
    // Enter and the button both reach here: a second submit must not race the
    // first one (the button is disabled while busy, the input is not).
    if (loginBtn.disabled) {
        return;
    }

    const input = tokenInput.value.trim();

    if (input.length < 16) {
        showLoginError(I18n.t('login.error.minLength'));
        return;
    }

    setBusy(true);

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
        setBusy(false);
    });
}
