package com.relay.phonelink;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

@SuppressWarnings("deprecation")
public class ScanActivity extends Activity implements SurfaceHolder.Callback {
    static final String PASTE_REQUEST = "paste";
    private Camera camera;
    private SurfaceHolder surface;
    private TextView instruction;
    private long lastFrame;
    private boolean paired;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int space = (int)(20 * getResources().getDisplayMetrics().density);
        layout.setPadding(space,space,space,space);
        TextView title = new TextView(this);
        title.setText("Scan the PC pairing code");
        title.setTextColor(Color.rgb(25,37,57));
        title.setTextSize(25);
        layout.addView(title);
        instruction = new TextView(this);
        instruction.setText("Point the camera at the QR code shown in MyPhoneLink on Windows.");
        instruction.setTextColor(Color.rgb(82,96,122));
        instruction.setPadding(0,space / 2,0,space);
        layout.addView(instruction);
        SurfaceView preview = new SurfaceView(this);
        preview.getHolder().addCallback(this);
        layout.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
        Button paste = new Button(this);
        paste.setText("Paste pairing code");
        paste.setOnClickListener(v -> {
            setResult(RESULT_OK, new Intent().putExtra(PASTE_REQUEST, true));
            finish();
        });
        layout.addView(paste);
        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setGravity(Gravity.CENTER);
        cancel.setOnClickListener(v -> finish());
        layout.addView(cancel);
        setContentView(layout);
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surface = holder;
        startPreview();
    }

    private void startPreview() {
        if (surface == null || camera != null || paired) return;
        try {
            camera = Camera.open();
            camera.setDisplayOrientation(90);
            Camera.Parameters parameters = camera.getParameters();
            var focusModes = parameters.getSupportedFocusModes();
            if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            else if (focusModes != null && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO))
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            camera.setParameters(parameters);
            camera.setPreviewDisplay(surface);
            Camera.Size size = camera.getParameters().getPreviewSize();
            QRCodeReader reader = new QRCodeReader();
            Camera initial = camera;
            camera.setPreviewCallback((frame,source) -> {
                if (camera != initial || paired || frame == null) return;
                long now = SystemClock.elapsedRealtime();
                if (now - lastFrame < 220) return;
                lastFrame = now;
                try {
                    var yuv = new PlanarYUVLuminanceSource(frame,size.width,size.height,0,0,size.width,size.height,false);
                    var result = reader.decode(new BinaryBitmap(new HybridBinarizer(yuv)));
                    if (result.getText().startsWith("PL1.")) {
                        paired = true;
                        setResult(RESULT_OK,new Intent().putExtra("code",result.getText()));
                        finish();
                    } else instruction.setText("This is not a MyPhoneLink pairing code. Scan the code from the Windows app.");
                } catch (ReaderException ignored) {}
            });
            camera.startPreview();
        } catch (Exception e) {
            release();
            instruction.setText("The camera is unavailable. You can paste the pairing code instead.");
        }
    }

    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height) {}
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surface = null; release(); }
    @Override protected void onResume() { super.onResume(); startPreview(); }
    @Override protected void onPause() { release(); super.onPause(); }

    private void release() {
        if (camera == null) return;
        camera.setPreviewCallback(null);
        camera.release();
        camera = null;
    }
}
