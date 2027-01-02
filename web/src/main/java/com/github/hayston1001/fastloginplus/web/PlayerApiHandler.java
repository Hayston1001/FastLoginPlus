/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.web;

import static com.github.hayston1001.fastloginplus.web.JsonUtil.of;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.games647.fastlogin.core.shared.PremiumToggleResult;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.Reason;
import com.github.games647.fastlogin.core.shared.PremiumToggleResult.State;
import com.github.games647.fastlogin.core.storage.SQLStorage;
import com.github.games647.fastlogin.core.storage.StoredProfile;
import com.github.games647.fastlogin.core.storage.StorageUnavailableException;

/**
 * Handler for the player database CRUD API endpoints.
 */
public class PlayerApiHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlayerApiHandler.class);

    // The API waits this long for a platform-side toggle result before it
    // reports 202 pending. Package-private so WebServer can override it in
    // tests without sleeping five seconds.
    static final long TOGGLE_CONFIRM_WAIT_MS = 5000L;

    private static final String RETRY_AFTER_SECONDS = "2";
    private static final String DELETE_PENDING_TOGGLE = "Player has a pending premium toggle";

    private final SQLStorage storage;
    private final PremiumToggleListener toggleListener;
    private final PremiumDeleteListener deleteListener;
    private final long confirmWaitMs;
    private final AuditLog audit;
    private final ScheduledExecutorService toggleScheduler;
    private final PlayerOperationCoordinator coordinator;

    /**
     * Creates a handler without a platform toggle listener.
     *
     * @param storage the storage backend
     */
    public PlayerApiHandler(SQLStorage storage) {
        this(storage, null, TOGGLE_CONFIRM_WAIT_MS, null, null, null,
                new PlayerOperationCoordinator());
    }

    /**
     * Creates a handler with a premium toggle listener for kick-on-toggle support.
     *
     * @param storage        the storage backend
     * @param toggleListener callback invoked after premium status is toggled via the WebUI
     */
    public PlayerApiHandler(SQLStorage storage, PremiumToggleListener toggleListener) {
        this(storage, toggleListener, TOGGLE_CONFIRM_WAIT_MS, null, null, null,
                new PlayerOperationCoordinator());
    }

    /**
     * Creates a handler with an explicit confirmation wait window.
     *
     * @param storage        the storage backend
     * @param toggleListener callback invoked after premium status is toggled via the WebUI
     * @param confirmWaitMs  how long to wait for the platform result
     */
    PlayerApiHandler(SQLStorage storage, PremiumToggleListener toggleListener, long confirmWaitMs) {
        this(storage, toggleListener, confirmWaitMs, null, null, null,
                new PlayerOperationCoordinator());
    }

    PlayerApiHandler(SQLStorage storage, PremiumToggleListener toggleListener, long confirmWaitMs,
                     PremiumDeleteListener deleteListener, AuditLog audit,
                     ScheduledExecutorService toggleScheduler,
                     PlayerOperationCoordinator coordinator) {
        this.storage = storage;
        this.toggleListener = toggleListener;
        this.deleteListener = deleteListener;
        this.confirmWaitMs = confirmWaitMs;
        this.audit = audit;
        this.toggleScheduler = toggleScheduler;
        this.coordinator = coordinator;
    }

    /**
     * Handle GET /api/players request (list with optional search and pagination).
     *
     * @param ctx the panel context
     */
    public void handleList(PanelContext ctx) {
        if (storage == null) {
            ctx.status(503).json(of("error", "No storage backend configured"));
            return;
        }
        try {
            handleListInner(ctx);
        } catch (StorageUnavailableException e) {
            // A storage outage must surface as an error status, not as a 200
            // with an empty (misleading) list
            ctx.status(503).json(of("error", "storage unavailable"));
        }
    }

    private void handleListInner(PanelContext ctx) {
        String query = ctx.queryParam("q");
        int page = parseIntParam(ctx, "page", 1);
        int size = parseIntParam(ctx, "size", 20);

        // Clamp values
        if (page < 1) {
            page = 1;
        }
        if (size < 1) {
            size = 1;
        }
        if (size > 100) {
            size = 100;
        }

        // Compute in long and clamp to the SQL parameter range: page and size
        // are user-controlled and their product can overflow int into a
        // negative OFFSET. Integer.MAX_VALUE cannot match any remaining row,
        // so the queries still return an empty page with the correct total.
        long offsetLong = (page - 1L) * size;
        int offset = (int) Math.min(offsetLong, Integer.MAX_VALUE);

        List<StoredProfile> profiles;
        int total;

        if (query != null && !query.isEmpty()) {
            // Combined search+count: pagination is pushed down to SQL by the
            // storage layer, including offline UUID matches.
            SQLStorage.ProfileSearchResult result = storage.searchProfiles(query, offset, size);
            profiles = result.getProfiles();
            total = result.getTotal();
        } else {
            profiles = storage.loadAllProfiles(offset, size);
            total = storage.countProfiles(null);
        }

        // Convert to explicit DTOs so displayUuid is guaranteed in JSON output
        List<PlayerEntry> players = new ArrayList<>();
        for (StoredProfile p : profiles) {
            players.add(new PlayerEntry(p));
        }

        Map<String, Object> response = new HashMap<>();
        response.put("players", players);
        response.put("total", total);
        response.put("page", page);
        response.put("size", size);
        response.put("totalPages", (int) ((total + (long) size - 1) / size));

        ctx.json(response);
    }

    /**
     * Handle GET /api/players/:name request.
     *
     * @param ctx the panel context
     */
    public void handleGet(PanelContext ctx) {
        String name = readPathName(ctx);
        if (name == null) {
            return;
        }
        if (storage == null) {
            ctx.status(503).json(of("error", "No storage backend configured"));
            return;
        }

        StoredProfile profile;
        try {
            // Strict lookup - unknown names reach the 404 branch (loadProfile()
            // would hand back a fake profile), while a database outage is a 503
            profile = storage.findProfileByName(name);
        } catch (StorageUnavailableException e) {
            ctx.status(503).json(of("error", "storage unavailable"));
            return;
        }

        if (profile == null) {
            ctx.status(404).json(of("error", "Player not found"));
            return;
        }

        // Serialize through the PlayerEntry DTO so internal StoredProfile
        // state (saveLock/rowId/optId) never leaks into JSON
        ctx.json(new PlayerEntry(profile));
    }

    /**
     * Handle PUT /api/players/:name/premium or /api/players/:name/cracked request.
     *
     * <p>When a platform toggle listener is registered, the platform performs
     * the complete toggle operation — the same flow used by the
     * {@code /premium} and {@code /cracked} commands: relay to the proxy
     * (with offline queueing when no player can relay the message) or local
     * database update, toggle event and kick. The WebUI never writes the
     * database directly in that mode. The response waits a bounded time for
     * the platform result and reports 202 pending when it cannot confirm.</p>
     *
     * @param ctx     the panel context
     * @param premium true to set as premium, false to set cracked
     */
    public void handleSetPremium(PanelContext ctx, boolean premium) {
        String name = readPathName(ctx);
        if (name == null) {
            return;
        }

        if (toggleListener != null) {
            handleListenerPath(ctx, name, premium);
            return;
        }

        if (storage == null) {
            // No listener and no database: nothing can perform the toggle.
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.NO_STORAGE));
            return;
        }

        // Fallback for embedders without a platform listener: direct DB write.
        // Run the whole load-modify-save window under the name-level striped
        // lock, same as every other toggle path.
        try {
            Boolean saved = storage.withNameLock(name, () -> {
                StoredProfile lockedProfile = storage.findProfileByName(name);
                if (lockedProfile == null) {
                    // deleted while waiting for the lock
                    return null;
                }
                lockedProfile.setOnlinemodePreferred(premium);

                // When switching to cracked (offline mode), clear the premium UUID
                // so the player uses offline-mode UUID on next login
                if (!premium) {
                    lockedProfile.setId(null);
                }

                // saveQuietly reports SQL failures through its return value
                // instead of swallowing them
                return storage.saveQuietly(lockedProfile);
            });

            if (saved == null) {
                respond(ctx, name, premium, PremiumToggleResult.failed(Reason.NOT_FOUND));
            } else if (!saved) {
                // Never answer success:true for a failed save
                respond(ctx, name, premium, PremiumToggleResult.failed(Reason.SAVE_FAILED));
            } else {
                respond(ctx, name, premium,
                        PremiumToggleResult.success(PremiumToggleResult.Kick.NOT_APPLICABLE));
            }
        } catch (StorageUnavailableException e) {
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
        }
    }

    private void handleListenerPath(PanelContext ctx, String name, boolean premium) {
        PlayerOperationCoordinator.ToggleLease lease = null;
        if (storage != null) {
            // In proxy setups the backend may have no local database (storage is
            // null there); the platform listener — which relays to the proxy — is
            // the authority. Otherwise the strict existence check runs under the
            // same per-name coordinator lock as a panel delete, and the toggle
            // lease blocks a delete until the platform future completes.
            PlayerOperationCoordinator.ToggleLease[] leaseHolder =
                    new PlayerOperationCoordinator.ToggleLease[1];
            boolean[] executed = new boolean[1];
            Supplier<Boolean> check = () -> {
                executed[0] = true;
                coordinator.withNameLock(name, () -> {
                    // Strict lookup so unknown players get a 404 and a platform
                    // toggle can never see a fabricated placeholder for them.
                    StoredProfile profile = storage.findProfileByName(name);
                    if (profile != null) {
                        leaseHolder[0] = coordinator.beginToggle(name);
                    }
                    return null;
                });
                return leaseHolder[0] != null;
            };
            try {
                storage.withNameLock(name, check);
                if (!executed[0]) {
                    // A no-op/stubbed storage lock must not skip the check.
                    check.get();
                }
            } catch (StorageUnavailableException e) {
                respond(ctx, name, premium,
                        PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
                return;
            }
            if (leaseHolder[0] == null) {
                respond(ctx, name, premium, PremiumToggleResult.failed(Reason.NOT_FOUND));
                return;
            }
            lease = leaseHolder[0];
        }
        dispatchListenerToggle(ctx, name, premium, lease);
    }

    private void dispatchListenerToggle(PanelContext ctx, String name, boolean premium,
                                        PlayerOperationCoordinator.ToggleLease lease) {
        CompletableFuture<PremiumToggleResult> future;
        try {
            future = toggleListener.onPremiumToggle(name, premium);
        } catch (RuntimeException e) {
            if (lease != null) {
                lease.end();
            }
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.INTERNAL));
            return;
        }
        if (future == null) {
            if (lease != null) {
                lease.end();
            }
            // Contract violation: without a future there is no result to confirm.
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.INTERNAL));
            return;
        }
        if (lease != null) {
            future.whenComplete((ignored, error) -> lease.end());
        }

        if (future.isDone()) {
            respond(ctx, name, premium, completedResult(future));
            return;
        }

        ScheduledExecutorService scheduler = toggleScheduler;
        if (scheduler == null) {
            // Direct handler use (without WebServer): preserve the bounded
            // blocking wait behavior.
            respond(ctx, name, premium, awaitResult(future));
            return;
        }

        if (!ctx.defer()) {
            return;
        }
        scheduleAsyncResponse(ctx, name, premium, future, scheduler, lease);
    }

    private void scheduleAsyncResponse(PanelContext ctx, String name, boolean premium,
                                       CompletableFuture<PremiumToggleResult> future,
                                       ScheduledExecutorService scheduler,
                                       PlayerOperationCoordinator.ToggleLease lease) {
        CompletableFuture<PremiumToggleResult> outcome = new CompletableFuture<>();
        AtomicReference<ScheduledFuture<?>> timeoutRef = new AtomicReference<>();
        CompletableFuture<Void> logged = outcome.thenAccept(response -> {
            ScheduledFuture<?> timeout = timeoutRef.get();
            if (timeout != null) {
                timeout.cancel(false);
            }
            try {
                recordToggle(name, premium, response);
            } finally {
                ctx.completeDeferred(c -> sendResult(c, name, premium, response));
            }
        });

        try {
            ScheduledFuture<?> timeout = scheduler.schedule(
                    () -> outcome.complete(PremiumToggleResult.pending(Reason.TIMEOUT)),
                    confirmWaitMs, TimeUnit.MILLISECONDS);
            timeoutRef.set(timeout);
            if (outcome.isDone()) {
                timeout.cancel(false);
            }
        } catch (RejectedExecutionException e) {
            ctx.completeDeferred(c -> c.status(503).json(of("error", "Web panel stopped")));
            // The platform may still finish the change after the HTTP server stops.
        }

        future.whenComplete((result, error) -> {
            if (lease != null) {
                lease.end();
            }
            PremiumToggleResult resolved = error == null ? result : mapFailure(unwrap(error));
            PremiumToggleResult actual = resolved == null ? PremiumToggleResult.failed(Reason.INTERNAL) : resolved;
            if (!outcome.complete(actual)) {
                // Preserve pending -> final order even if the two completions race.
                logged.whenComplete((ignored, failure) -> recordToggle(name, premium, actual));
            }
        });
    }

    private PremiumToggleResult awaitResult(CompletableFuture<PremiumToggleResult> future) {
        try {
            PremiumToggleResult result = future.get(confirmWaitMs, TimeUnit.MILLISECONDS);
            return result == null ? PremiumToggleResult.failed(Reason.INTERNAL) : result;
        } catch (TimeoutException e) {
            // The platform is still working. The eventual result is not used for
            // this response; the client can retry and will get NOOP/SUCCESS then.
            return PremiumToggleResult.pending(Reason.TIMEOUT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PremiumToggleResult.failed(Reason.INTERNAL);
        } catch (ExecutionException e) {
            return mapFailure(e.getCause());
        } catch (CancellationException e) {
            return PremiumToggleResult.failed(Reason.INTERNAL);
        }
    }

    private static PremiumToggleResult completedResult(CompletableFuture<PremiumToggleResult> future) {
        try {
            PremiumToggleResult result = future.get();
            return result == null ? PremiumToggleResult.failed(Reason.INTERNAL) : result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PremiumToggleResult.failed(Reason.INTERNAL);
        } catch (ExecutionException e) {
            return mapFailure(e.getCause());
        } catch (CancellationException e) {
            return PremiumToggleResult.failed(Reason.INTERNAL);
        }
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static PremiumToggleResult mapFailure(Throwable cause) {
        Throwable current = unwrap(cause);
        if (current instanceof StorageUnavailableException) {
            return PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE);
        }
        return PremiumToggleResult.failed(Reason.INTERNAL);
    }

    /**
     * Handle DELETE /api/players/:name request.
     *
     * <p>Only allows deletion of non-premium (cracked) players.</p>
     *
     * @param ctx the panel context
     */
    public void handleDelete(PanelContext ctx) {
        String name = readPathName(ctx);
        if (name == null) {
            return;
        }
        if (storage == null) {
            recordDeleteRefused(name, "no-storage");
            ctx.status(503).json(of("error", "No storage backend configured"));
            return;
        }

        // Run the premium-check and the delete under the storage name lock,
        // and coordinate with pending panel toggles under the same per-name
        // operation lock. A platform toggle loaded with placeholder semantics
        // must never run against a row deleted while its request was pending.
        final String[] error = new String[1];
        final StoredProfile[] deletedProfile = new StoredProfile[1];
        try {
            boolean deleted = storage.withNameLock(name, () -> coordinator.withNameLock(name, () -> {
                if (coordinator.isToggleActive(name)) {
                    error[0] = DELETE_PENDING_TOGGLE;
                    return false;
                }
                // Strict lookup - unknown names reach the 404 branch
                StoredProfile profile = storage.findProfileByName(name);

                if (profile == null) {
                    error[0] = "Player not found";
                    return false;
                }

                // Only allow deleting cracked players
                if (profile.isOnlinemodePreferred()) {
                    error[0] = "Cannot delete premium players";
                    return false;
                }

                boolean removed = storage.deleteProfile(name);
                if (!removed) {
                    // Distinguish a concurrent removal from a failed delete
                    StoredProfile after = storage.findProfileByName(name);
                    if (after == null) {
                        error[0] = "Player not found";
                    }
                } else {
                    deletedProfile[0] = profile;
                }
                return removed;
            }));

            if (error[0] != null) {
                recordDeleteRefused(name, deleteRefusalCode(error[0]));
                ctx.status(deleteStatus(error[0])).json(of("error", error[0]));
            } else if (deleted) {
                if (audit != null) {
                    audit.playerDeleteApplied(name);
                }
                notifyDeleted(deletedProfile[0]);
                ctx.json(of("success", true, "name", name));
            } else {
                recordDeleteRefused(name, "delete-failed");
                ctx.status(500).json(of("error", "Failed to delete player"));
            }
        } catch (StorageUnavailableException e) {
            recordDeleteRefused(name, "storage-unavailable");
            ctx.status(503).json(of("error", "storage unavailable"));
        }
    }

    private void recordDeleteRefused(String name, String code) {
        if (audit != null) {
            audit.playerDeleteRefused(name, code);
        }
    }

    private void notifyDeleted(StoredProfile profile) {
        if (deleteListener != null && profile != null) {
            try {
                deleteListener.onPremiumDelete(profile);
            } catch (RuntimeException e) {
                LOGGER.warn("Failed to fire the premium delete listener for {}",
                        profile.getName(), e);
            }
        }
    }

    private static int deleteStatus(String error) {
        if ("Player not found".equals(error)) {
            return 404;
        }
        if (DELETE_PENDING_TOGGLE.equals(error)) {
            return 409;
        }
        return 400;
    }

    private static String deleteRefusalCode(String error) {
        if ("Player not found".equals(error)) {
            return "not-found";
        }
        if (DELETE_PENDING_TOGGLE.equals(error)) {
            return "toggle-pending";
        }
        return "premium";
    }

    private void recordToggle(String name, boolean premium, PremiumToggleResult result) {
        if (audit != null) {
            audit.toggle(name, premium, result);
        }
    }

    private void respond(PanelContext ctx, String name, boolean premium, PremiumToggleResult result) {
        recordToggle(name, premium, result);
        sendResult(ctx, name, premium, result);
    }

    private void sendResult(PanelContext ctx, String name, boolean premium, PremiumToggleResult result) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("premium", premium);

        if (result.getState() == State.SUCCESS) {
            body.put("state", "success");
            body.put("success", true);
            body.put("kick", result.getKickValue());
            ctx.status(200).json(body);
            return;
        }
        if (result.getState() == State.NOOP) {
            body.put("state", "noop");
            body.put("success", true);
            body.put("kick", result.getKickValue());
            ctx.status(200).json(body);
            return;
        }
        if (result.getState() == State.PENDING) {
            ctx.header("Retry-After", RETRY_AFTER_SECONDS);
            body.put("state", "pending");
            body.put("success", false);
            body.put("reason", result.getReasonValue());
            body.put("retryable", true);
            ctx.status(202).json(body);
            return;
        }

        body.put("state", "failed");
        body.put("success", false);
        body.put("reason", result.getReasonValue());
        body.put("error", errorFor(result.getReason()));
        ctx.status(statusFor(result.getReason())).json(body);
    }

    private static int statusFor(Reason reason) {
        switch (reason) {
            case NOT_FOUND:
                return 404;
            case NO_STORAGE:
            case STORAGE_UNAVAILABLE:
                return 503;
            case SAVE_FAILED:
            case INTERNAL:
            default:
                return 500;
        }
    }

    private static String errorFor(Reason reason) {
        switch (reason) {
            case NOT_FOUND:
                return "Player not found";
            case NO_STORAGE:
                return "No storage backend configured";
            case STORAGE_UNAVAILABLE:
                return "storage unavailable";
            case SAVE_FAILED:
                return "Failed to update player";
            case INTERNAL:
            default:
                return "Internal error";
        }
    }

    /**
     * Read and validate the player name path parameter.
     *
     * @param ctx the panel context
     * @return the trimmed name, or {@code null} after writing a 400 response
     */
    private String readPathName(PanelContext ctx) {
        String raw = ctx.pathParam("name");
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            ctx.status(400).json(of("error", "Player name must not be empty"));
            return null;
        }
        if (name.length() > SQLStorage.NAME_COLUMN_LENGTH) {
            ctx.status(400).json(of("error", "Player name is too long"));
            return null;
        }
        return name;
    }

    private int parseIntParam(PanelContext ctx, String param, int defaultValue) {
        String value = ctx.queryParam(param);
        if (value == null || value.isEmpty()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
