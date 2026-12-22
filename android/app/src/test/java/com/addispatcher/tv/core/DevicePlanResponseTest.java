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
    public void missingAuthorizationIsUnknownRatherThanDisabled() {
        assertEquals(-1, Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{}}")));
        assertEquals(0, Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":0,\"device_authorized\":false}}")));
        assertEquals(1, Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":1,\"device_authorized\":true}}")));
        assertEquals(2, Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":2,\"device_authorized\":false}}")));
        assertEquals(3, Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":3,\"device_authorized\":false}}")));
    }

    @Test
    public void rejectsInvalidOrConflictingAuthorization() {
        assertThrows(IllegalArgumentException.class, () -> Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":1,\"device_authorized\":false}}")));
        assertThrows(IllegalArgumentException.class, () -> Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_status\":2.5}}")));
        assertThrows(IllegalArgumentException.class, () -> Api.readDeviceStatus(Api.successfulData("{\"code\":200,\"data\":{\"device_authorized\":\"false\"}}")));
    }

    @Test
    public void rejectsFailedOrInvalidEnvelopes() {
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":503,\"data\":{\"plan\":null}}"));
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":200,\"data\":null}"));
        assertThrows(IllegalArgumentException.class, () -> Api.readPlanResponse("{\"code\":200,\"data\":[]}"));
    }
}
