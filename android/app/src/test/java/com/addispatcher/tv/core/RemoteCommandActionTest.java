package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class RemoteCommandActionTest {
    @Test
    public void mapsCommandsToFocusActions() {
        assertEquals(RemoteCommandAction.FOCUS_UP, RemoteCommandAction.fromCommand("up"));
        assertEquals(RemoteCommandAction.FOCUS_DOWN, RemoteCommandAction.fromCommand("down"));
        assertEquals(RemoteCommandAction.FOCUS_LEFT, RemoteCommandAction.fromCommand("left"));
        assertEquals(RemoteCommandAction.FOCUS_RIGHT, RemoteCommandAction.fromCommand("right"));
        assertEquals(RemoteCommandAction.CLICK, RemoteCommandAction.fromCommand("ok"));
        assertEquals(RemoteCommandAction.BACK, RemoteCommandAction.fromCommand("back"));
    }

    @Test
    public void invalidCommandsAreRejected() {
        assertEquals(RemoteCommandAction.INVALID, RemoteCommandAction.fromCommand(null));
        assertEquals(RemoteCommandAction.INVALID, RemoteCommandAction.fromCommand("volume_up"));
    }
}
