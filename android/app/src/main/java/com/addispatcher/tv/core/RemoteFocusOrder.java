package com.addispatcher.tv.core;

import java.util.List;

public final class RemoteFocusOrder {
    private RemoteFocusOrder() {}

    /** Returns the index of the next visible id in a single ordered list, or -1 at the edge. */
    public static int nextVisibleIndex(List<Integer> visible, int currentIndex, int step) {
        if (step == 0) return -1;
        int i = currentIndex + step;
        while (i >= 0 && i < visible.size()) {
            if (visible.get(i) != null) return i;
            i += step;
        }
        return -1;
    }
}
