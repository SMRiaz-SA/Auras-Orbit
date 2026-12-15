package com.auras.orbit.extensions;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.FileNotFoundException;
import java.util.concurrent.atomic.AtomicInteger;

/** Supplies a harmless, test-only .cs3-named document and records the requesting app. */
public final class LocalPluginPickerFixtureProvider extends ContentProvider {
    static final AtomicInteger QUERY_COUNT = new AtomicInteger();
    static volatile String LAST_CALLING_PACKAGE;

    static void reset() {
        QUERY_COUNT.set(0);
        LAST_CALLING_PACKAGE = null;
    }

    // Test-APK-only control IPC. Production callers cannot manipulate the fixture.
    // Document queries still require the real read URI grant.
    @Override public Bundle call(String method, String arg, Bundle extras) {
        String caller = getCallingPackage();
        if (!"com.auras.orbit.queuerender".equals(caller)) {
            throw new SecurityException("Only the isolated queue-render fixture may control this provider.");
        }
        Bundle result = new Bundle();
        switch (method) {
            case "prepareDocument":
                reset();
                LocalPluginPickerFixtureActivity.prepareDocumentResult();
                break;
            case "prepareCancel":
                reset();
                LocalPluginPickerFixtureActivity.prepareCancelResult();
                break;
            case "observe":
                result.putString("action", LocalPluginPickerFixtureActivity.observedAction());
                result.putString("type", LocalPluginPickerFixtureActivity.observedType());
                result.putBoolean("openable", LocalPluginPickerFixtureActivity.observedOpenable());
                result.putInt("queryCount", QUERY_COUNT.get());
                result.putString("callingPackage", LAST_CALLING_PACKAGE);
                break;
            default:
                throw new IllegalArgumentException("Unknown picker fixture command");
        }
        return result;
    }

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
            String[] selectionArgs, String sortOrder) {
        if (!(getContext() != null && LocalPluginPickerFixtureActivity.documentUri(getContext()).equals(uri))) return null;
        if (getContext() == null || getContext().checkUriPermission(uri, Binder.getCallingPid(),
                Binder.getCallingUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Orbit must receive a read grant for the selected document.");
        }
        QUERY_COUNT.incrementAndGet();
        LAST_CALLING_PACKAGE = getCallingPackage();
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add("fixture.cs3");
            else if (OpenableColumns.SIZE.equals(column)) row.add(0L);
            else row.add(null);
        }
        return cursor;
    }

    @Override public String getType(Uri uri) {
        return (getContext() != null && LocalPluginPickerFixtureActivity.documentUri(getContext()).equals(uri))
                ? LocalPluginPickerFixtureActivity.MIME_TYPE : null;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        throw new FileNotFoundException("The picker acceptance fixture is metadata-only.");
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode,
            CancellationSignal signal) throws FileNotFoundException {
        return openFile(uri, mode);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
            String[] selectionArgs) { return 0; }
}
