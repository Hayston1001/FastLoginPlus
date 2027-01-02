// FastLoginPlus — Dashboard v3
// Structure: state -> feedback helpers -> API -> header/status -> tabs ->
// lists -> anti-bot -> dialogs -> utilities.

// ── State ──────────────────────────────────────────
// Only the real token is accepted. Old demo sessions are cleaned once so a
// stale demo marker can never keep the dashboard open.
let token = readLocal('flp-token') || '';
let rotatingToken = false;
clearLegacySession();

if (!token) {
    location.href = 'index.html';
}

// Names with a toggle request in flight; prevents double-submits and lets
// renderers disable the targeted buttons until the request settles.
const pendingToggleNames = new Set();

const TAB_ORDER = ['online', 'players', 'antibot'];
const REFRESH_SECONDS = 3;
const READ_TIMEOUT_MS = 15000;
let pendingReads = 0;

let currentTab = 'online';
let onlinePlayers = [];
let playersData = { players: [], total: 0, page: 1, size: 20, totalPages: 1 };
let bansData = [];
let lastBansRenderSignature = '';
let lastOnlineSnapshot = '';
let searchDebounceTimer = null;
let isConnected = true;
let connectionCheckFailures = 0;
const MAX_FAILURES = 3; // Show disconnect after 3 consecutive failures

// Per-list load state. The first attempt shows skeleton rows; later countdown
// refreshes keep the current rows so the page never collapses under the
// operator (see renderWithStableViewport). A failed attempt also counts as
// attempted, so a broken server does not flip between skeleton and error every
// few seconds.
const listState = {
    online: {attempted: false, failed: false},
    players: {attempted: false, failed: false, key: ''},
    bans: {attempted: false, failed: false}
};

// Previous values per row, so a refreshed row can be marked as changed.
let lastOnlineTypes = new Map();
let lastPlayerModes = new Map();

function prefersReducedMotion() {
    return window.matchMedia('(prefers-reduced-motion: reduce)').matches;
}

// ── Countdown Timer ──────────────────────────────
let countdownTimer = null;
let countdownSeconds = REFRESH_SECONDS;
let ringClearTimer = null;
let disconnectedTicks = 0;
const DISCONNECTED_RETRY_TICKS = 5;

function startCountdown() {
    stopCountdown();
    countdownSeconds = REFRESH_SECONDS;
    setRingProgress(0);
    updateTimerDisplay();
    countdownTimer = setInterval(() => {
        countdownSeconds--;
        if (countdownSeconds <= 0) {
            refreshPanel();
            countdownSeconds = REFRESH_SECONDS;
            // The line completes the circle, then the ring clears itself at
            // once: the fade is quick and never delays the next round.
            setRingProgress(REFRESH_SECONDS);
            clearTimeout(ringClearTimer);
            ringClearTimer = setTimeout(clearRing, 280);
        } else {
            setRingProgress(REFRESH_SECONDS - countdownSeconds);
        }
        updateTimerDisplay();
    }, 1000);
}

// One line walks clockwise around the ring: `filled` of the three seconds are
// drawn, so the countdown reads without a number.
function setRingProgress(filled) {
    if (!ringArc) {
        return;
    }
    ringArc.classList.remove('is-clearing');
    ringArc.style.strokeDashoffset = String(100 - (filled / REFRESH_SECONDS) * 100);
}

// Full circle, then a fast fade. The stroke is reset while the ring is
// invisible and with the transition off: animating the reset would draw the
// line retreating while the ring fades back in.
function clearRing() {
    if (!ringArc) {
        return;
    }
    ringArc.classList.add('is-clearing');
    clearTimeout(ringClearTimer);
    ringClearTimer = setTimeout(() => {
        ringArc.classList.add('no-transition');
        ringArc.style.strokeDashoffset = '100';
        void ringArc.getBoundingClientRect();
        ringArc.classList.remove('no-transition');
        ringArc.classList.remove('is-clearing');
    }, 140);
}

// Single refresh cycle for the whole panel: the header status and the data of
// the current tab are always fetched together, so the numbers on screen cannot
// drift apart. There is no second polling loop.
function refreshPanel() {
    // Include initial, manual and follow-up reads in the same polling guard.
    if (pendingReads || rotatingToken) return;
    if (!isConnected) {
        // Disconnected: retry only the status, and only every fifth tick
        // (about 15s), so a degraded or rate-limited server is not hammered.
        // The panel recovers by itself once the server answers again.
        disconnectedTicks++;
        if (disconnectedTicks % DISCONNECTED_RETRY_TICKS === 0) {
            loadStatus().catch(() => {});
        }
        return;
    }
    disconnectedTicks = 0;
    loadStatus().catch(() => {/* the disconnect overlay handles the failure */});
    refreshTabData();
}

function refreshTabData() {
    switch (currentTab) {
        case 'online':
            loadOnlinePlayers();
            break;
        case 'players':
            loadPlayers();
            break;
        case 'antibot':
            loadAntiBotStats();
            loadBans();
            break;
    }
}

function stopCountdown() {
    if (countdownTimer) {
        clearInterval(countdownTimer);
        countdownTimer = null;
    }
    clearTimeout(ringClearTimer);
    ringClearTimer = null;
}

function updateTimerDisplay() {
    if (statusRefresh && statusRefresh.dataset.state !== 'stale') {
        statusRefresh.title = I18n.t('header.status.refreshIn', {seconds: countdownSeconds});
    }
}

// A failed refresh must not look like fresh data: the ring turns amber and
// says so, instead of pretending the numbers are current. Only a successful
// read of the current list clears it, so a healthy status call cannot hide a
// list that keeps failing.
function markStale() {
    if (statusRefresh && statusRefresh.dataset.state !== 'stale') {
        statusRefresh.dataset.state = 'stale';
        statusRefresh.title = I18n.t('header.status.stale');
        if (statusLive) {
            statusLive.textContent = I18n.t('header.status.stale');
        }
    }
}

function clearStale() {
    if (statusRefresh && statusRefresh.dataset.state !== 'live') {
        statusRefresh.dataset.state = 'live';
        if (statusLive) {
            statusLive.textContent = '';
        }
    }
    updateTimerDisplay();
}

// ── Toast System ───────────────────────────────────
function showToast(type, message, duration) {
    const container = document.getElementById('toast-container');
    if (!container) return;

    duration = duration || (type === 'success' ? 3000 : 6000);
    const toast = document.createElement('div');
    toast.className = `toast toast-${type}`;
    toast.innerHTML = `
        <span class="toast-message"></span>
        <button type="button" class="toast-close" data-i18n-aria="aria.closeNotification">
            <svg width="26" height="26" viewBox="0 0 26 26" fill="none" aria-hidden="true">
                <circle class="toast-track" cx="13" cy="13" r="11.5"/>
                <circle class="toast-arc" cx="13" cy="13" r="11.5" pathLength="100"/>
                <path d="M9.5 9.5l7 7m0-7l-7 7" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/>
            </svg>
        </button>
    `;
    toast.querySelector('.toast-message').textContent = message;
    const closeBtn = toast.querySelector('.toast-close');
    closeBtn.setAttribute('aria-label', I18n.t('aria.closeNotification'));
    container.prepend(toast);
    container.scrollTop = 0;

    const reducedMotion = window.matchMedia('(prefers-reduced-motion: reduce)');
    const arc = toast.querySelector('.toast-arc');
    const countdown = reducedMotion.matches ? null : arc.animate?.(
        [{strokeDashoffset: '0'}, {strokeDashoffset: '-100'}], {duration, fill: 'forwards'});
    countdown?.pause();
    let remaining = duration;
    let deadline;
    let expiry;
    let removal;
    let manual = false;

    function dismiss() {
        clearTimeout(expiry);
        expiry = undefined;
        countdown?.pause();
        if (removal !== undefined) return;
        if (reducedMotion.matches) {
            toast.remove();
            return;
        }
        toast.classList.add('removing');
        removal = setTimeout(() => toast.remove(), 180);
    }

    function pause() {
        if (manual) return;
        if (removal !== undefined) {
            clearTimeout(removal);
            removal = undefined;
            toast.classList.replace('removing', 'restored');
            remaining = Math.min(duration, 1000);
        } else if (expiry !== undefined) {
            remaining = Math.max(0, deadline - performance.now());
        }
        clearTimeout(expiry);
        expiry = undefined;
        countdown?.pause();
        if (countdown) countdown.currentTime = duration - remaining;
    }

    function resume() {
        if (manual || removal !== undefined || expiry !== undefined || toast.matches(':hover, :focus-within')) return;
        deadline = performance.now() + remaining;
        expiry = setTimeout(dismiss, remaining);
        countdown?.play();
    }

    closeBtn.addEventListener('click', () => {
        manual = true;
        dismiss();
    });
    toast.addEventListener('mouseenter', pause);
    toast.addEventListener('mouseleave', resume);
    toast.addEventListener('focusin', pause);
    toast.addEventListener('focusout', () => queueMicrotask(resume));
    resume();
}

// ── Skeleton Loader ────────────────────────────────
function showTableSkeleton(tbody, columns) {
    columns = columns || 5;
    tbody.innerHTML = '';
    for (let i = 0; i < 5; i++) {
        const tr = document.createElement('tr');
        tr.className = 'skeleton-row';
        for (let j = 0; j < columns; j++) {
            const td = document.createElement('td');
            td.innerHTML = '<div class="skeleton-cell"></div>';
            tr.appendChild(td);
        }
        tbody.appendChild(tr);
    }
}

