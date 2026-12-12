package com.trendit.app.push;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import io.agora.rtc2.RtcEngine;
import io.agora.rtc2.video.VideoCanvas;

public class CallActivity extends Activity {
    private static final int PERMISSION_REQUEST = 7415;

    private String callId = "";
    private String callerName = "Trendit user";
    private String callType = "audio";
    private String callDirection = "incoming";
    private boolean pendingOutgoingPermission;
    private TextView statusView;
    private LinearLayout incomingControls;
    private LinearLayout activeControls;
    private FrameLayout videoContainer;
    private Button muteButton;
    private Button cameraButton;
    private int remoteUid = -1;
    private boolean receiverRegistered;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!CallService.ACTION_STATE.equals(intent.getAction())) return;
            String eventCallId = intent.getStringExtra("callId");
            if (eventCallId != null && !eventCallId.isEmpty() && !eventCallId.equals(callId)) return;
            String state = intent.getStringExtra("status");
            String message = intent.getStringExtra("message");
            if (statusView != null && message != null) statusView.setText(message);

            if ("connected".equals(state) || "connecting".equals(state)) {
                if (statusView != null && "connecting".equals(state)) statusView.setText(message == null ? "Connecting…" : message);
                showActiveControls();
                attachVideoViews();
            } else if ("calling".equals(state)) {
                if (statusView != null) statusView.setText(message == null ? "Calling…" : message);
            } else if ("remote-joined".equals(state)) {
                remoteUid = intent.getIntExtra("remoteUid", -1);
                attachVideoViews();
            } else if ("error".equals(state) || "declined".equals(state)
                    || "ended".equals(state) || "unavailable".equals(state)) {
                if (statusView != null && message != null) statusView.setText(message);
                if ("error".equals(state) || "declined".equals(state)
                        || "ended".equals(state) || "unavailable".equals(state)) {
                    finishAfterShortDelay();
                }
            } else if ("remote-left".equals(state)) {
                if (statusView != null) statusView.setText("The other person left the call.");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }

        readIntent(getIntent());
        buildInterface();
        registerStateReceiver();

        String action = getIntent().getStringExtra("callAction");
        if ("answer".equals(action)) answerCall();
        else if ("decline".equals(action)) declineCall();
        else if ("outgoing".equals(callDirection) && CallService.getActiveEngine() == null) startOutgoingCall();
        else if (CallService.getActiveEngine() != null) {
            showActiveControls();
            statusView.setText("Call active");
            attachVideoViews();
        } else if ("outgoing".equals(callDirection)) {
            incomingControls.setVisibility(View.GONE);
            showActiveControls();
            statusView.setText("Calling…");
            startOutgoingCall();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readIntent(intent);
        String action = intent.getStringExtra("callAction");
        if ("answer".equals(action)) answerCall();
        else if ("decline".equals(action)) declineCall();
    }

    private void readIntent(Intent intent) {
        if (intent == null) return;
        String id = intent.getStringExtra("callId");
        if (id != null) callId = id;
        String name = intent.getStringExtra("callerName");
        if (name != null && !name.trim().isEmpty()) callerName = name;
        String type = intent.getStringExtra("callType");
        if (type != null) callType = type;
        String direction = intent.getStringExtra("callDirection");
        if (direction != null) callDirection = direction;
    }

    private void buildInterface() {
        getWindow().setStatusBarColor(Color.rgb(8, 10, 18));
        getWindow().setNavigationBarColor(Color.rgb(8, 10, 18));
        getWindow().getDecorView().setSystemUiVisibility(0);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(dp(24), dp(32), dp(24), dp(28));
        root.setBackgroundColor(Color.rgb(8, 10, 18));

        TextView brand = new TextView(this);
        brand.setText("TRENDIT");
        brand.setTextColor(Color.rgb(181, 139, 255));
        brand.setTextSize(13);
        brand.setGravity(Gravity.CENTER);
        brand.setLetterSpacing(0.18f);

        TextView name = new TextView(this);
        name.setText(callerName);
        name.setTextColor(Color.WHITE);
        name.setTextSize(27);
        name.setGravity(Gravity.CENTER);
        name.setPadding(0, dp(18), 0, dp(6));

        TextView subtitle = new TextView(this);
        subtitle.setText(("outgoing".equals(callDirection) ? "Outgoing " : "Incoming ")
                + ("video".equals(callType) ? "video" : "voice") + " call");
        subtitle.setTextColor(Color.LTGRAY);
        subtitle.setTextSize(15);
        subtitle.setGravity(Gravity.CENTER);

        statusView = new TextView(this);
        statusView.setTextColor(Color.rgb(196, 181, 253));
        statusView.setTextSize(14);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(0, dp(12), 0, dp(12));

        videoContainer = new FrameLayout(this);
        videoContainer.setBackgroundColor(Color.rgb(18, 22, 34));
        LinearLayout.LayoutParams videoParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(260));
        videoParams.setMargins(0, dp(24), 0, dp(24));
        videoContainer.setLayoutParams(videoParams);
        videoContainer.setVisibility(View.GONE);

        incomingControls = new LinearLayout(this);
        incomingControls.setGravity(Gravity.CENTER);
        incomingControls.setOrientation(LinearLayout.HORIZONTAL);

        Button decline = makeButton("Decline", Color.rgb(220, 38, 38));
        decline.setOnClickListener(v -> declineCall());
        Button answer = makeButton("Answer", Color.rgb(22, 163, 74));
        answer.setOnClickListener(v -> answerCall());
        incomingControls.addView(decline, buttonParams());
        incomingControls.addView(answer, buttonParams());

        activeControls = new LinearLayout(this);
        activeControls.setGravity(Gravity.CENTER);
        activeControls.setOrientation(LinearLayout.HORIZONTAL);
        activeControls.setVisibility(View.GONE);

        muteButton = makeButton("Mute", Color.rgb(55, 65, 81));
        muteButton.setOnClickListener(v -> {
            CallService.toggleMicrophone(this);
            muteButton.setText(muteButton.getText().toString().equals("Mute") ? "Unmute" : "Mute");
        });
        activeControls.addView(muteButton, buttonParams());

        if ("video".equals(callType)) {
            cameraButton = makeButton("Camera off", Color.rgb(91, 33, 182));
            cameraButton.setOnClickListener(v -> {
                CallService.toggleCamera(this);
                cameraButton.setText(cameraButton.getText().toString().equals("Camera off") ? "Camera on" : "Camera off");
            });
            activeControls.addView(cameraButton, buttonParams());
        }

        Button minimize = makeButton("Minimize", Color.rgb(55, 65, 81));
        minimize.setOnClickListener(v -> openSystemHome());
        activeControls.addView(minimize, buttonParams());

        Button end = makeButton("End call", Color.rgb(220, 38, 38));
        end.setOnClickListener(v -> endCall());
        activeControls.addView(end, buttonParams());

        root.addView(brand, new LinearLayout.LayoutParams(-1, dp(24)));
        root.addView(name, new LinearLayout.LayoutParams(-1, dp(54)));
        root.addView(subtitle, new LinearLayout.LayoutParams(-1, dp(28)));
        root.addView(statusView, new LinearLayout.LayoutParams(-1, dp(44)));
        root.addView(videoContainer);
        root.addView(incomingControls, new LinearLayout.LayoutParams(-1, dp(64)));
        root.addView(activeControls, new LinearLayout.LayoutParams(-1, dp(64)));
        setContentView(root);
    }

    private void answerCall() {
        if (callId.isEmpty()) {
            statusView.setText("Call information is missing.");
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
                || ("video".equals(callType)
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED)) {
            if ("video".equals(callType)) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA},
                        PERMISSION_REQUEST);
            } else {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST);
            }
            return;
        }
        incomingControls.setVisibility(View.GONE);
        activeControls.setVisibility(View.VISIBLE);
        statusView.setText("Connecting…");
        Intent service = new Intent(this, CallService.class);
        service.setAction(CallService.ACTION_ANSWER);
        service.putExtra("callId", callId);
        service.putExtra("callerName", callerName);
        service.putExtra("callType", callType);
        ContextCompat.startForegroundService(this, service);
    }

    private void startOutgoingCall() {
        if (callId.isEmpty()) {
            statusView.setText("Call information is missing.");
            return;
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED
                || ("video".equals(callType)
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED)) {
            pendingOutgoingPermission = true;
            if ("video".equals(callType)) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA},
                        PERMISSION_REQUEST);
            } else {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST);
            }
            return;
        }

        incomingControls.setVisibility(View.GONE);
        activeControls.setVisibility(View.VISIBLE);
        statusView.setText("Calling…");
        Intent service = new Intent(this, CallService.class);
        service.setAction(CallService.ACTION_OUTGOING);
        service.putExtra("callId", callId);
        service.putExtra("callerName", callerName);
        service.putExtra("callType", callType);
        ContextCompat.startForegroundService(this, service);
    }

    private void declineCall() {
        if (!callId.isEmpty()) {
            Intent service = new Intent(this, CallService.class);
            service.setAction(CallService.ACTION_DECLINE);
            service.putExtra("callId", callId);
            ContextCompat.startForegroundService(this, service);
        }
        statusView.setText("Declining call…");
        finish();
    }

    private void endCall() {
        Intent service = new Intent(this, CallService.class);
        service.setAction(CallService.ACTION_END);
        service.putExtra("callId", callId);
        ContextCompat.startForegroundService(this, service);
        finish();
    }

    private void showActiveControls() {
        if (incomingControls != null) incomingControls.setVisibility(View.GONE);
        if (activeControls != null) activeControls.setVisibility(View.VISIBLE);
    }

    private void attachVideoViews() {
        if (!"video".equals(callType)) return;
        RtcEngine engine = CallService.getActiveEngine();
        if (engine == null) return;

        videoContainer.setVisibility(View.VISIBLE);
        videoContainer.removeAllViews();
        android.view.SurfaceView local = new android.view.SurfaceView(this);
        local.setZOrderMediaOverlay(true);
        engine.setupLocalVideo(new VideoCanvas(local, VideoCanvas.RENDER_MODE_HIDDEN,
                CallService.getActiveLocalUid()));
        engine.startPreview();
        FrameLayout.LayoutParams localParams = new FrameLayout.LayoutParams(dp(110), dp(150), Gravity.RIGHT | Gravity.TOP);
        videoContainer.addView(local, localParams);

        if (remoteUid > 0) {
            android.view.SurfaceView remote = new android.view.SurfaceView(this);
            engine.setupRemoteVideo(new VideoCanvas(remote, VideoCanvas.RENDER_MODE_HIDDEN, remoteUid));
            FrameLayout.LayoutParams remoteParams = new FrameLayout.LayoutParams(-1, -1);
            videoContainer.addView(remote, remoteParams);
            videoContainer.bringChildToFront(local);
        }
    }

    private void registerStateReceiver() {
        IntentFilter filter = new IntentFilter(CallService.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(stateReceiver, filter);
        }
        receiverRegistered = true;
    }

    private void finishAfterShortDelay() {
        statusView.postDelayed(this::finish, 1200);
    }

    private void openSystemHome() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(home);
    }

    private Button makeButton(String text, int color) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextColor(Color.WHITE);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        return button;
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(54), 1);
        params.setMargins(dp(4), 0, dp(4), 0);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != PERMISSION_REQUEST) return;
        boolean granted = grantResults.length > 0;
        for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            if (pendingOutgoingPermission) {
                pendingOutgoingPermission = false;
                startOutgoingCall();
            } else {
                answerCall();
            }
        } else {
            pendingOutgoingPermission = false;
            statusView.setText("Microphone/camera permission is required for calls.");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        attachVideoViews();
    }

    @Override
    protected void onDestroy() {
        if (receiverRegistered) {
            try { unregisterReceiver(stateReceiver); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }
}
