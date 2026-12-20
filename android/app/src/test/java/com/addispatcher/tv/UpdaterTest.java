package com.addispatcher.tv;

import com.addispatcher.tv.update.UpdaterLogic;

public final class UpdaterTest {
    public static void main(String[] args) {
        eq("http://h/api/asset/abc.apk", UpdaterLogic.downloadURL("http://h", "/api/asset/abc.apk"));
        eq("http://h/api/asset/abc.apk", UpdaterLogic.downloadURL("http://h/", "api/asset/abc.apk"));
        eq("https://cdn/x.apk", UpdaterLogic.downloadURL("http://h", "https://cdn/x.apk"));

        check(UpdaterLogic.isSuccess(200), "200 ok");
        check(UpdaterLogic.isSuccess(206), "206 ok");
        check(!UpdaterLogic.isSuccess(404), "404 fail");
        check(!UpdaterLogic.isSuccess(500), "500 fail");

        eq(0, UpdaterLogic.progress(0, 100));
        eq(50, UpdaterLogic.progress(50, 100));
        eq(100, UpdaterLogic.progress(200, 100));
        eq(-1, UpdaterLogic.progress(10, 0));
    }

    private static void eq(String want, String got) {
        if (!want.equals(got)) throw new AssertionError("want " + want + ", got " + got);
    }

    private static void eq(int want, int got) {
        if (want != got) throw new AssertionError("want " + want + ", got " + got);
    }

    private static void check(boolean b, String name) {
        if (!b) throw new AssertionError(name);
    }
}