// Drops only the placeholder rows: rows already on screen stay, so a failed
// refresh does not collapse the page either.
function clearSkeletonRows(tbody) {
    tbody.querySelectorAll('.skeleton-row').forEach(row => row.remove());
}

// A refresh must never move the page under the operator. Replacing the rows
// with skeleton rows collapses the page height, so the browser clamps the
// scroll position to the top and the row the operator was working on ends up
// off screen. Rows therefore stay visible while a refresh is in flight, and
// the scroll position plus the keyboard focus are put back after a re-render.
function hasDataRows(tbody) {
    return Array.from(tbody.children).some(row =>
        !row.classList.contains('skeleton-row') && !row.querySelector('.state-panel'));
}

function describeRowAction(button) {
    return {
        scope: button.closest('tbody') ? button.closest('tbody').id : '',
        action: button.dataset.action || '',
        name: button.dataset.name || '',
        ip: button.dataset.ip || ''
    };
}

function findRowAction(target) {
    const tbody = target.scope ? document.getElementById(target.scope) : null;
    if (!tbody) {
        return null;
    }
    const buttons = Array.from(tbody.querySelectorAll('button.btn-action'));
    const exact = buttons.find(button => {
        const candidate = describeRowAction(button);
        return candidate.action === target.action && candidate.name === target.name
            && candidate.ip === target.ip;
    });
    if (exact) {
        return exact;
    }
    // A toggle replaces the actions of that row (cracked rows lose "delete"),
    // so keep the focus on the same record instead of dropping it to the body.
    return buttons.find(button => {
        const candidate = describeRowAction(button);
        return (target.name !== '' && candidate.name === target.name)
            || (target.ip !== '' && candidate.ip === target.ip);
    }) || null;
}

function renderWithStableViewport(render) {
    const scrollY = window.scrollY;
    const active = document.activeElement;
    const focusTarget = active && active.classList && active.classList.contains('btn-action')
        ? describeRowAction(active)
        : null;

    render();

    if (window.scrollY !== scrollY) {
        window.scrollTo(0, scrollY);
    }
    if (focusTarget) {
        const next = findRowAction(focusTarget);
        if (next) {
            next.focus({ preventScroll: true });
        }
    }
}

// Marks rows whose data changed since the previous render. The rows are
// rebuilt on every real change, so the class only ever lands on fresh nodes.
function flashChangedRows(tbody, isChanged) {
    if (prefersReducedMotion()) {
        return;
    }
    Array.from(tbody.children).forEach(row => {
        if (isChanged(row)) {
            row.classList.add('row-flash');
        }
    });
}

function setPanelVisible(panel, visible) {
    if (panel) {
        panel.hidden = !visible;
    }
}

// Skeleton rows stand in for the first read only; the table has to be visible
// for them to show, and no state panel may claim the space meanwhile.
function showListLoading(tbody, table, columns, panels) {
    showTableSkeleton(tbody, columns);
    if (table) {
        table.hidden = false;
    }
    panels.forEach(panel => setPanelVisible(panel, false));
}

