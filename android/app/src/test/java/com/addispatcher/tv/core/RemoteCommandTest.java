package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class RemoteCommandTest {
    @Test
    public void acceptsOnlyKnownCommands() {
        assertTrue(RemoteCommand.isValid("up"));
        assertTrue(RemoteCommand.isValid("down"));
        assertTrue(RemoteCommand.isValid("left"));
        assertTrue(RemoteCommand.isValid("right"));
        assertTrue(RemoteCommand.isValid("ok"));
        assertTrue(RemoteCommand.isValid("back"));
        assertFalse(RemoteCommand.isValid(""));
        assertFalse(RemoteCommand.isValid(null));
        assertFalse(RemoteCommand.isValid("volume_up"));
    }
}
