package com.trendit.app.storage;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;

public final class DriveAuthorizationActivity extends Activity {
    public static final String EXTRA_PENDING_INTENT =
            "com.trendit.app.storage.DRIVE_AUTH_PENDING_INTENT";
    private static final int REQUEST_AUTHORIZATION = 4817;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        @SuppressWarnings("deprecation")
        PendingIntent pendingIntent = getIntent().getParcelableExtra(EXTRA_PENDING_INTENT);

        if (pendingIntent == null) {
            setResult(Activity.RESULT_CANCELED);
            finish();
            return;
        }

        try {
            startIntentSenderForResult(
                    pendingIntent.getIntentSender(),
                    REQUEST_AUTHORIZATION,
                    null,
                    0,
                    0,
                    0
            );
        } catch (Exception error) {
            setResult(Activity.RESULT_CANCELED);
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_AUTHORIZATION) {
            setResult(resultCode, data);
            finish();
        }
    }
}
