package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ApkPathPolicyTest {
    @Test
    public void acceptsOnlyPlainApkFileNames() {
        assertTrue(ApkPathPolicy.isAllowedApkFileName("3.apk"));
        assertTrue(ApkPathPolicy.isAllowedApkFileName("ad_dispatcher_1.1.1.apk"));
    }

    @Test
    public void rejectsTraversalAndUnexpectedFiles() {
        assertFalse(ApkPathPolicy.isAllowedApkFileName(""));
        assertFalse(ApkPathPolicy.isAllowedApkFileName("../secret"));
        assertFalse(ApkPathPolicy.isAllowedApkFileName("sub/3.apk"));
        assertFalse(ApkPathPolicy.isAllowedApkFileName("3.apk.tmp"));
        assertFalse(ApkPathPolicy.isAllowedApkFileName("3.txt"));
    }
}
