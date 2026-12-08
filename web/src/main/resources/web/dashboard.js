// FastLoginPlus — Dashboard v2
// Improvements: toast notifications, skeleton loaders, debounced search, row flash

// ── State ──────────────────────────────────────────
// Only the real token is accepted. Old demo sessions are cleaned once so a
// stale demo marker can never keep the dashboard open.
let token = localStorage.getItem('flp-token') || '';
const LEGACY_DEMO_KEY = 'flp-' + 'demo';
if (sessionStorage.getItem(LEGACY_DEMO_KEY) === '1' || sessionStorage.getItem('flp-token')) {
    sessionStorage.removeItem(LEGACY_DEMO_KEY);
    sessionStorage.removeItem('flp-token');
}

if (!token) {
    location.href = 'index.html';
}

// Names with a toggle request in flight; prevents double-submits and lets
// renderers disable the targeted buttons until the request settles.
const pendingToggleNames = new Set();

let currentTab = 'online';
let onlinePlayers = [];
let playersData = { players: [], total: 0, page: 1, size: 20, totalPages: 1 };
let bansData = [];
let statusRefreshInterval = null;
// Adaptive status polling (backoff after 429/5xx)
const STATUS_POLL_BASE_MS = 30000;
const STATUS_POLL_MAX_MS = 300000;
let statusPollMs = STATUS_POLL_BASE_MS;
let statusPollFailures = 0;
let lastOnlineSnapshot = '';
let searchDebounceTimer = null;
let isConnected = true;
let connectionCheckFailures = 0;
const MAX_FAILURES = 3; // Show disconnect after 3 consecutive failures

// ── Countdown Timer ──────────────────────────────
let countdownTimer = null;
let countdownSeconds = 3;

function startCountdown() {
    stopCountdown();
    countdownSeconds = 3;
    updateTimerDisplay();
    countdownTimer = setInterval(() => {
        countdownSeconds--;
        if (countdownSeconds <= 0) {
            statusInfo.setAttribute('data-timer', 'R');
            // Trigger actual data refresh for current tab
            if (currentTab === 'online') loadOnlinePlayers();
            else if (currentTab === 'antibot') { loadAntiBotStats(); loadBans(); }
            countdownSeconds = 3;
            setTimeout(() => {
                if (countdownTimer) updateTimerDisplay();
            }, 500);
        } else {
            updateTimerDisplay();
        }
    }, 1000);
}

function stopCountdown() {
    if (countdownTimer) {
        clearInterval(countdownTimer);
        countdownTimer = null;
    }
}

function updateTimerDisplay() {
    if (statusInfo) {
        statusInfo.setAttribute('data-timer', String(countdownSeconds));
    }
}

