package com.iptvcollector.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.iptvcollector.BuildConfig;

import org.junit.Test;

/**
 * Version comparison for the GitHub self-update.
 *
 * <p>The cases are written against the version the test build reports, so a
 * release bump does not break the suite: what matters is that a higher patch
 * wins and an equal or lower one does not.
 */
public class UpdateCheckerTest {

    private static final String CURRENT = BuildConfig.VERSION_NAME;

    @Test
    public void newerPatchIsAnUpdate() {
        assertTrue(UpdateChecker.isNewer(patch(+1)));
        assertTrue(UpdateChecker.isNewer("v" + patch(+1)));
    }

    @Test
    public void sameVersionIsNotAnUpdate() {
        assertFalse(UpdateChecker.isNewer(CURRENT));
        assertFalse(UpdateChecker.isNewer("v" + CURRENT));
    }

    @Test
    public void olderVersionIsNotAnUpdate() {
        assertFalse(UpdateChecker.isNewer(patch(-1)));
        assertFalse(UpdateChecker.isNewer("0.0.1"));
    }

    @Test
    public void numericComparisonNotLexical() {
        assertTrue(UpdateChecker.compare("0.10.0", "0.9.0") > 0);
        assertTrue(UpdateChecker.compare("0.9.0", "0.10.0") < 0);
        assertEquals(0, UpdateChecker.compare("0.5", "0.5.0"));
        assertTrue(UpdateChecker.compare("1.0.0", "0.99.99") > 0);
    }

    @Test
    public void shorterVersionIsPadded() {
        assertTrue(UpdateChecker.compare("0.6", "0.5.9") > 0);
        assertFalse(UpdateChecker.compare("0.5", "0.5.0") > 0);
    }

    /** The current version with the patch part shifted by {@code delta}. */
    private static String patch(int delta) {
        String[] parts = CURRENT.split("\\.");
        int major = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
        int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
        int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
        return major + "." + minor + "." + (patch + delta);
    }
}
