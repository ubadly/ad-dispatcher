package com.addispatcher.tv.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

public class RemoteFocusOrderTest {
    @Test
    public void movesDownOnlyToNextVisibleFocusableTarget() {
        List<Integer> visible = Arrays.asList(1, 3, 4);

        int next = RemoteFocusOrder.nextVisibleIndex(visible, 0, 1);

        assertEquals(1, next);
    }

    @Test
    public void doesNotWrapAtEndOfOrder() {
        List<Integer> visible = Arrays.asList(1, 2, 3);

        int next = RemoteFocusOrder.nextVisibleIndex(visible, 2, 1);

        assertEquals(-1, next);
    }
}
