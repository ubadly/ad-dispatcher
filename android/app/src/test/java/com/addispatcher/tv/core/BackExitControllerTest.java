package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BackExitControllerTest {
    @Test
    public void duplicateBackWithinDebounceWindowIsIgnored() {
        BackExitController c = new BackExitController();
        assertTrue(c.onBackPressed(1000));
        assertFalse(c.onBackPressed(1100));
    }

    @Test
    public void secondBackAfterDebounceExitsWhileHintVisible() {
        BackExitController c = new BackExitController();
        assertTrue(c.onBackPressed(1000));
        assertFalse(c.consumeExit());
        assertTrue(c.onBackPressed(1300));
        assertTrue(c.consumeExit());
    }

    @Test
    public void hintExpiresAfterThreeSeconds() {
        BackExitController c = new BackExitController();
        assertTrue(c.onBackPressed(1000));
        c.expireHint();
        assertTrue(c.onBackPressed(1400));
        assertFalse(c.consumeExit());
    }

    @Test
    public void remoteBackCannotConsumeExit() {
        BackExitController c = new BackExitController();
        assertTrue(c.onBackPressed(1000));
        assertFalse(c.consumeExit(false));
        assertTrue(c.onBackPressed(1300));
        assertFalse(c.consumeExit(false));
    }

    @Test
    public void resumeResetsHintState() {
        BackExitController c = new BackExitController();
        assertTrue(c.onBackPressed(1000));
        c.onResume();
        assertTrue(c.onBackPressed(1400));
        assertFalse(c.consumeExit());
    }
}
