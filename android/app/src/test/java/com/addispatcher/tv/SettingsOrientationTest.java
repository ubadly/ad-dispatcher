package com.addispatcher.tv;

import android.content.pm.ActivityInfo;

import com.addispatcher.tv.core.UiRotation;
import com.addispatcher.tv.plan.Plan;
import com.google.gson.JsonParser;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class SettingsOrientationTest {
    @Test public void settingsEntryMatchesPlayerWindowInAllFourDirections() {
        assertEquals(SettingsActivity.Landscape.class,
                SettingsActivity.forOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        assertEquals(SettingsActivity.ReverseLandscape.class,
                SettingsActivity.forOrientation(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE));
        assertEquals(SettingsActivity.Portrait.class,
                SettingsActivity.forOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
        assertEquals(SettingsActivity.ReversePortrait.class,
                SettingsActivity.forOrientation(ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT));
    }

    @Test public void playbackUsesItemDirectionUnlessTheDeviceOverridesIt() {
        Plan plan = Plan.parse(JsonParser.parseString("{\"slots\":[{\"items\":[{}, {\"rotation\":270}]}]}")
                .getAsJsonObject());
        int unset = plan.slots.get(0).items.get(0).rotation;
        int portrait = plan.slots.get(0).items.get(1).rotation;
        assertEquals(180, UiRotation.resolve(-1, unset, 180));
        assertEquals(270, UiRotation.resolve(-1, portrait, 180));
        assertEquals(90, UiRotation.resolve(90, portrait, 180));
        assertEquals(0, UiRotation.resolve(0, portrait, 180));
    }
}
