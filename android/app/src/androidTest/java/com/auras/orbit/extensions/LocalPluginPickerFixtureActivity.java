package com.auras.orbit.extensions;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;

/** Test-only stand-in for TV images that ship a DocumentsStub without a selectable picker UI. */
public final class LocalPluginPickerFixtureActivity extends Activity {
    static final String MIME_TYPE = "application/octet-stream";
    static Uri documentUri(android.content.Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".localpluginpicker/fixture.cs3");
    }

    private static volatile boolean returnDocument;
    private static volatile String observedAction;
    private static volatile String observedType;
    private static volatile boolean observedOpenable;

    static void prepareDocumentResult() {
        returnDocument = true;
        observedAction = null;
        observedType = null;
        observedOpenable = false;
    }

    static void prepareCancelResult() {
        returnDocument = false;
        observedAction = null;
        observedType = null;
        observedOpenable = false;
    }

    static String observedAction() { return observedAction; }
    static String observedType() { return observedType; }
    static boolean observedOpenable() { return observedOpenable; }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!"com.auras.orbit.queuerender".equals(getCallingPackage())) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        Intent request = getIntent();
        observedAction = request == null ? null : request.getAction();
        observedType = request == null ? null : request.getType();
        observedOpenable = request != null
                && request.hasCategory(Intent.CATEGORY_OPENABLE);

        if (returnDocument) {
            Uri documentUri = documentUri(this);
            Intent result = new Intent()
                    .setDataAndType(documentUri, MIME_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            result.setClipData(ClipData.newRawUri(
                    "Orbit fixture document", documentUri));
            setResult(RESULT_OK, result);
        } else {
            setResult(RESULT_CANCELED);
        }
        finish();
    }
}