// ── API Helper ─────────────────────────────────────
async function api(endpoint, options = {}) {
    const requestToken = token;
    const headers = {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${requestToken}`
    };

    // Limit reads through body consumption. Never abort a mutation on a timer.
    const controller = !options.method || options.method === 'GET' ? new AbortController() : null;
    let timeout;
    if (controller) {
        pendingReads++;
        timeout = setTimeout(() => controller.abort(), READ_TIMEOUT_MS);
        options = {...options, signal: controller.signal};
    }
    try {
        const response = await fetch(`/api${endpoint}`, { ...options, headers });

        if (!response.ok) {
            // Judge the logout by the HTTP status code, not by a body.error
            // string - the endpoint JSON may overwrite the body and the error
            // format is an implementation detail
            if (response.status === 401) {
                if (requestToken !== token || (rotatingToken && endpoint !== '/token/rotate')) {
                    const error = new Error(I18n.t('msg.authFailed'));
                    error.staleToken = true;
                    throw error;
                }
                logout();
                throw new Error(I18n.t('msg.authFailed'));
            }

            let data = {};
            try {
                data = await response.json();
            } catch (jsonError) {
                // body was not JSON (e.g. plain-text error) - fall through
            }
            // Keep the machine-readable reason on the error so the toggle
            // handlers can show the storage/save-specific message instead of
            // swallowing it behind an HTTP status.
            const failure = new Error(data.error || data.reason || `HTTP ${response.status}`);
            failure.status = response.status;
            failure.reason = data.reason;
            failure.payload = data;
            throw failure;
        }

        // Connection successful
        updateConnectionStatus(true);
        return await response.json();
    } catch (error) {

        // Network error (not auth error) — track connection failures
        if (error.name === 'TypeError' || error.message.includes('Failed to fetch')) {
            connectionCheckFailures++;
            if (connectionCheckFailures >= MAX_FAILURES) {
                updateConnectionStatus(false);
            }
        }

        throw error;
    } finally {
        if (controller) {
            clearTimeout(timeout);
            pendingReads--;
        }
    }
}

// ── Connection Status ──────────────────────────────
function updateConnectionStatus(connected) {
    const overlayEl = document.getElementById('disconnect-overlay');

    if (connected) {
        connectionCheckFailures = 0;
        if (!isConnected) {
            isConnected = true;
            disconnectedTicks = 0;
            if (overlayEl) {
                overlayEl.style.display = 'none';
            }
            showToast('success', I18n.t('msg.connectionRestored'));
            // The countdown kept running while disconnected; fetch the current
            // tab right away instead of waiting for the next tick.
            refreshTabData();
        }
    } else {
        isConnected = false;
        disconnectedTicks = 0;
        if (overlayEl) {
            overlayEl.style.display = 'flex';
        }
    }
}

// ── Reconnect ──────────────────────────────────────
function attemptReconnect() {
    const reconnectBtn = document.getElementById('reconnect-btn');
    if (reconnectBtn) {
        reconnectBtn.disabled = true;
        reconnectBtn.classList.add('is-busy');
        reconnectBtn.textContent = I18n.t('disconnect.reconnecting');
    }

    // Try to load status
    loadStatus().then(() => {
        if (reconnectBtn) {
            reconnectBtn.disabled = false;
            reconnectBtn.classList.remove('is-busy');
            reconnectBtn.textContent = I18n.t('disconnect.reconnect');
        }
        // Reload current tab data
        switchTab(currentTab);
    }).catch(() => {
        if (reconnectBtn) {
            reconnectBtn.disabled = false;
            reconnectBtn.classList.remove('is-busy');
            reconnectBtn.textContent = I18n.t('disconnect.reconnect');
        }
        showToast('error', I18n.t('msg.reconnectFailed'));
    });
}

// ── DOM Elements ───────────────────────────────────
const statusMeta = document.getElementById('status-meta');
const statusVersion = document.getElementById('status-version');
const statusDb = document.getElementById('status-db');
const statusDbItem = document.getElementById('status-db-item');
const statusScope = document.getElementById('status-scope');
const statusScopeItem = document.getElementById('status-scope-item');
const statusOnline = document.getElementById('status-online');
const statusOnlineItem = document.getElementById('status-online-item');
const statusRefresh = document.getElementById('status-refresh');
const ringArc = document.getElementById('status-ring-arc');
const statusLive = document.getElementById('status-live');
const logoutBtn = document.getElementById('logout-btn');
const tabs = document.querySelectorAll('.tab');
const tabContents = document.querySelectorAll('.tab-content');

// Sidebar (mobile)
const menuToggle = document.getElementById('menu-toggle');
const sidebar = document.getElementById('sidebar');
const sidebarOverlay = document.getElementById('sidebar-overlay');
const sidebarClose = document.getElementById('sidebar-close');

// Connection status
const disconnectOverlay = document.getElementById('disconnect-overlay');
const reconnectBtn = document.getElementById('reconnect-btn');

// Online tab
const refreshOnlineBtn = document.getElementById('refresh-online-btn');
const onlineCount = document.getElementById('online-count');
const onlineTable = document.getElementById('online-table');
const onlineTbody = document.getElementById('online-tbody');
const onlineEmpty = document.getElementById('online-empty');
const onlineError = document.getElementById('online-error');
const onlineRetryBtn = document.getElementById('online-retry-btn');
let lastOnlineRenderSignature = '';

// Players tab
const searchInput = document.getElementById('search-input');
const searchBtn = document.getElementById('search-btn');
const searchClearBtn = document.getElementById('search-clear-btn');
const playersTable = document.getElementById('players-table');
const playersTbody = document.getElementById('players-tbody');
const playersCount = document.getElementById('players-count');
const playersState = document.getElementById('players-state');
const playersStateTitle = document.getElementById('players-state-title');
const playersStateHint = document.getElementById('players-state-hint');
const playersStateAction = document.getElementById('players-state-action');
const playersError = document.getElementById('players-error');
const playersRetryBtn = document.getElementById('players-retry-btn');
const pagination = document.querySelector('.pagination');
const prevPageBtn = document.getElementById('prev-page-btn');
const nextPageBtn = document.getElementById('next-page-btn');
const pageInfo = document.getElementById('page-info');

// Anti-bot tab
const protectionState = document.getElementById('protection-state');
const protectionHint = document.getElementById('protection-hint');
const banCount = document.getElementById('ban-count');
const banAutoCount = document.getElementById('ban-auto-count');
const banPanelCount = document.getElementById('ban-panel-count');
const banForm = document.getElementById('ban-form');
const banIpInput = document.getElementById('ban-ip-input');
const banIpError = document.getElementById('ban-ip-error');
const banDurationInput = document.getElementById('ban-duration-input');
const banDurationUnit = document.getElementById('ban-duration-unit');
const banDurationError = document.getElementById('ban-duration-error');
const banReasonInput = document.getElementById('ban-reason-input');
const banBtn = document.getElementById('ban-btn');
const banPresets = Array.from(document.querySelectorAll('.preset'));
const refreshBansBtn = document.getElementById('refresh-bans-btn');
const bansTable = document.getElementById('bans-table');
const bansTbody = document.getElementById('bans-tbody');
const bansEmpty = document.getElementById('bans-empty');
const bansError = document.getElementById('bans-error');
const bansRetryBtn = document.getElementById('bans-retry-btn');

// Modal
const confirmModal = document.getElementById('confirm-modal');
const confirmMessage = document.getElementById('confirm-message');
const confirmDetail = document.getElementById('confirm-detail');
const confirmYes = document.getElementById('confirm-yes');
const confirmNo = document.getElementById('confirm-no');

// Token rotation modal
const rotateTokenBtn = document.getElementById('rotate-token-btn');
const tokenModal = document.getElementById('token-modal');
const tokenValue = document.getElementById('token-value');
const tokenCopyBtn = document.getElementById('token-copy-btn');
const tokenDoneBtn = document.getElementById('token-done-btn');

// Keep the tabs at their natural width so the browser can fit them back
// on the first line as soon as there is room, even after a language change.
function watchHeaderLayout() {
    const header = document.querySelector('header');
    const brand = header.querySelector('.header-left');
    const tabs = header.querySelector('.header-tabs');
    const actions = header.querySelector('.header-right');
    const observer = new ResizeObserver(() => {
        const wrapped = tabs.offsetWidth > 0
            && (tabs.offsetTop > brand.offsetTop || actions.offsetTop > brand.offsetTop);
        if (header.classList.contains('tabs-last') === wrapped) return;

        // Reorder before paint without observing the resulting height change.
        observer.disconnect();
        header.classList.toggle('tabs-last', wrapped);
        requestAnimationFrame(() => observer.observe(header));
    });
    observer.observe(header);
}

// ── Init ───────────────────────────────────────────
(async () => {
    await I18n.init();
    watchHeaderLayout();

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

    // Escape closes the top-most layer: the online popover, a dialog, then the
    // sidebar (open select menus close themselves).
    document.addEventListener('keydown', (e) => {
        if (e.key !== 'Escape') {
            return;
        }
        if (onlinePopover && onlinePopover.classList.contains('is-open')) {
            closeOnlinePopover({restoreFocus: onlinePopover.contains(document.activeElement)});
        } else if (confirmModal.classList.contains('active')) {
            closeModal();
        } else if (tokenModal.classList.contains('active')) {
            closeTokenModal();
        } else if (sidebar && sidebar.classList.contains('open')) {
            closeSidebar();
        }
    });

    // Reconnect button
    if (reconnectBtn) {
        reconnectBtn.addEventListener('click', attemptReconnect);
    }

    syncSearchClear();
    syncPresets();

    loadStatus().catch(() => {/* the disconnect overlay handles the failure */});
    // Restore saved tab, default to 'online'
    const savedTab = readLocal('flp-tab');
    switchTab(TAB_ORDER.includes(savedTab) ? savedTab : 'online');
    // The countdown is the only refresh loop: every tick fetches the status and
    // the current tab together. It stops while the panel is disconnected, so a
    // degraded server is not hammered.
    startCountdown();
})();

// ── Logout ─────────────────────────────────────────
function logout() {
    stopCountdown();
    // Only clear the stored token when it is still the one this tab was
    // signed in with: after a rotation another tab may already hold the new
    // token and signing out here must not drop it.
    if (readLocal('flp-token') === token) {
        writeLocal('flp-token', null);
    }
    writeLocal('flp-tab', null);
    clearLegacySession();
    location.href = 'index.html';
}

logoutBtn.addEventListener('click', logout);
const sideLogoutBtn = document.getElementById('side-logout-btn');
if (sideLogoutBtn) {
    sideLogoutBtn.addEventListener('click', logout);
}

// ── Sidebar (mobile) ───────────────────────────────
let sidebarReturnFocus = null;

function openSidebar() {
    if (!sidebar) return;
    sidebarReturnFocus = document.activeElement;
    sidebar.classList.add('open');
    sidebar.inert = false;
    if (sidebarOverlay) sidebarOverlay.classList.add('active');
    if (menuToggle) menuToggle.setAttribute('aria-expanded', 'true');
    document.body.classList.add('has-overlay');
    const activeTab = sidebar.querySelector('.tab.active');
    if (activeTab) {
        activeTab.focus({ preventScroll: true });
    }
}

function closeSidebar() {
    if (!sidebar || !sidebar.classList.contains('open')) return;
    sidebar.classList.remove('open');
    sidebar.inert = true;
    if (sidebarOverlay) sidebarOverlay.classList.remove('active');
    if (menuToggle) menuToggle.setAttribute('aria-expanded', 'false');
    document.body.classList.remove('has-overlay');
    if (sidebarReturnFocus && typeof sidebarReturnFocus.focus === 'function') {
        sidebarReturnFocus.focus({ preventScroll: true });
    }
    sidebarReturnFocus = null;
}

if (menuToggle) menuToggle.addEventListener('click', openSidebar);
if (sidebarClose) sidebarClose.addEventListener('click', closeSidebar);
if (sidebarOverlay) sidebarOverlay.addEventListener('click', closeSidebar);

// ── Tabs ───────────────────────────────────────────
tabs.forEach(tab => {
    tab.addEventListener('click', () => {
        switchTab(tab.dataset.tab);
        closeSidebar(); // close sidebar on mobile when tab is clicked
    });
});

// Arrow keys move inside a tablist, as the tab pattern expects: focus follows
// the selection and stays on the tab button.
document.querySelectorAll('[role="tablist"]').forEach(tablist => {
    tablist.addEventListener('keydown', (e) => {
        if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft'
                && e.key !== 'ArrowDown' && e.key !== 'ArrowUp') {
            return;
        }
        const listTabs = Array.from(tablist.querySelectorAll('.tab'));
        const index = listTabs.indexOf(document.activeElement);
        if (index < 0) {
            return;
        }
        const forward = e.key === 'ArrowRight' || e.key === 'ArrowDown';
        const next = listTabs[(index + (forward ? 1 : listTabs.length - 1)) % listTabs.length];
        e.preventDefault();
        switchTab(next.dataset.tab);
        next.focus({ preventScroll: true });
    });
});

function switchTab(tabName) {
    const previousIndex = TAB_ORDER.indexOf(currentTab);
    const nextIndex = TAB_ORDER.indexOf(tabName);
    currentTab = tabName;
    writeLocal('flp-tab', tabName);

    tabs.forEach(t => {
        const active = t.dataset.tab === tabName;
        t.classList.toggle('active', active);
        t.setAttribute('aria-selected', active);
        t.tabIndex = active ? 0 : -1;
    });

    tabContents.forEach(panel => {
        const active = panel.id === `tab-${tabName}`;
        if (active) {
            // Directional entrance: the new page slides in from the side it
            // lives on. Restarting the animation keeps rapid switching from
            // stacking several layers; only the active panel is ever shown.
            panel.dataset.enter = nextIndex >= previousIndex ? 'forward' : 'back';
            panel.classList.remove('active');
            void panel.offsetWidth;
            panel.classList.add('active');
        } else {
            panel.classList.remove('active');
        }
    });

    switch (tabName) {
        case 'online':
            loadOnlinePlayers();
            break;
        case 'players':
            loadPlayers();
            break;
        case 'antibot':
            loadAntiBotStats();
            loadBans();
            break;
    }
}

// ── Status ─────────────────────────────────────────
async function loadStatus() {
    try {
        const status = await api('/status');
        if (!isConnected) {
            return;
        }
        if (statusMeta) {
            const version = `v${status.version}`;
            const tag = status.updateVersion;
            statusVersion.textContent = version;
            if (tag) {
                const hint = `${I18n.t('header.updateAvailable')} ${tag} · ${I18n.t('header.releaseNotes')}`;
                statusMeta.title = hint;
                statusMeta.setAttribute('aria-label', `${version}. ${hint}`);
                statusMeta.href = `https://github.com/Hayston1001/FastLoginPlus/releases/tag/${encodeURIComponent(tag)}`;
            } else {
                statusMeta.title = version;
                statusMeta.removeAttribute('aria-label');
                statusMeta.removeAttribute('href');
            }
        }
        if (statusDb) {
            // The storage backend the panel is talking to, with its icon.
            statusDb.textContent = status.databaseType;
            if (statusDbItem) {
                statusDbItem.title = status.databaseType;
            }
        }
        if (statusScope) {
            // The online list covers this server in standalone mode and the
            // whole proxy network in proxy mode; the label, the icon and the
            // tooltip all follow the scope the server reports.
            const proxy = status.scope === 'proxy';
            const hint = I18n.t(proxy ? 'scope.proxyHint' : 'scope.standaloneHint');
            statusScope.textContent = I18n.t(proxy ? 'scope.proxy' : 'scope.standalone');
            if (statusScopeItem) {
                statusScopeItem.dataset.scope = proxy ? 'proxy' : 'standalone';
                statusScopeItem.title = hint;
                statusScopeItem.setAttribute('aria-label', hint);
            }
        }
        if (statusOnline) {
            statusOnline.textContent = String(status.onlinePlayers);
        }
        if (statusOnlineItem) {
            statusOnlineItem.setAttribute('aria-label',
                I18n.t('online.count', {count: status.onlinePlayers}));
        }
    } catch (error) {
        if (error.staleToken) return;
        console.error('Failed to load status:', error);
        // Directly mark as disconnected — don't rely on api()'s 3-failure counter
        // because the error may be HTTP 500 (not TypeError) or we may be on a tab
        // whose countdown timer doesn't trigger API calls.
        updateConnectionStatus(false);
        throw error;
    }
}

