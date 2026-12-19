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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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

    // The API waits this long for a platform-side toggle result before it
    // reports 202 pending. Package-private so WebServer can override it in
    // tests without sleeping five seconds.
    static final long TOGGLE_CONFIRM_WAIT_MS = 5000L;

    private static final String RETRY_AFTER_SECONDS = "2";

    private final SQLStorage storage;
    private final PremiumToggleListener toggleListener;
    private final long confirmWaitMs;

    /**
     * Creates a handler without a platform toggle listener.
     *
     * @param storage the storage backend
     */
    public PlayerApiHandler(SQLStorage storage) {
        this(storage, null, TOGGLE_CONFIRM_WAIT_MS);
    }

    /**
     * Creates a handler with a premium toggle listener for kick-on-toggle support.
     *
     * @param storage        the storage backend
     * @param toggleListener callback invoked after premium status is toggled via the WebUI
     */
    public PlayerApiHandler(SQLStorage storage, PremiumToggleListener toggleListener) {
        this(storage, toggleListener, TOGGLE_CONFIRM_WAIT_MS);
    }

    /**
     * Creates a handler with an explicit confirmation wait window.
     *
     * @param storage        the storage backend
     * @param toggleListener callback invoked after premium status is toggled via the WebUI
     * @param confirmWaitMs  how long to wait for the platform result
     */
    PlayerApiHandler(SQLStorage storage, PremiumToggleListener toggleListener, long confirmWaitMs) {
        this.storage = storage;
        this.toggleListener = toggleListener;
        this.confirmWaitMs = confirmWaitMs;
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

        // In proxy setups the backend may have no local database (storage is
        // null there); the existence check is skipped and the platform
        // listener — which relays to the proxy — is the authority.
        StoredProfile profile = null;
        if (storage != null) {
            try {
                // Strict lookup so unknown players get a 404 and the fallback
                // path below can never INSERT a fresh row for them
                profile = storage.findProfileByName(name);
            } catch (StorageUnavailableException e) {
                respond(ctx, name, premium,
                        PremiumToggleResult.failed(Reason.STORAGE_UNAVAILABLE));
                return;
            }
            if (profile == null) {
                respond(ctx, name, premium, PremiumToggleResult.failed(Reason.NOT_FOUND));
                return;
            }
        }

        if (toggleListener != null) {
            handleListenerToggle(ctx, name, premium);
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

    private void handleListenerToggle(PanelContext ctx, String name, boolean premium) {
        CompletableFuture<PremiumToggleResult> future;
        try {
            future = toggleListener.onPremiumToggle(name, premium);
        } catch (RuntimeException e) {
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.INTERNAL));
            return;
        }
        if (future == null) {
            // Contract violation: without a future there is no result to confirm.
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.INTERNAL));
            return;
        }

        PremiumToggleResult result;
        try {
            result = future.get(confirmWaitMs, TimeUnit.MILLISECONDS);
            if (result == null) {
                // Contract violation: a completed future without a result cannot
                // be treated as a confirmed toggle.
                result = PremiumToggleResult.failed(Reason.INTERNAL);
            }
        } catch (TimeoutException e) {
            // The platform is still working. The eventual result is not used for
            // this response; the client can retry and will get NOOP/SUCCESS then.
            respond(ctx, name, premium, PremiumToggleResult.pending(Reason.TIMEOUT));
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            respond(ctx, name, premium, PremiumToggleResult.failed(Reason.INTERNAL));
            return;
        } catch (ExecutionException e) {
            result = mapFailure(e.getCause());
        }
        respond(ctx, name, premium, result);
    }

    private static PremiumToggleResult mapFailure(Throwable cause) {
        if (cause instanceof StorageUnavailableException) {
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
            ctx.status(503).json(of("error", "No storage backend configured"));
            return;
        }

        // Run the premium-check and the delete under the same name-level
        // striped lock so a concurrent premium toggle cannot flip the row
        // between the check and the delete (TOCTOU).
        final String[] error = new String[1];
        try {
            boolean deleted = storage.withNameLock(name, () -> {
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
                }
                return removed;
            });

            if (error[0] != null) {
                ctx.status("Player not found".equals(error[0]) ? 404 : 400)
                        .json(of("error", error[0]));
            } else if (deleted) {
                ctx.json(of("success", true, "name", name));
            } else {
                ctx.status(500).json(of("error", "Failed to delete player"));
            }
        } catch (StorageUnavailableException e) {
            ctx.status(503).json(of("error", "storage unavailable"));
        }
    }

    private void respond(PanelContext ctx, String name, boolean premium, PremiumToggleResult result) {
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
