package com.addispatcher.tv.core;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/** Minimal content provider exposing only cached APK files for in-app updates. */
public final class ApkFileProvider extends ContentProvider {
    public static final String AUTHORITY_SUFFIX = ".fileprovider";
    private static final String APK_CACHE_DIR = "apk_cache";

    public static Uri uriFor(Context context, File apk) {
        return new Uri.Builder()
                .scheme("content")
                .authority(context.getPackageName() + AUTHORITY_SUFFIX)
                .appendEncodedPath(APK_CACHE_DIR)
                .appendEncodedPath(apk.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!"r".equals(mode) || !ApkPathPolicy.isAllowedApkFileName(name)) {
            throw new FileNotFoundException("Invalid APK path");
        }
        File dir = new File(getContext().getFilesDir(), APK_CACHE_DIR);
        File file = new File(dir, name);
        if (!file.isFile()) throw new FileNotFoundException("APK not found");
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