// ── Online count popover ───────────────────────────
// Clicking the online number in the status cluster opens a small summary card
// with the count, what the count covers, and a way to the online list.
const onlinePopover = document.getElementById('online-popover');
const onlinePopoverPlayers = document.getElementById('online-popover-players');
const onlinePopoverNote = document.getElementById('online-popover-note');
const onlinePopoverOpen = document.getElementById('online-popover-open');
let hoverCloseTimer;
let popoverActivated = false;
let popoverRequest = 0;

// The card shows who is online, not only how many: the names are read when the
// card opens, so they are current even on a tab that does not poll this list.
// The card lists who is online: names only, capped, with the rest elided.
const POPOVER_NAME_LIMIT = 20;

function renderOnlinePopoverNames(players) {
    if (!onlinePopoverPlayers) {
        return;
    }
    onlinePopoverPlayers.replaceChildren();
    players.slice(0, POPOVER_NAME_LIMIT).forEach(player => {
        const chip = document.createElement('span');
        chip.className = 'player-chip';
        chip.textContent = player.name;
        onlinePopoverPlayers.appendChild(chip);
    });
    if (players.length > POPOVER_NAME_LIMIT) {
        const more = document.createElement('span');
        more.className = 'player-chip player-chip-more';
        more.textContent = '…';
        more.title = I18n.t('online.popoverMore', {count: players.length - POPOVER_NAME_LIMIT});
        onlinePopoverPlayers.appendChild(more);
    }
    if (onlinePopoverNote) {
        onlinePopoverNote.textContent = players.length === 0 ? I18n.t('online.empty') : '';
    }
}

async function loadOnlinePopoverNames(request) {
    if (!onlinePopoverPlayers) {
        return;
    }
    onlinePopoverPlayers.replaceChildren();
    if (onlinePopoverNote) {
        onlinePopoverNote.textContent = I18n.t('online.popoverLoading');
    }
    try {
        const players = await api('/online');
        // The card may have been closed while the request was in flight.
        if (request !== popoverRequest) {
            return;
        }
        renderOnlinePopoverNames(players);
    } catch (error) {
        if (request !== popoverRequest) {
            return;
        }
        if (onlinePopoverNote) {
            onlinePopoverNote.textContent = I18n.t('online.popoverFailed');
        }
        console.error('Failed to load the online list for the popover:', error);
    }
}

function positionOnlinePopover() {
    if (!statusOnlineItem || !onlinePopover) {
        return false;
    }
    const rect = statusOnlineItem.getBoundingClientRect();
    if (!rect.width || !rect.height || rect.bottom <= 0 || rect.top >= window.innerHeight) {
        return false;
    }
    const margin = 8;
    const gap = 6;
    const width = Math.min(240, window.innerWidth - margin * 2);
    onlinePopover.style.width = `${width}px`;
    onlinePopover.style.left =
        `${Math.max(margin, Math.min(rect.left, window.innerWidth - margin - width))}px`;
    const up = window.innerHeight - rect.bottom - margin - gap < 150;
    onlinePopover.classList.toggle('opens-up', up);
    if (up) {
        onlinePopover.style.top = 'auto';
        onlinePopover.style.bottom = `${window.innerHeight - rect.top + gap}px`;
    } else {
        onlinePopover.style.bottom = 'auto';
        onlinePopover.style.top = `${rect.bottom + gap}px`;
    }
    return true;
}

function closeOnlinePopover(options = {}) {
    if (!onlinePopover) {
        return;
    }
    const wasOpen = onlinePopover.classList.contains('is-open');
    clearTimeout(hoverCloseTimer);
    popoverActivated = false;
    popoverRequest++;
    onlinePopover.classList.remove('is-open');
    onlinePopover.setAttribute('aria-hidden', 'true');
    if (statusOnlineItem) {
        statusOnlineItem.setAttribute('aria-expanded', 'false');
    }
    if (options.restoreFocus && wasOpen && statusOnlineItem) {
        statusOnlineItem.focus({preventScroll: true});
    }
}

function openOnlinePopover(activate) {
    if (!onlinePopover) {
        return;
    }
    clearTimeout(hoverCloseTimer);
    if (activate && popoverActivated) {
        closeOnlinePopover({restoreFocus: true});
        return;
    }
    if (onlinePopover.classList.contains('is-open')) {
        if (activate) {
            popoverActivated = true;
            onlinePopoverOpen.focus({preventScroll: true});
        }
        return;
    }
    if (window.CustomSelect) {
        window.CustomSelect.close();
    }
    if (!positionOnlinePopover()) {
        // Nothing opened, so the state must not claim that something did
        return;
    }
    onlinePopover.setAttribute('aria-hidden', 'false');
    if (statusOnlineItem) {
        statusOnlineItem.setAttribute('aria-expanded', 'true');
    }
    // A forced reflow instead of a rAF chain: the popover must open even in a
    // tab that is not being painted.
    void onlinePopover.offsetHeight;
    onlinePopover.classList.add('is-open');
    popoverActivated = activate;
    if (activate && onlinePopoverOpen) {
        onlinePopoverOpen.focus({preventScroll: true});
    }
    loadOnlinePopoverNames(++popoverRequest);
}

if (statusOnlineItem && onlinePopover) {
    statusOnlineItem.addEventListener('click', () => openOnlinePopover(true));
    statusOnlineItem.addEventListener('pointerenter', event => {
        if (event.pointerType === 'mouse') openOnlinePopover(false);
    });
    onlinePopover.addEventListener('pointerenter', () => clearTimeout(hoverCloseTimer));
    for (const element of [statusOnlineItem, onlinePopover]) {
        element.addEventListener('pointerleave', event => {
            if (event.pointerType === 'mouse' && !popoverActivated) {
                hoverCloseTimer = setTimeout(closeOnlinePopover, 220);
            }
        });
    }
    onlinePopover.addEventListener('focusout', event => {
        if (event.relatedTarget !== statusOnlineItem && !onlinePopover.contains(event.relatedTarget)) {
            closeOnlinePopover();
        }
    });
    statusOnlineItem.addEventListener('blur', event => {
        if (popoverActivated && !onlinePopover.contains(event.relatedTarget)) closeOnlinePopover();
    });
}
if (onlinePopoverOpen) {
    onlinePopoverOpen.addEventListener('click', () => {
        closeOnlinePopover();
        switchTab('online');
    });
}
document.addEventListener('pointerdown', event => {
    if (!onlinePopover || !onlinePopover.classList.contains('is-open')) {
        return;
    }
    if (onlinePopover.contains(event.target)
            || (statusOnlineItem && statusOnlineItem.contains(event.target))) {
        return;
    }
    closeOnlinePopover();
});
window.addEventListener('resize', () => {
    if (onlinePopover && onlinePopover.classList.contains('is-open') && !positionOnlinePopover()) {
        closeOnlinePopover();
    }
});
window.addEventListener('scroll', () => {
    if (onlinePopover && onlinePopover.classList.contains('is-open') && !positionOnlinePopover()) {
        closeOnlinePopover();
    }
}, true);

// ── Manual refresh feedback ────────────────────────
// Only a click spins the button: the countdown refresh would otherwise spin a
// control the operator did not touch.
async function manualRefresh(loader, button) {
    if (!button || button.dataset.busy === '1') {
        return;
    }
    button.dataset.busy = '1';
    button.classList.add('is-loading');
    button.setAttribute('aria-busy', 'true');
    try {
        await loader();
    } finally {
        button.dataset.busy = '0';
        button.classList.remove('is-loading');
        button.removeAttribute('aria-busy');
    }
}

// ── Online Players ─────────────────────────────────
refreshOnlineBtn.addEventListener('click', () => manualRefresh(loadOnlinePlayers, refreshOnlineBtn));
if (onlineRetryBtn) {
    onlineRetryBtn.addEventListener('click', () => manualRefresh(loadOnlinePlayers, refreshOnlineBtn));
}

// Stale-response guards: the countdown and a manual refresh can overlap, and
// a slow older answer must never overwrite a newer one.
let onlineRequestId = 0;
let bansRequestId = 0;

