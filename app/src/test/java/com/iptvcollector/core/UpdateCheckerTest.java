package com.iptvcollector.core;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Version comparison for the GitHub self-update. The running build is 0.5.5,
 * so anything newer must win and anything equal or older must not.
 */
public class UpdateCheckerTest {

    @Test
    public void newerPatchIsAnUpdate() {
        assertTrue(UpdateChecker.isNewer("0.5.6"));
        assertTrue(UpdateChecker.isNewer("v0.5.6"));
    }

    @Test
    public void sameVersionIsNotAnUpdate() {
        assertFalse(UpdateChecker.isNewer("0.5.5"));
        assertFalse(UpdateChecker.isNewer("v0.5.5"));
    }

    @Test
    public void olderVersionIsNotAnUpdate() {
        assertFalse(UpdateChecker.isNewer("0.5.4"));
        assertFalse(UpdateChecker.isNewer("0.4.99"));
    }

    @Test
    public void numericComparisonNotLexical() {
        assertTrue(UpdateChecker.isNewer("0.10.0"));
        assertFalse(UpdateChecker.isNewer("0.4.10"));
    }

    @Test
    public void shorterVersionIsPadded() {
        assertTrue(UpdateChecker.isNewer("0.6"));
        assertFalse(UpdateChecker.isNewer("0.5"));
    }
}
