/*
 * SPDX-License-Identifier: MIT
 *
 * Copyright (c) 2026 Hayston1001
 */
package com.github.hayston1001.fastloginplus.shared.update;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionComparatorTest {

    @Test
    void ordersCandidatesNumericallyBeforeFinalIncludingBuildHashes() {
        assertTrue(VersionComparator.isNewer("v1.6.0-rc10", "1.6.0-rc2-abcdef1"));
        assertFalse(VersionComparator.isNewer("v1.6.0-rc2", "1.6.0-rc10"));
        assertTrue(VersionComparator.isNewer("v1.6.0", "1.6.0-rc10"));
        assertFalse(VersionComparator.isNewer("v1.6.0-rc10", "1.6.0-abcdef1"));
        assertFalse(VersionComparator.isCandidate("1.6.0-rc.1"));
    }

    @Test
    void followsOnlyMatchingCandidatesAndPrefersFinalRegardlessOfOrder() {
        String local = "1.6.0-rc1-abcdef1";
        assertNull(VersionComparator.selectUpdate("1.5.1", null, "v1.6.0-rc2", true));
        assertNull(VersionComparator.selectUpdate(local, null, "v1.7.0-rc1", true));
        assertNull(VersionComparator.selectUpdate(local, null, "v1.6.0-beta", true));
        assertNull(VersionComparator.selectUpdate(local, null, "v1.6.0-rc2", false));
        assertNull(VersionComparator.selectUpdate(local, null, "v1.6.0-rc1", true));
        String best = VersionComparator.selectUpdate(local, null, "v1.6.0-rc2", true);
        assertEquals("v1.6.0-rc2", best);
        best = VersionComparator.selectUpdate(local, best, "v1.6.0", false);
        assertEquals("v1.6.0", best);
        assertEquals(best, VersionComparator.selectUpdate(local, best, "v1.6.0-rc10", true));
    }

    @Test
    void comparesNumericComponentsAndOptionalPrefix() {
        assertTrue(VersionComparator.isNewer("v0.7.1", "0.7.0"));
        assertTrue(VersionComparator.isNewer("0.8", "0.7.9"));
        assertFalse(VersionComparator.isNewer("0.7.0", "0.7.0"));
        assertFalse(VersionComparator.isNewer("0.6.9", "0.7.0"));
    }

    @Test
    void ignoresPreReleaseSuffixAndTreatsMissingPartsAsZero() {
        assertTrue(VersionComparator.isNewer("1.0.0-beta1", "0.9.9"));
        assertFalse(VersionComparator.isNewer("1.0.0-beta1", "1.0.0"));
        assertFalse(VersionComparator.isNewer("1.0", "1.0.0"));
    }

    @Test
    void invalidPartsDoNotCrashTheCheck() {
        assertFalse(VersionComparator.isNewer("v", "0.7.0"));
        assertFalse(VersionComparator.isNewer("0.x.0", "0.7.0"));
    }
}