async function loadOnlinePlayers() {
    const requestId = ++onlineRequestId;
    try {
        if (!listState.online.attempted) {
            showListLoading(onlineTbody, onlineTable, 6, [onlineEmpty, onlineError]);
        }
        const players = await api('/online');
        if (requestId !== onlineRequestId) {
            return;
        }
        onlinePlayers = players;
        renderWithStableViewport(renderOnlinePlayers);
        // Visibility is settled here, not only in the renderer: a renderer that
        // skips an unchanged list must not leave a previous error state behind.
        onlineTable.hidden = onlinePlayers.length === 0;
        setPanelVisible(onlineEmpty, onlinePlayers.length === 0);
        setPanelVisible(onlineError, false);
        listState.online.attempted = true;
        listState.online.failed = false;
        clearStale();

        // Detect player list changes → refresh players database
        const snapshot = onlinePlayers.map(p => p.name).sort().join(',');
        if (snapshot !== lastOnlineSnapshot) {
            lastOnlineSnapshot = snapshot;
            loadPlayers();
        }
    } catch (error) {
        if (requestId !== onlineRequestId) {
            return;
        }
        console.error('Failed to load online players:', error);
        clearSkeletonRows(onlineTbody);
        markStale();
        // Never let a failed read pose as an empty server.
        if (!hasDataRows(onlineTbody)) {
            onlineTable.hidden = true;
            setPanelVisible(onlineEmpty, false);
            setPanelVisible(onlineError, true);
        }
        listState.online.attempted = true;
        listState.online.failed = true;
    }
}

function renderOnlinePlayers() {
    onlineCount.textContent = I18n.t('online.count', {count: onlinePlayers.length});

    // The countdown refreshes this list every few seconds. Rewriting identical
    // rows would replace the button under the operator's pointer mid-click, so
    // an unchanged list is left exactly as it is.
    const signature = JSON.stringify(onlinePlayers);
    if (signature === lastOnlineRenderSignature) {
        return;
    }
    lastOnlineRenderSignature = signature;

    const changed = new Set();
    const nextTypes = new Map();
    onlinePlayers.forEach(player => {
        const key = player.name.toLowerCase();
        const previous = lastOnlineTypes.get(key);
        if (previous !== undefined && previous !== player.type) {
            changed.add(key);
        }
        nextTypes.set(key, player.type);
    });
    lastOnlineTypes = nextTypes;

    if (onlinePlayers.length === 0) {
        onlineTbody.innerHTML = '';
        onlineTable.hidden = true;
        setPanelVisible(onlineEmpty, true);
        return;
    }

    onlineTable.hidden = false;
    setPanelVisible(onlineEmpty, false);
    onlineTbody.innerHTML = onlinePlayers.map(player => {
        const isBedrock = player.type === 'bedrock';
        return `
        <tr data-name="${escapeHtml(player.name.toLowerCase())}">
            <td data-label="${htmlText('online.col.name')}">${escapeHtml(player.name)}</td>
            <td data-label="${htmlText('online.col.uuid')}"><code class="mono">${escapeHtml(player.uuid || '—')}</code></td>
            <td data-label="${htmlText('online.col.mode')}">${getLoginTypeBadge(player.type)}</td>
            <td data-label="${htmlText('online.col.client')}">${getFloodgateBadge(isBedrock ? 'TRUE' : 'FALSE')}</td>
            <td data-label="${htmlText('online.col.ip')}" class="mono">${escapeHtml(player.lastIp || '-')}</td>
            <td data-label="${htmlText('online.col.actions')}">${getOnlineActions(player)}</td>
        </tr>`;
    }).join('');

    onlineTbody.querySelectorAll('.btn-action').forEach(btn => {
        btn.addEventListener('click', () =>
            handleOnlineAction(btn.dataset.action, btn.dataset.name, btn));
    });

    flashChangedRows(onlineTbody, row => changed.has(row.dataset.name));
}

function getOnlineActions(player) {
    const name = escapeHtml(player.name);
    switch (player.type) {
        case 'premium':
            return `<button class="btn-action btn-warning" data-action="cracked" data-name="${name}" aria-label="${htmlText('action.switchCracked.aria', {name: player.name})}">${htmlText('online.action.switchCracked')}</button>`;
        case 'cracked':
            return `<span class="btn-group"><button class="btn-action btn-danger-action" data-action="delete" data-name="${name}" aria-label="${htmlText('action.delete.aria', {name: player.name})}">${htmlText('online.action.delete')}</button><button class="btn-action btn-success" data-action="premium" data-name="${name}" aria-label="${htmlText('action.switchPremium.aria', {name: player.name})}">${htmlText('online.action.switchPremium')}</button></span>`;
        default:
            return '—';
    }
}

async function handleOnlineAction(action, name, button) {
    if (action === 'delete') {
        handleRowDelete(name, loadOnlinePlayers, onlineTbody);
    } else {
        await handlePremiumToggle(action, name, loadOnlinePlayers, button);
    }
}

// Shared delete handling for both list views. The confirm dialog takes the
// focus, and the deleted row is gone afterwards, so the keyboard position is
// put back on the row that takes its place.
function handleRowDelete(name, refresh, tbody) {
    const rowIndex = rowIndexOf(tbody, 'name', name);
    showConfirm(I18n.t('msg.deleteConfirm', {name}), async () => {
        try {
            await api(`/players/${encodeURIComponent(name)}`, { method: 'DELETE' });
            showToast('success', I18n.t('msg.deleteSuccess', {name: name}));
            await refresh();
            focusRowAt(tbody, rowIndex);
        } catch (error) {
            showToast('error', I18n.t('msg.deleteFailed', {error: error.message}));
        }
    }, I18n.t('msg.deleteConfirmDetail'));
}

function rowIndexOf(tbody, datasetKey, value) {
    const rows = Array.from(tbody.children).filter(row => row.querySelector('button.btn-action'));
    return rows.findIndex(row => {
        const button = row.querySelector('button.btn-action');
        return button.dataset[datasetKey] === value;
    });
}

function focusRowAt(tbody, index) {
    const rows = Array.from(tbody.children).filter(row => row.querySelector('button.btn-action'));
    if (rows.length === 0 || index < 0) {
        return;
    }
    const button = rows[Math.min(index, rows.length - 1)].querySelector('button.btn-action');
    if (button) {
        button.focus({ preventScroll: true });
    }
}

// Shared premium/cracked toggle handling for both list views.
async function handlePremiumToggle(targetMode, name, refresh, button) {
    const key = name.toLowerCase();
    if (pendingToggleNames.has(key)) {
        return;
    }
    pendingToggleNames.add(key);
    // Disabling the button drops the keyboard focus, so remember it before the
    // request and put it back on the same record once the list is refreshed.
    const focusTarget = button ? describeRowAction(button) : null;
    if (button) {
        button.disabled = true;
    }

    try {
        const data = await api(`/players/${encodeURIComponent(name)}/${targetMode}`, {
            method: 'PUT'
        });
        const state = data.state || (data.success ? 'success' : 'failed');

        if (state === 'success') {
            // A confirmed database write with a failed kick is a warning, not
            // an ordinary success.
            if (data.kick === 'failed') {
                showToast('warning', I18n.t('msg.kickFailed', {name: name}));
            } else {
                showToast('success', I18n.t('msg.updateSuccess', {name: name}));
            }
            await refresh();
        } else if (state === 'noop') {
            showToast('info', I18n.t('msg.updateNoop', {name: name}));
            await refresh();
        } else if (state === 'pending') {
            // Queued/pending is never shown as success. Refresh once, then
            // keep the warning if the list still does not show the target.
            showToast('warning', I18n.t('msg.updatePending', {name: name}));
            await new Promise(resolve => setTimeout(resolve, 1500));
            await refresh();
            if (!isToggleConfirmed(name, targetMode === 'premium')) {
                showToast('warning', I18n.t('msg.updatePendingStill', {name: name}));
            }
        } else {
            showToast('warning', I18n.t('msg.updatePendingStill', {name: name}));
            await refresh();
        }
    } catch (error) {
        showToast('error', toggleErrorMessage(error));
    } finally {
        pendingToggleNames.delete(key);
        if (button) {
            button.disabled = false;
        }
        if (focusTarget) {
            const next = findRowAction(focusTarget);
            if (next) {
                next.focus({ preventScroll: true });
            }
        }
    }
}

function toggleErrorMessage(error) {
    if (error && error.reason === 'save-failed') {
        return I18n.t('msg.reason.saveFailed');
    }
    if (error && (error.reason === 'storage-unavailable' || error.reason === 'no-storage')) {
        return I18n.t('msg.reason.storageUnavailable');
    }
    return I18n.t('msg.actionFailed', {error: error.message});
}

function isToggleConfirmed(name, premium) {
    const lower = name.toLowerCase();
    const online = onlinePlayers.find(player => player.name.toLowerCase() === lower);
    if (online && (online.type === 'premium' || online.type === 'cracked')) {
        return (online.type === 'premium') === premium;
    }
    const stored = playersData.players.find(player => player.name.toLowerCase() === lower);
    if (stored && typeof stored.premium === 'boolean') {
        return stored.premium === premium;
    }
    // Not visible yet -> still unconfirmed
    return false;
}

// ── Players Database ───────────────────────────────
function currentQuery() {
    return searchInput.value.trim();
}

function syncSearchClear() {
    if (searchClearBtn) {
        searchClearBtn.hidden = searchInput.value.length === 0;
    }
}

searchBtn.addEventListener('click', () => { playersData.page = 1; loadPlayers(); });

if (searchClearBtn) {
    searchClearBtn.addEventListener('click', () => {
        searchInput.value = '';
        syncSearchClear();
        playersData.page = 1;
        loadPlayers();
        searchInput.focus();
    });
}

// Debounced search on input
searchInput.addEventListener('input', () => {
    syncSearchClear();
    clearTimeout(searchDebounceTimer);
    const query = currentQuery();
    if (query.length === 0 || query.length >= 2) {
        searchDebounceTimer = setTimeout(() => {
            playersData.page = 1;
            loadPlayers();
        }, 300);
    }
});

searchInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
        clearTimeout(searchDebounceTimer);
        playersData.page = 1;
        loadPlayers();
    }
});

prevPageBtn.addEventListener('click', () => { if (playersData.page > 1) { playersData.page--; loadPlayers(); } });
nextPageBtn.addEventListener('click', () => { if (playersData.page < playersData.totalPages) { playersData.page++; loadPlayers(); } });
if (playersRetryBtn) {
    playersRetryBtn.addEventListener('click', () => loadPlayers());
}
if (playersStateAction) {
    playersStateAction.addEventListener('click', () => {
        searchInput.value = '';
        syncSearchClear();
        playersData.page = 1;
        loadPlayers();
        searchInput.focus();
    });
}

// Stale-response guard - concurrent player searches previously raced and the
// slowest (not the newest) response won
let playersRequestId = 0;
let lastPlayersRenderSignature = '';

async function loadPlayers() {
    const requestId = ++playersRequestId;
    const query = currentQuery();
    const requestKey = `${query}|${playersData.page}`;
    const state = listState.players;
    try {
        // Skeleton rows only for the first attempt or when the operator changed
        // the query: on a countdown refresh the current rows stay on screen so
        // the page height, and with it the scroll position, does not collapse.
        if (!state.attempted || state.key !== requestKey) {
            showListLoading(playersTbody, playersTable, 7, [playersState, playersError]);
        }
        playersTable.setAttribute('aria-busy', 'true');

        let endpoint = `/players?page=${playersData.page}&size=${playersData.size}`;
        if (query) endpoint += `&q=${encodeURIComponent(query)}`;
        const data = await api(endpoint);

        if (requestId !== playersRequestId) {
            return; // a newer request superseded this one
        }
        playersData = data;

        // renderPlayers() rewrites the rows itself; clearing first would drop
        // the focused row action before it can be restored.
        renderWithStableViewport(renderPlayers);
        // Visibility is settled here, not only in the renderer: a renderer that
        // skips an unchanged list must not leave a previous error state behind.
        const hasRows = playersData.players.length > 0;
        playersTable.hidden = !hasRows;
        setPanelVisible(playersState, !hasRows);
        if (pagination) {
            pagination.hidden = playersData.total === 0;
        }
        setPanelVisible(playersError, false);
        state.attempted = true;
        state.failed = false;
        state.key = requestKey;
        clearStale();
    } catch (error) {
        if (requestId !== playersRequestId) {
            return;
        }
        clearSkeletonRows(playersTbody);
        markStale();
        if (!hasDataRows(playersTbody)) {
            playersTable.hidden = true;
            if (pagination) {
                pagination.hidden = true;
            }
            setPanelVisible(playersState, false);
            setPanelVisible(playersError, true);
        }
        // The error panel and the stale ring already say it; one toast per
        // outage is enough, the countdown must not repeat it every 3 seconds.
        if (!state.failed) {
            showToast('error', I18n.t('msg.loadFailed'));
        }
        state.attempted = true;
        state.failed = true;
        state.key = requestKey;
        console.error('Failed to load players:', error);
    } finally {
        if (requestId === playersRequestId) {
            playersTable.removeAttribute('aria-busy');
        }
    }
}

function renderPlayers() {
    // This list is refreshed on every countdown tick now: identical data must
    // not rewrite the rows, or the button under the operator's pointer is
    // replaced mid-click. Placeholder rows always have to be replaced.
    const signature = JSON.stringify(playersData);
    if (signature === lastPlayersRenderSignature && !playersTbody.querySelector('.skeleton-row')) {
        return;
    }
    lastPlayersRenderSignature = signature;

    const changed = new Set();
    const nextModes = new Map();
    playersData.players.forEach(player => {
        const key = player.name.toLowerCase();
        const previous = lastPlayerModes.get(key);
        if (previous !== undefined && previous !== player.premium) {
            changed.add(key);
        }
        nextModes.set(key, player.premium);
    });
    lastPlayerModes = nextModes;

    playersCount.textContent = I18n.t('players.count', {count: playersData.total});

    if (playersData.players.length === 0) {
        // An empty page with records still in the table means the page number
        // is out of range (for example the last row of the last page was
        // deleted): go back instead of claiming the database is empty.
        if (playersData.total > 0 && playersData.page > playersData.totalPages) {
            playersData.page = Math.max(1, playersData.totalPages);
            loadPlayers();
            return;
        }
        playersTbody.innerHTML = '';
        playersTable.hidden = true;
        showPlayersState(currentQuery().length > 0);
        return;
    }

    playersTable.hidden = false;
    setPanelVisible(playersState, false);
    playersTbody.innerHTML = playersData.players.map(player => `
            <tr data-name="${escapeHtml(player.name.toLowerCase())}">
                <td data-label="${htmlText('players.col.name')}">${escapeHtml(player.name)}</td>
                <td data-label="${htmlText('players.col.uuid')}"><code class="mono">${escapeHtml(player.displayUuid)}</code></td>
                <td data-label="${htmlText('players.col.mode')}">${player.premium ? `<span class="badge badge-premium">${htmlText('badge.premium')}</span>` : `<span class="badge badge-cracked">${htmlText('badge.cracked')}</span>`}</td>
                <td data-label="${htmlText('players.col.floodgate')}">${getFloodgateBadge(player.floodgate)}</td>
                <td data-label="${htmlText('players.col.ip')}" class="mono">${escapeHtml(player.lastIp || '—')}</td>
                <td data-label="${htmlText('players.col.lastLogin')}">${escapeHtml(formatDate(player.lastLogin))}</td>
                <td data-label="${htmlText('players.col.actions')}">${getPlayerActions(player)}</td>
            </tr>
        `).join('');

    pageInfo.textContent = I18n.t('players.page', {current: playersData.page, total: playersData.totalPages});
    prevPageBtn.disabled = playersData.page <= 1;
    nextPageBtn.disabled = playersData.page >= playersData.totalPages;
    if (pagination) {
        pagination.hidden = false;
    }

    playersTbody.querySelectorAll('.btn-action').forEach(btn => {
        btn.addEventListener('click', () =>
            handlePlayerAction(btn.dataset.action, btn.dataset.name, btn));
    });

    flashChangedRows(playersTbody, row => changed.has(row.dataset.name));
}

// A search without hits is not the same as an empty database: the query stays
// on screen and the state offers the way out.
function showPlayersState(filtered) {
    if (!playersState) {
        return;
    }
    playersStateTitle.textContent = I18n.t(filtered ? 'players.noMatch' : 'players.emptyTitle');
    playersStateHint.textContent = I18n.t(filtered ? 'players.noMatchHint' : 'players.emptyHint');
    playersStateAction.hidden = !filtered;
    playersStateAction.textContent = I18n.t('players.noMatchAction');
    setPanelVisible(playersState, true);

    // "Page 1 of 0" would be noise: there is nothing to page through.
    if (pagination) {
        pagination.hidden = true;
    }
}

function getPlayerActions(player) {
    const actions = [];
    const name = escapeHtml(player.name);
    if (player.premium) {
        actions.push(`<button class="btn-action btn-warning" data-action="cracked" data-name="${name}" aria-label="${htmlText('action.switchCracked.aria', {name: player.name})}">${htmlText('players.action.switchCracked')}</button>`);
    } else {
        actions.push(`<button class="btn-action btn-danger-action" data-action="delete" data-name="${name}" aria-label="${htmlText('action.delete.aria', {name: player.name})}">${htmlText('players.action.delete')}</button>`);
        actions.push(`<button class="btn-action btn-success" data-action="premium" data-name="${name}" aria-label="${htmlText('action.switchPremium.aria', {name: player.name})}">${htmlText('players.action.switchPremium')}</button>`);
    }
    return actions.length > 1 ? `<span class="btn-group">${actions.join('')}</span>` : actions.join('');
}

async function handlePlayerAction(action, name, button) {
    if (action === 'delete') {
        handleRowDelete(name, loadPlayers, playersTbody);
    } else {
        await handlePremiumToggle(action, name, loadPlayers, button);
    }
}

// ── Anti-bot ───────────────────────────────────────
refreshBansBtn.addEventListener('click', () => manualRefresh(loadBans, refreshBansBtn));
if (bansRetryBtn) {
    bansRetryBtn.addEventListener('click', () => manualRefresh(loadBans, refreshBansBtn));
}

// Shared result loop for anti-bot moderation actions: the response state maps
// to the same success/noop/pending vocabulary as the player toggles. Returns
// whether the action is confirmed as done.
async function runAntiBotAction(action, request, ip) {
    try {
        const data = await request();
        const state = data.state || (data.success ? 'success' : 'failed');

        if (state === 'success') {
            showToast('success', I18n.t(action === 'ban' ? 'msg.banSuccess' : 'msg.unbanSuccess', {ip: ip}));
            return true;
        }
        if (state === 'noop') {
            showToast('info', I18n.t(action === 'ban' ? 'msg.banNoop' : 'msg.unbanNotFound', {ip: ip}));
            return false;
        }
        if (state === 'pending') {
            showToast('warning', I18n.t('msg.actionPending', {ip: ip}));
            return false;
        }
        showToast('warning', antiBotErrorMessage(action, {message: data.error, reason: data.reason}));
        return false;
    } catch (error) {
        if (action === 'unban' && error.status === 404) {
            showToast('warning', I18n.t('msg.unbanNotFound', {ip: ip}));
        } else {
            showToast('error', antiBotErrorMessage(action, error));
        }
        return false;
    }
}

