/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.shared.update;

import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Compares release tags without depending on a platform or JSON library.
 */
public final class VersionComparator {

    private static final Pattern VERSION = Pattern.compile("v?(\\d+\\.\\d+\\.\\d+)(?:-rc([1-9]\\d*))?");
    private static final Pattern BUILD_HASH = Pattern.compile("-[0-9a-f]{7,40}$");

    private VersionComparator() {
        // utility class
    }

    /**
     * Compares two version strings numerically, for example {@code 0.1.0} and
     * {@code v0.0.7}. An optional {@code v} prefix and a pre-release suffix are
     * accepted; missing components count as zero.
     *
     * @param remote the remote version tag
     * @param local the current local version
     * @return true if the remote version is newer than the local version
     */
    public static boolean isNewer(String remote, String local) {
        int[] remoteParts = parseVersion(remote);
        int[] localParts = parseVersion(local);
        int maxLength = Math.max(remoteParts.length, localParts.length);
        for (int i = 0; i < maxLength; i++) {
            int remotePart = i < remoteParts.length ? remoteParts[i] : 0;
            int localPart = i < localParts.length ? localParts[i] : 0;
            if (remotePart > localPart) {
                return true;
            }
            if (remotePart < localPart) {
                return false;
            }
        }
        BigInteger localRc = rcNumber(local);
        if (localRc == null) {
            return false;
        }
        BigInteger remoteRc = rcNumber(remote);
        return remoteRc == null ? VERSION.matcher(remote).matches() : remoteRc.compareTo(localRc) > 0;
    }

    private static BigInteger rcNumber(String version) {
        Matcher match = VERSION.matcher(BUILD_HASH.matcher(version).replaceFirst(""));
        return match.matches() && match.group(2) != null ? new BigInteger(match.group(2)) : null;
    }

    public static boolean isCandidate(String version) {
        return rcNumber(version) != null;
    }

    /**
     * Follow RCs only until their target ships. Ignore unrelated preview builds.
     *
     * @param local installed version including optional build hash
     * @param best newest eligible tag seen so far, or null
     * @param tag published GitHub tag
     * @param prerelease GitHub prerelease flag
     * @return newest eligible update tag, or null if none
     */
    public static String selectUpdate(String local, String best, String tag, boolean prerelease) {
        Matcher match = VERSION.matcher(tag);
        if (!match.matches() || prerelease != (match.group(2) != null)) {
            return best;
        }
        if (prerelease && (!isCandidate(local) || !localMatchesTarget(local, match.group(1)))) {
            return best;
        }
        return isNewer(tag, best == null ? local : best) ? tag : best;
    }

    private static boolean localMatchesTarget(String local, String target) {
        return local.startsWith(target + "-rc") || local.startsWith("v" + target + "-rc");
    }

    private static int[] parseVersion(String version) {
        String cleaned = version.startsWith("v") ? version.substring(1) : version;
        String numeric = cleaned.split("-")[0];
        String[] parts = numeric.split("\\.");
        int[] result = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                result[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException ignored) {
                result[i] = 0;
            }
        }
        return result;
    }
}