// ── Toast System ───────────────────────────────────
function showToast(type, message, duration) {
    const container = document.getElementById('toast-container');
    if (!container) return;

    duration = duration || (type === 'success' ? 3000 : 5000);

    const icons = {
        success: '<svg width="20" height="20" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5"><path d="M16 6L8 14L4 10"/></svg>',
        error:   '<svg width="20" height="20" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5"><circle cx="10" cy="10" r="7"/><path d="M7 7l6 6M13 7l-6 6"/></svg>',
        warning: '<svg width="20" height="20" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5"><path d="M10 2L2 18h16L10 2z"/><path d="M10 8v4M10 14.5v1"/></svg>',
        info:    '<svg width="20" height="20" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5"><circle cx="10" cy="10" r="7"/><path d="M10 6v5M10 13.5v1"/></svg>'
    };

    const toast = document.createElement('div');
    toast.className = `toast toast-${type}`;
    toast.innerHTML = `
        <div class="toast-icon">${icons[type] || icons.info}</div>
        <div class="toast-body">
            <div class="toast-message">${escapeHtml(message)}</div>
        </div>
        <button class="toast-close" aria-label="Close notification">
            <svg width="14" height="14" viewBox="0 0 14 14" fill="none" stroke="currentColor" stroke-width="1.5">
                <path d="M3 3l8 8M11 3l-8 8"/>
            </svg>
        </button>
    `;

    container.appendChild(toast);

    const closeBtn = toast.querySelector('.toast-close');
    let timer;

    const remove = () => {
        clearTimeout(timer);
        toast.classList.add('removing');
        setTimeout(() => {
            if (toast.parentNode) toast.parentNode.removeChild(toast);
        }, 200);
    };

    closeBtn.addEventListener('click', remove);
    timer = setTimeout(remove, duration);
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

function hideTableSkeleton(tbody) {
    tbody.innerHTML = '';
}

// ── API Helper ─────────────────────────────────────
async function api(endpoint, options = {}) {
    const headers = {
        'Content-Type': 'application/json',
        'Authorization': `Bearer ${token}`
    };

    try {
        const response = await fetch(`/api${endpoint}`, { ...options, headers });

        if (!response.ok) {
            // Judge the logout by the HTTP status code, not by a body.error
            // string - the endpoint JSON may overwrite the body and the error
            // format is an implementation detail
            if (response.status === 401) {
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
    }
}

// ── Connection Status ──────────────────────────────
function updateConnectionStatus(connected) {
    const overlayEl = document.getElementById('disconnect-overlay');

    if (connected) {
        connectionCheckFailures = 0;
        if (!isConnected) {
            isConnected = true;
            if (overlayEl) {
                overlayEl.style.display = 'none';
            }
            showToast('success', I18n.t('msg.connectionRestored'));
            startCountdown();
        }
    } else {
        isConnected = false;
        stopCountdown();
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
        reconnectBtn.textContent = I18n.t('disconnect.reconnecting');
    }

    // Try to load status
    loadStatus().then(() => {
        if (reconnectBtn) {
            reconnectBtn.disabled = false;
            reconnectBtn.textContent = I18n.t('disconnect.reconnect');
        }
        // Reload current tab data
        switchTab(currentTab);
    }).catch(() => {
        if (reconnectBtn) {
            reconnectBtn.disabled = false;
            reconnectBtn.textContent = I18n.t('disconnect.reconnect');
        }
        showToast('error', I18n.t('msg.reconnectFailed'));
    });
}

// ── DOM Elements ───────────────────────────────────
const statusInfo = document.getElementById('status-info');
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
const onlineTbody = document.getElementById('online-tbody');
const onlineEmpty = document.getElementById('online-empty');

// Players tab
const searchInput = document.getElementById('search-input');
const searchBtn = document.getElementById('search-btn');
const resetSearchBtn = document.getElementById('reset-search-btn');
const playersTbody = document.getElementById('players-tbody');
const prevPageBtn = document.getElementById('prev-page-btn');
const nextPageBtn = document.getElementById('next-page-btn');
const pageInfo = document.getElementById('page-info');

// Anti-bot tab
const banCount = document.getElementById('ban-count');
const banIpInput = document.getElementById('ban-ip-input');
const banDurationInput = document.getElementById('ban-duration-input');
const banReasonInput = document.getElementById('ban-reason-input');
const banBtn = document.getElementById('ban-btn');
const refreshBansBtn = document.getElementById('refresh-bans-btn');
const bansTbody = document.getElementById('bans-tbody');
const bansEmpty = document.getElementById('bans-empty');

// Modal
const confirmModal = document.getElementById('confirm-modal');
const confirmMessage = document.getElementById('confirm-message');
const confirmYes = document.getElementById('confirm-yes');
const confirmNo = document.getElementById('confirm-no');

// Token rotation modal
const rotateTokenBtn = document.getElementById('rotate-token-btn');
const tokenModal = document.getElementById('token-modal');
const tokenValue = document.getElementById('token-value');
const tokenCopyBtn = document.getElementById('token-copy-btn');
const tokenDoneBtn = document.getElementById('token-done-btn');

// ── Init ───────────────────────────────────────────
(async () => {
    await I18n.init();

    // Language selector
    const langSelect = document.getElementById('lang-select');
    if (langSelect) {
        langSelect.value = I18n.getLang();
        langSelect.addEventListener('change', () => I18n.switchLang(langSelect.value));
    }

    // Escape key closes modal
    document.addEventListener('keydown', (e) => {
        if (e.key === 'Escape' && confirmModal.classList.contains('active')) {
            closeModal();
        }
        if (e.key === 'Escape' && tokenModal.classList.contains('active')) {
            closeTokenModal();
        }
    });

    // Reconnect button
    if (reconnectBtn) {
        reconnectBtn.addEventListener('click', attemptReconnect);
    }

    loadStatus().catch(() => {/* failure handled by the poller */});
    // Restore saved tab, default to 'online'
    const savedTab = localStorage.getItem('flp-tab') || 'online';
    switchTab(savedTab);
    startCountdown();

    // Adaptive polling - a fixed 30s interval kept hammering a
    // rate-limited (429) or degraded server, flashing the disconnect overlay
    statusRefreshInterval = setInterval(pollStatusWithBackoff, statusPollMs);
})();

async function pollStatusWithBackoff() {
    try {
        await loadStatus();
        statusPollFailures = 0;
        statusPollMs = STATUS_POLL_BASE_MS;
    } catch (error) {
        statusPollFailures++;
        // 429 backs off faster and further than other errors
        const factor = error && String(error.message).includes('Too many requests') ? 2 : 1.5;
        statusPollMs = Math.min(STATUS_POLL_MAX_MS, Math.round(statusPollMs * factor));
    } finally {
        clearInterval(statusRefreshInterval);
        statusRefreshInterval = setInterval(pollStatusWithBackoff, statusPollMs);
    }
}

// ── Logout ─────────────────────────────────────────
function logout() {
    stopCountdown();
    if (statusRefreshInterval) clearInterval(statusRefreshInterval);
    // Only clear the stored token when it is still the one this tab was
    // signed in with: after a rotation another tab may already hold the new
    // token and signing out here must not drop it.
    if (localStorage.getItem('flp-token') === token) {
        localStorage.removeItem('flp-token');
    }
    localStorage.removeItem('flp-tab');
    // Clear the removed demo session keys as well, so an old tab cannot keep
    // a stale demo marker around.
    sessionStorage.removeItem(LEGACY_DEMO_KEY);
    sessionStorage.removeItem('flp-token');
    location.href = 'index.html';
}

logoutBtn.addEventListener('click', logout);

// ── Sidebar (mobile) ───────────────────────────────
function openSidebar() {
    if (sidebar) sidebar.classList.add('open');
    if (sidebarOverlay) sidebarOverlay.classList.add('active');
}

function closeSidebar() {
    if (sidebar) sidebar.classList.remove('open');
    if (sidebarOverlay) sidebarOverlay.classList.remove('active');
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

function switchTab(tabName) {
    currentTab = tabName;
    localStorage.setItem('flp-tab', tabName);
    tabs.forEach(t => {
        t.classList.toggle('active', t.dataset.tab === tabName);
        t.setAttribute('aria-selected', t.dataset.tab === tabName);
    });
    tabContents.forEach(tc => tc.classList.toggle('active', tc.id === `tab-${tabName}`));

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
        if (isConnected) {
            statusInfo.setAttribute('data-timer', String(countdownSeconds));
            // The online list covers this server in standalone mode and the
            // whole proxy network in proxy mode.
            const scope = status.scope === 'proxy' ? I18n.t('scope.proxy') : I18n.t('scope.server');
            statusInfo.textContent = `v${status.version} | ${status.databaseType} | ${scope}`
                + ` | ${I18n.t('header.status.online')} ${status.onlinePlayers}`;
        }
    } catch (error) {
        console.error('Failed to load status:', error);
        // Directly mark as disconnected — don't rely on api()'s 3-failure counter
        // because the error may be HTTP 500 (not TypeError) or we may be on a tab
        // whose countdown timer doesn't trigger API calls.
        updateConnectionStatus(false);
        throw error;
    }
}

// ── Online Players ─────────────────────────────────
refreshOnlineBtn.addEventListener('click', loadOnlinePlayers);

async function loadOnlinePlayers() {
    try {
        onlinePlayers = await api('/online');
        renderOnlinePlayers();

        // Detect player list changes → refresh players database
        const snapshot = onlinePlayers.map(p => p.name).sort().join(',');
        if (snapshot !== lastOnlineSnapshot) {
            lastOnlineSnapshot = snapshot;
            loadPlayers();
        }
    } catch (error) {
        console.error('Failed to load online players:', error);
    }
}

function renderOnlinePlayers() {
    onlineCount.textContent = I18n.t('online.count', {count: onlinePlayers.length});

    if (onlinePlayers.length === 0) {
        onlineTbody.innerHTML = '';
        onlineEmpty.style.display = 'block';
        return;
    }

    onlineEmpty.style.display = 'none';
    onlineTbody.innerHTML = onlinePlayers.map(player => {
        const isBedrock = player.type === 'bedrock';
        return `
        <tr>
            <td data-label="${I18n.t('online.col.name')}">${escapeHtml(player.name)}</td>
            <td data-label="${I18n.t('online.col.uuid')}"><code class="mono">${escapeHtml(player.uuid || '—')}</code></td>
            <td data-label="${I18n.t('online.col.mode')}">${getLoginTypeBadge(player.type)}</td>
            <td data-label="${I18n.t('online.col.client')}">${isBedrock ? `<span class="badge badge-bedrock">${I18n.t('floodgate.bedrock')}</span>` : `<span class="badge badge-java">${I18n.t('floodgate.java')}</span>`}</td>
            <td data-label="${I18n.t('online.col.ip')}" class="mono">${escapeHtml(player.lastIp || '-')}</td>
            <td data-label="${I18n.t('online.col.actions')}">${getOnlineActions(player)}</td>
        </tr>`;
    }).join('');

    onlineTbody.querySelectorAll('.btn-action').forEach(btn => {
        btn.addEventListener('click', () =>
            handleOnlineAction(btn.dataset.action, btn.dataset.name, btn));
    });
}

function getOnlineActions(player) {
    switch (player.type) {
        case 'premium':
            return `<button class="btn-action btn-warning" data-action="cracked" data-name="${escapeHtml(player.name)}">${I18n.t('online.action.switchCracked')}</button>`;
        case 'cracked':
            return `<span class="btn-group"><button class="btn-action btn-danger-action" data-action="delete" data-name="${escapeHtml(player.name)}">${I18n.t('online.action.delete')}</button><button class="btn-action btn-success" data-action="premium" data-name="${escapeHtml(player.name)}">${I18n.t('online.action.switchPremium')}</button></span>`;
        default:
            return '—';
    }
}

async function handleOnlineAction(action, name, button) {
    if (action === 'delete') {
        showConfirm(I18n.t('msg.deleteConfirm', {name}), async () => {
            try {
                await api(`/players/${encodeURIComponent(name)}`, { method: 'DELETE' });
                showToast('success', I18n.t('msg.deleteSuccess', {name: name}));
                loadOnlinePlayers();
            } catch (error) {
                showToast('error', I18n.t('msg.deleteFailed', {error: error.message}));
            }
        });
    } else {
        await handlePremiumToggle(action, name, loadOnlinePlayers, button);
    }
}

// Shared premium/cracked toggle handling for both list views.
async function handlePremiumToggle(targetMode, name, refresh, button) {
    const key = name.toLowerCase();
    if (pendingToggleNames.has(key)) {
        return;
    }
    pendingToggleNames.add(key);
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
searchBtn.addEventListener('click', () => { playersData.page = 1; loadPlayers(); });
resetSearchBtn.addEventListener('click', () => { searchInput.value = ''; playersData.page = 1; loadPlayers(); });

// Debounced search on input
searchInput.addEventListener('input', () => {
    clearTimeout(searchDebounceTimer);
    const query = searchInput.value.trim();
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

// Stale-response guard - concurrent player searches previously raced and the
// slowest (not the newest) response won
let playersRequestId = 0;

async function loadPlayers() {
    const requestId = ++playersRequestId;
    try {
        showTableSkeleton(playersTbody, 7);

        const query = searchInput.value.trim();
        let endpoint = `/players?page=${playersData.page}&size=${playersData.size}`;
        if (query) endpoint += `&q=${encodeURIComponent(query)}`;
        playersData = await api(endpoint);

        if (requestId !== playersRequestId) {
            return; // a newer request superseded this one
        }

        hideTableSkeleton(playersTbody);
        renderPlayers();
    } catch (error) {
        if (requestId !== playersRequestId) {
            return;
        }
        hideTableSkeleton(playersTbody);
        showToast('error', I18n.t('msg.loadFailed'));
        console.error('Failed to load players:', error);
    }
}

function renderPlayers() {
    if (playersData.players.length === 0) {
        playersTbody.innerHTML = `<tr><td colspan="7" class="empty-state">${I18n.t('players.empty')}</td></tr>`;
    } else {
        playersTbody.innerHTML = playersData.players.map(player => `
            <tr>
                <td data-label="${I18n.t('players.col.name')}">${escapeHtml(player.name)}</td>
                <td data-label="${I18n.t('players.col.uuid')}"><code class="mono">${escapeHtml(player.displayUuid)}</code></td>
                <td data-label="${I18n.t('players.col.mode')}">${player.premium ? `<span class="badge badge-premium">${I18n.t('badge.premium')}</span>` : `<span class="badge badge-cracked">${I18n.t('badge.cracked')}</span>`}</td>
                <td data-label="${I18n.t('players.col.floodgate')}">${getFloodgateBadge(player.floodgate)}</td>
                <td data-label="${I18n.t('players.col.ip')}" class="mono">${escapeHtml(player.lastIp || '—')}</td>
                <td data-label="${I18n.t('players.col.lastLogin')}">${formatDate(player.lastLogin)}</td>
                <td data-label="${I18n.t('players.col.actions')}">${getPlayerActions(player)}</td>
            </tr>
        `).join('');
    }

    pageInfo.textContent = I18n.t('players.page', {current: playersData.page, total: playersData.totalPages});
    prevPageBtn.disabled = playersData.page <= 1;
    nextPageBtn.disabled = playersData.page >= playersData.totalPages;

    playersTbody.querySelectorAll('.btn-action').forEach(btn => {
        btn.addEventListener('click', () =>
            handlePlayerAction(btn.dataset.action, btn.dataset.name, btn));
    });
}

function getPlayerActions(player) {
    const actions = [];
    if (player.premium) {
        actions.push(`<button class="btn-action btn-warning" data-action="cracked" data-name="${escapeHtml(player.name)}">${I18n.t('players.action.switchCracked')}</button>`);
    } else {
        actions.push(`<button class="btn-action btn-danger-action" data-action="delete" data-name="${escapeHtml(player.name)}">${I18n.t('players.action.delete')}</button>`);
        actions.push(`<button class="btn-action btn-success" data-action="premium" data-name="${escapeHtml(player.name)}">${I18n.t('players.action.switchPremium')}</button>`);
    }
    return actions.length > 1 ? `<span class="btn-group">${actions.join('')}</span>` : actions.join('');
}

async function handlePlayerAction(action, name, button) {
    if (action === 'delete') {
        showConfirm(I18n.t('msg.deleteConfirm', {name}), async () => {
            try {
                await api(`/players/${encodeURIComponent(name)}`, { method: 'DELETE' });
                showToast('success', I18n.t('msg.deleteSuccess', {name: name}));
                loadPlayers();
            } catch (error) {
                showToast('error', I18n.t('msg.deleteFailed', {error: error.message}));
            }
        });
    } else {
        await handlePremiumToggle(action, name, loadPlayers, button);
    }
}

// ── Anti-bot ───────────────────────────────────────
refreshBansBtn.addEventListener('click', loadBans);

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

banBtn.addEventListener('click', () => {
    const ip = banIpInput.value.trim();
    const duration = parseInt(banDurationInput.value) || 300;
    const reason = banReasonInput.value.trim();

    if (!ip) {
        showToast('warning', I18n.t('msg.enterIp'));
        return;
    }

    showConfirm(I18n.t('msg.banConfirm', {ip: ip, duration: duration}), async () => {
        const done = await runAntiBotAction('ban', () => api('/antibot/ban', {
            method: 'POST',
            body: JSON.stringify({ ip, duration, reason })
        }), ip);
        if (done) {
            banIpInput.value = '';
            banDurationInput.value = '';
            banReasonInput.value = '';
        }
        loadBans();
        loadAntiBotStats();
    });
});

async function loadAntiBotStats() {
    try {
        const stats = await api('/antibot/stats');
        banCount.textContent = stats.banCount;
    } catch (error) {
        console.error('Failed to load anti-bot stats:', error);
    }
}

async function loadBans() {
    try {
        bansData = await api('/antibot/bans');
        renderBans();
    } catch (error) {
        console.error('Failed to load bans:', error);
    }
}

function renderBans() {
    if (bansData.length === 0) {
        bansTbody.innerHTML = '';
        bansEmpty.style.display = 'block';
        return;
    }

    bansEmpty.style.display = 'none';
    bansTbody.innerHTML = bansData.map(ban => `
        <tr>
            <td data-label="${I18n.t('antibot.bans.col.ip')}" class="mono">${escapeHtml(ban.ip)}</td>
            <td data-label="${I18n.t('antibot.bans.col.remaining')}">${formatDuration(ban.remainingMs)}</td>
            <td data-label="${I18n.t('antibot.bans.col.reason')}">${banReasonText(ban)}</td>
            <td data-label="${I18n.t('antibot.bans.col.source')}">${banSourceText(ban)}</td>
            <td data-label="${I18n.t('antibot.bans.col.actions')}">
                <button class="btn-action btn-success btn-unban" data-ip="${escapeHtml(ban.ip)}">${I18n.t('antibot.bans.action.unban')}</button>
            </td>
        </tr>
    `).join('');

    bansTbody.querySelectorAll('.btn-unban').forEach(btn => {
        btn.addEventListener('click', () => {
            const ip = btn.dataset.ip;
            showConfirm(I18n.t('msg.unbanConfirm', {ip: ip}), async () => {
                await runAntiBotAction('unban', () =>
                    api(`/antibot/ban/${encodeURIComponent(ip)}`, { method: 'DELETE' }), ip);
                loadBans();
                loadAntiBotStats();
            });
        });
    });
}

// Operator notes render as plain text; the automatic rate-limit reason shows
// as a localized label instead of its internal code.
function banReasonText(ban) {
    if (ban.source === 'auto' && ban.reason === 'rate-limit') {
        return I18n.t('antibot.bans.reason.rateLimit');
    }
    return ban.reason ? escapeHtml(ban.reason) : '-';
}

function banSourceText(ban) {
    if (ban.source === 'auto') {
        return I18n.t('antibot.bans.source.auto');
    }
    if (ban.source === 'panel') {
        return I18n.t('antibot.bans.source.panel');
    }
    return escapeHtml(ban.source || '-');
}

// ── Modal ──────────────────────────────────────────
let currentConfirmCallback = null;

function showConfirm(message, onConfirm) {
    confirmMessage.textContent = message;
    confirmModal.classList.add('active');
    currentConfirmCallback = onConfirm;
    confirmYes.focus();
}

function closeModal() {
    confirmModal.classList.remove('active');
    currentConfirmCallback = null;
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
rotateTokenBtn.addEventListener('click', () => {
    showConfirm(I18n.t('msg.rotateConfirm'), async () => {
        try {
            const data = await api('/token/rotate', { method: 'POST' });
            // Switch to the new token before showing it: the old one is
            // already invalid, so background polls must not 401 this tab.
            token = data.token;
            localStorage.setItem('flp-token', token);
            showTokenModal(data.token);
        } catch (error) {
            if (error.status === 409) {
                showToast('error', I18n.t('msg.rotateSuperseded'));
            } else {
                showToast('error', I18n.t('msg.rotateFailed', {error: error.message}));
            }
        }
    });
});

function showTokenModal(newToken) {
    tokenValue.value = newToken;
    tokenCopyBtn.textContent = I18n.t('rotate.copy');
    tokenModal.classList.add('active');
    tokenValue.focus();
    tokenValue.select();
}

function closeTokenModal() {
    tokenModal.classList.remove('active');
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

// Click backdrop to dismiss
confirmModal.querySelector('.modal-backdrop').addEventListener('click', closeModal);

// ── Utility ────────────────────────────────────────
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
        case 'premium':  return `<span class="badge badge-premium">${I18n.t('type.premium')}</span>`;
        case 'cracked':  return `<span class="badge badge-cracked">${I18n.t('type.cracked')}</span>`;
        case 'bedrock':  return `<span class="badge badge-bedrock">${I18n.t('type.bedrock')}</span>`;
        default:         return `<span class="badge badge-unknown">${I18n.t('msg.unknown')}</span>`;
    }
}

function getFloodgateBadge(state) {
    switch (state) {
        case 'FALSE':  return `<span class="badge badge-java">${I18n.t('floodgate.java')}</span>`;
        case 'TRUE':   return `<span class="badge badge-bedrock">${I18n.t('floodgate.bedrock')}</span>`;
        case 'LINKED': return `<span class="badge badge-bedrock">${I18n.t('floodgate.linked')}</span>`;
        default:       return `<span class="badge badge-unknown">${I18n.t('floodgate.unknown')}</span>`;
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