function antiBotErrorMessage(action, error) {
    if (error && error.reason === 'trusted') {
        return I18n.t('msg.reason.trustedAddress');
    }
    if (error && error.reason === 'anti-bot-disabled') {
        return I18n.t('msg.reason.antiBotDisabled');
    }
    if (error && error.reason === 'ban-list-full') {
        return I18n.t('msg.reason.banListFull');
    }
    return I18n.t(action === 'ban' ? 'msg.banFailed' : 'msg.unbanFailed',
        {error: (error && error.message) || ''});
}

// Same literal rule as the server: a hostname would be resolved over DNS.
const IPV4_PATTERN = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/;

function isIpLiteral(value) {
    if (value.indexOf(':') >= 0) {
        // IPv6 literals are validated by the server; only reject the obvious
        // mistakes here so the operator gets an answer before the round trip.
        return /^[0-9a-fA-F:.]+$/.test(value) && value.split(':').length > 2;
    }
    const match = IPV4_PATTERN.exec(value);
    if (!match) {
        return false;
    }
    for (let i = 1; i <= 4; i++) {
        if (Number(match[i]) > 255) {
            return false;
        }
    }
    return true;
}

function setFieldError(input, errorEl, message) {
    if (!input || !errorEl) {
        return;
    }
    errorEl.textContent = message || '';
    input.classList.toggle('has-error', Boolean(message));
    if (message) {
        input.setAttribute('aria-invalid', 'true');
    } else {
        input.removeAttribute('aria-invalid');
    }
}

// The operator types a duration in the unit that reads best; the server wants
// seconds. The preset buttons pick the largest unit that divides exactly.
const BAN_UNIT_FACTORS = [1, 60, 3600, 86400];

function durationUnitFactor() {
    return Number(banDurationUnit ? banDurationUnit.value : 1) || 1;
}

function durationSeconds() {
    const value = Number.parseFloat(banDurationInput.value);
    return Number.isFinite(value) ? Math.round(value * durationUnitFactor()) : NaN;
}

function syncPresets() {
    const seconds = durationSeconds();
    banPresets.forEach(preset => {
        preset.setAttribute('aria-pressed',
            Number(preset.dataset.seconds) === seconds ? 'true' : 'false');
    });
}

banPresets.forEach(preset => {
    preset.addEventListener('click', () => {
        const seconds = Number(preset.dataset.seconds);
        const factor = BAN_UNIT_FACTORS.slice().reverse()
            .find(unit => seconds % unit === 0) || 1;
        banDurationInput.value = String(seconds / factor);
        if (banDurationUnit) {
            // Setting .value does not fire change, and the enhanced select keeps
            // its own copy of the label: announce the switch so both follow.
            banDurationUnit.value = String(factor);
            banDurationUnit.dispatchEvent(new Event('change', {bubbles: true}));
        }
        setFieldError(banDurationInput, banDurationError, '');
        syncPresets();
    });
});

function handleDurationChange() {
    setFieldError(banDurationInput, banDurationError, '');
    syncPresets();
}

banDurationInput.addEventListener('input', handleDurationChange);
if (banDurationUnit) {
    banDurationUnit.addEventListener('change', handleDurationChange);
}

banIpInput.addEventListener('input', () => setFieldError(banIpInput, banIpError, ''));

// Enter submits from the single-line fields. The reason box takes newlines, so
// it submits with Ctrl+Enter instead.
[banIpInput, banDurationInput].forEach(input => {
    input.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
            e.preventDefault();
            banBtn.click();
        }
    });
});

if (banReasonInput) {
    banReasonInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) {
            e.preventDefault();
            banBtn.click();
        }
    });
}

if (banForm) {
    banForm.addEventListener('submit', (e) => {
        e.preventDefault();
        banBtn.click();
    });
}

const MIN_BAN_SECONDS = 1;
const MAX_BAN_SECONDS = 2592000; // 30 days, same limit as the server

function readBanRequest() {
    const ip = banIpInput.value.trim();
    const rawDuration = Number.parseFloat(banDurationInput.value);
    const duration = durationSeconds();
    const reason = banReasonInput.value.trim();
    let valid = true;

    if (!ip) {
        setFieldError(banIpInput, banIpError, I18n.t('msg.enterIp'));
        valid = false;
    } else if (!isIpLiteral(ip)) {
        setFieldError(banIpInput, banIpError, I18n.t('msg.invalidIp'));
        valid = false;
    } else {
        setFieldError(banIpInput, banIpError, '');
    }

    // The limits are in seconds no matter which unit is picked; a value that
    // does not fit the chosen unit exactly is rounded to whole seconds first.
    if (!Number.isFinite(rawDuration) || rawDuration <= 0
            || duration < MIN_BAN_SECONDS || duration > MAX_BAN_SECONDS) {
        setFieldError(banDurationInput, banDurationError,
            I18n.t('msg.invalidDuration', {min: MIN_BAN_SECONDS, max: MAX_BAN_SECONDS}));
        valid = false;
    } else {
        setFieldError(banDurationInput, banDurationError, '');
    }

    if (!valid) {
        const firstInvalid = banForm.querySelector('[aria-invalid="true"]');
        if (firstInvalid) {
            firstInvalid.focus();
        }
        return null;
    }
    return {ip, duration, reason};
}

banBtn.addEventListener('click', () => {
    const request = readBanRequest();
    if (!request) {
        return;
    }

    // Confirm in the unit the operator typed, not in raw seconds. The unit
    // names have singular forms, so "1 day" does not read as "1 days".
    const unitFactor = durationUnitFactor();
    const singularKeys = {
        1: 'antibot.ban.unit.second',
        60: 'antibot.ban.unit.minute',
        3600: 'antibot.ban.unit.hour',
        86400: 'antibot.ban.unit.day'
    };
    const typedValue = Number.parseFloat(banDurationInput.value);
    const pluralLabel = banDurationUnit && banDurationUnit.selectedOptions[0]
        ? banDurationUnit.selectedOptions[0].label
        : I18n.t('antibot.ban.unit.seconds');
    const unitLabel = typedValue === 1 && singularKeys[unitFactor]
        ? I18n.t(singularKeys[unitFactor])
        : pluralLabel;
    const durationText = `${banDurationInput.value.trim()} ${unitLabel}`.trim();

    showConfirm(I18n.t('msg.banConfirmFor', {ip: request.ip, duration: durationText}), async () => {
        const done = await runAntiBotAction('ban', () => api('/antibot/ban', {
            method: 'POST',
            body: JSON.stringify(request)
        }), request.ip);
        if (done) {
            banIpInput.value = '';
            banReasonInput.value = '';
        }
        loadBans();
        loadAntiBotStats();
    }, I18n.t('msg.banConfirmDetail'));
});

async function loadAntiBotStats() {
    try {
        const stats = await api('/antibot/stats');
        renderProtectionState(stats.enabled);
    } catch (error) {
        console.error('Failed to load anti-bot stats:', error);
        markStale();
    }
}

// Protection state is a fact about the config, not a health check: it says
// whether bans can take effect at all.
function renderProtectionState(enabled) {
    if (!protectionState) {
        return;
    }
    protectionState.textContent = I18n.t(enabled ? 'antibot.protection.on' : 'antibot.protection.off');
    protectionState.dataset.state = enabled ? 'on' : 'off';
    if (protectionHint) {
        protectionHint.textContent = I18n.t(enabled ? 'antibot.protection.onHint' : 'antibot.protection.offHint');
    }
}

async function loadBans() {
    const requestId = ++bansRequestId;
    try {
        if (!listState.bans.attempted) {
            showListLoading(bansTbody, bansTable, 5, [bansEmpty, bansError]);
        }
        const bans = await api('/antibot/bans');
        if (requestId !== bansRequestId) {
            return;
        }
        bansData = bans;
        renderWithStableViewport(renderBans);
        // Visibility is settled here, not only in the renderer: a renderer that
        // skips an unchanged list must not leave a previous error state behind.
        bansTable.hidden = bansData.length === 0;
        setPanelVisible(bansEmpty, bansData.length === 0);
        setPanelVisible(bansError, false);
        listState.bans.attempted = true;
        listState.bans.failed = false;
        clearStale();
    } catch (error) {
        if (requestId !== bansRequestId) {
            return;
        }
        console.error('Failed to load bans:', error);
        clearSkeletonRows(bansTbody);
        markStale();
        if (!hasDataRows(bansTbody)) {
            bansTable.hidden = true;
            setPanelVisible(bansEmpty, false);
            setPanelVisible(bansError, true);
        }
        listState.bans.attempted = true;
        listState.bans.failed = true;
    }
}

