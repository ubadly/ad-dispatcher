package com.addispatcher.tv.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class DevicePlanResponseTest {
    @Test
    public void onlyExplicitNullMeansNoPlan() {
        assertNull(Api.readPlanResponse("{\"code\":200,\"data\":{\"plan\":null}}"));
        assertEquals("abc", Api.readPlanResponse("{\"code\":200,\"data\":{\"plan\":{\"plan_hash\":\"abc\"}}}")
                .get("plan_hash").getAsString());
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":200,\"data\":{}}"));
    }

    @Test
    public void rejectsFailedOrInvalidEnvelopes() {
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":503,\"data\":{\"plan\":null}}"));
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":200,\"data\":null}"));
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":200,\"data\":[]}"));
    }
}