function renderBans() {
    // Refreshed on every countdown tick, and only the remaining time changes
    // between ticks. Rebuilding the rows would replace the unban button under
    // the operator's pointer, so an unchanged ban list only updates that cell.
    const signature = JSON.stringify(bansData.map(ban => [ban.ip, ban.source, ban.reason]));
    if (signature === lastBansRenderSignature) {
        bansData.forEach(ban => {
            const row = Array.from(bansTbody.children).find(candidate => candidate.dataset.ip === ban.ip);
            const cell = row ? row.querySelector('.ban-remaining') : null;
            if (cell) {
                cell.textContent = formatDuration(ban.remainingMs);
            }
        });
        return;
    }
    lastBansRenderSignature = signature;

    renderBanCounts();

    if (bansData.length === 0) {
        bansTbody.innerHTML = '';
        bansTable.hidden = true;
        setPanelVisible(bansEmpty, true);
        return;
    }

    bansTable.hidden = false;
    setPanelVisible(bansEmpty, false);
    bansTbody.innerHTML = bansData.map(ban => `
        <tr data-ip="${escapeHtml(ban.ip)}">
            <td data-label="${htmlText('antibot.bans.col.ip')}" class="mono">${escapeHtml(ban.ip)}</td>
            <td data-label="${htmlText('antibot.bans.col.remaining')}" class="ban-remaining">${escapeHtml(formatDuration(ban.remainingMs))}</td>
            <td data-label="${htmlText('antibot.bans.col.reason')}">${escapeHtml(banReasonText(ban))}</td>
            <td data-label="${htmlText('antibot.bans.col.source')}">${escapeHtml(banSourceText(ban))}</td>
            <td data-label="${htmlText('antibot.bans.col.actions')}">
                <button class="btn-action btn-success btn-unban" data-ip="${escapeHtml(ban.ip)}" aria-label="${htmlText('action.unban.aria', {ip: ban.ip})}">${htmlText('antibot.bans.action.unban')}</button>
            </td>
        </tr>
    `).join('');

    bansTbody.querySelectorAll('.btn-unban').forEach(btn => {
        btn.addEventListener('click', () => {
            const ip = btn.dataset.ip;
            const rowIndex = rowIndexOf(bansTbody, 'ip', ip);
            showConfirm(I18n.t('msg.unbanConfirm', {ip: ip}), async () => {
                await runAntiBotAction('unban', () =>
                    api(`/antibot/ban/${encodeURIComponent(ip)}`, { method: 'DELETE' }), ip);
                await loadBans();
                loadAntiBotStats();
                focusRowAt(bansTbody, rowIndex);
            });
        });
    });
}

// All three numbers come from the ban list, which the server cleans of expired
// entries before answering. The stats endpoint reports the raw map size, so an
// expired-but-not-yet-cleaned ban would show as "banned" next to an empty list.
function renderBanCounts() {
    if (!banCount || !banAutoCount || !banPanelCount) {
        return;
    }
    banCount.textContent = String(bansData.length);
    banAutoCount.textContent = String(bansData.filter(ban => ban.source === 'auto').length);
    banPanelCount.textContent = String(bansData.filter(ban => ban.source === 'panel').length);
}

// Operator notes render as plain text; the automatic rate-limit reason shows
// as a localized label instead of its internal code.
function banReasonText(ban) {
    if (ban.source === 'auto' && ban.reason === 'rate-limit') {
        return I18n.t('antibot.bans.reason.rateLimit');
    }
    return ban.reason || '-';
}

function banSourceText(ban) {
    if (ban.source === 'auto') {
        return I18n.t('antibot.bans.source.auto');
    }
    if (ban.source === 'panel') {
        return I18n.t('antibot.bans.source.panel');
    }
    return ban.source || '-';
}

// ── Modal ──────────────────────────────────────────
let currentConfirmCallback = null;
let modalReturnFocus = null;
let activeModal = null;

// Keeps Tab inside the open dialog (or the open sidebar) and puts the keyboard
// position back on the control that opened it.
document.addEventListener('keydown', (e) => {
    if (e.key !== 'Tab') {
        return;
    }
    const container = activeModal
        || (sidebar && sidebar.classList.contains('open') ? sidebar : null);
    if (!container) {
        return;
    }
    const focusable = Array.from(container.querySelectorAll(
        'button:not([disabled]), input:not([disabled]), [href], [tabindex]:not([tabindex="-1"])'))
        .filter(el => el.getClientRects().length > 0);
    if (focusable.length === 0) {
        return;
    }
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (e.shiftKey && document.activeElement === first) {
        e.preventDefault();
        last.focus();
    } else if (!e.shiftKey && document.activeElement === last) {
        e.preventDefault();
        first.focus();
    }
});

function openModal(modal, focusEl) {
    modalReturnFocus = document.activeElement;
    activeModal = modal;
    modal.classList.add('active');
    document.body.classList.add('has-overlay');
    if (focusEl) {
        focusEl.focus({ preventScroll: true });
    }
}

function closeActiveModal(modal) {
    modal.classList.remove('active');
    document.body.classList.remove('has-overlay');
    activeModal = null;
    if (modalReturnFocus && typeof modalReturnFocus.focus === 'function') {
        modalReturnFocus.focus({ preventScroll: true });
    }
    modalReturnFocus = null;
}

function showConfirm(message, onConfirm, detail) {
    confirmMessage.textContent = message;
    if (confirmDetail) {
        confirmDetail.textContent = detail || '';
        confirmDetail.hidden = !detail;
    }
    currentConfirmCallback = onConfirm;
    // Cancel takes the focus: the destructive button should never be the one
    // a stray Enter or Space hits.
    openModal(confirmModal, confirmNo);
}

function closeModal() {
    currentConfirmCallback = null;
    closeActiveModal(confirmModal);
}

confirmYes.addEventListener('click', () => {
    if (currentConfirmCallback) {
        const cb = currentConfirmCallback;
        closeModal();
        cb();
    }
});

confirmNo.addEventListener('click', closeModal);

// ====== Panel token rotation ======
rotateTokenBtn.addEventListener('click', requestTokenRotation);
const sideRotateTokenBtn = document.getElementById('side-rotate-token-btn');
if (sideRotateTokenBtn) {
    sideRotateTokenBtn.addEventListener('click', requestTokenRotation);
}

function requestTokenRotation() {
    showConfirm(I18n.t('msg.rotateConfirm'), async () => {
        if (rotatingToken) return;
        rotatingToken = true;
        try {
            const data = await api('/token/rotate', { method: 'POST' });
            // Switch to the new token before showing it: the old one is
            // already invalid, so background polls must not 401 this tab.
            token = data.token;
            try {
                localStorage.setItem('flp-token', token);
            } catch {
                // The server has committed the rotation. Always show the new token.
                showToast('error', I18n.t('msg.reason.storageUnavailable'));
            }
            showTokenModal(data.token);
        } catch (error) {
            if (error.status === 409) {
                showToast('error', I18n.t('msg.rotateSuperseded'));
            } else {
                showToast('error', I18n.t('msg.rotateFailed', {error: error.message}));
            }
        } finally {
            rotatingToken = false;
        }
    });
}

function showTokenModal(newToken) {
    tokenValue.value = newToken;
    tokenCopyBtn.textContent = I18n.t('rotate.copy');
    openModal(tokenModal, tokenValue);
    tokenValue.select();
}

function closeTokenModal() {
    closeActiveModal(tokenModal);
}

tokenCopyBtn.addEventListener('click', async () => {
    try {
        await navigator.clipboard.writeText(tokenValue.value);
        tokenCopyBtn.textContent = I18n.t('rotate.copied');
    } catch (error) {
        // clipboard access can be denied - the value stays selectable
        tokenValue.select();
    }
});

tokenDoneBtn.addEventListener('click', closeTokenModal);

// Click backdrop to dismiss. The token dialog stays: it shows a value that is
// shown exactly once, so it is only closed by the explicit button.
confirmModal.querySelector('.modal-backdrop').addEventListener('click', closeModal);

// ── Utility ────────────────────────────────────────
function htmlText(key, params) {
    return escapeHtml(I18n.t(key, params));
}

function escapeHtml(text) {
    if (!text) return '';
    // Escape &, <, > and both quote styles: values are also interpolated into
    // HTML attributes, and the innerHTML trick does not escape quotes.
    return String(text)
        .replace(/&/g, '&amp;')
        .replace(/</g, '&lt;')
        .replace(/>/g, '&gt;')
        .replace(/\"/g, '&quot;')
        .replace(/'/g, '&#39;');
}

function getLoginTypeBadge(type) {
    switch (type) {
        case 'premium':  return `<span class="badge badge-premium">${htmlText('type.premium')}</span>`;
        case 'cracked':  return `<span class="badge badge-cracked">${htmlText('type.cracked')}</span>`;
        case 'bedrock':  return `<span class="badge badge-bedrock">${htmlText('type.bedrock')}</span>`;
        default:         return `<span class="badge badge-unknown">${htmlText('msg.unknown')}</span>`;
    }
}

function getFloodgateBadge(state) {
    switch (state) {
        case 'FALSE':  return `<span class="badge badge-java">${htmlText('floodgate.java')}</span>`;
        case 'TRUE':   return `<span class="badge badge-bedrock">${htmlText('floodgate.bedrock')}</span>`;
        case 'LINKED': return `<span class="badge badge-bedrock">${htmlText('floodgate.linked')}</span>`;
        default:       return `<span class="badge badge-unknown">${htmlText('floodgate.unknown')}</span>`;
    }
}

function formatDate(instant) {
    if (!instant) return '—';
    return new Date(instant).toLocaleString();
}

function formatDuration(ms) {
    // Missing/NaN inputs would render "NaNd 5h" style garbage
    if (ms === undefined || ms === null || Number.isNaN(Number(ms))) return '—';
    if (ms <= 0) return I18n.t('msg.expired');
    const seconds = Math.floor(ms / 1000);
    const minutes = Math.floor(seconds / 60);
    const hours = Math.floor(minutes / 60);
    if (hours > 0) return I18n.t('duration.hours', {h: hours, m: minutes % 60});
    if (minutes > 0) return I18n.t('duration.minutes', {m: minutes});
    return I18n.t('duration.seconds', {s: seconds});
}
