package com.example.lockguard;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Size;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraInfoUnavailableException;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.File;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class SilentCaptureActivity extends AppCompatActivity {

    public static final String EXTRA_IS_TEST = "extra_is_test";
    public static final String ACTION_CAPTURE_SAVED = "com.example.lockguard.CAPTURE_SAVED";

    private ExecutorService cameraExecutor;
    private ProcessCameraProvider boundProvider;
    private final AtomicBoolean captureTriggered = new AtomicBoolean(false);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable timeoutFinishRunnable = () -> {
        if (!isFinishing()) {
            finish();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        overridePendingTransition(0, 0);
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        );

        cameraExecutor = Executors.newSingleThreadExecutor();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            finish();
            return;
        }

        mainHandler.postDelayed(timeoutFinishRunnable, 2200);
        startStealthFrontCameraCapture();
    }

    private void startStealthFrontCameraCapture() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture = ProcessCameraProvider.getInstance(this);
        cameraProviderFuture.addListener(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            try {
                ProcessCameraProvider cameraProvider = cameraProviderFuture.get();
                boundProvider = cameraProvider;

                ResolutionSelector stealthResolution = new ResolutionSelector.Builder()
                        .setResolutionStrategy(new ResolutionStrategy(
                                new Size(960, 540),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                        ))
                        .build();

                ImageCapture imageCapture = new ImageCapture.Builder()
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .setResolutionSelector(stealthResolution)
                        .build();

                CameraSelector selector = selectBestCamera(cameraProvider);

                cameraProvider.unbindAll();
                cameraProvider.bindToLifecycle(this, selector, imageCapture);

                imageCapture.setImageCaptureReadyListener(
                        ContextCompat.getMainExecutor(this),
                        () -> takePictureNow(imageCapture)
                );

                // التقاط فوري بأقل زمن ممكن لتقليل أي تجميد أو أثر بصري على شاشة القفل
                mainHandler.postDelayed(() -> takePictureNow(imageCapture), 75);
            } catch (ExecutionException | InterruptedException | IllegalArgumentException e) {
                releaseCameraImmediately();
                finish();
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private CameraSelector selectBestCamera(ProcessCameraProvider cameraProvider) {
        try {
            if (cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) {
                return CameraSelector.DEFAULT_FRONT_CAMERA;
            }
        } catch (CameraInfoUnavailableException ignored) {
        }
        return CameraSelector.DEFAULT_BACK_CAMERA;
    }

    private void takePictureNow(ImageCapture imageCapture) {
        if (isFinishing() || isDestroyed() || !captureTriggered.compareAndSet(false, true)) {
            return;
        }

        boolean isTest = getIntent() != null && getIntent().getBooleanExtra(EXTRA_IS_TEST, false);
        File outputFile = CaptureStorage.createNewCaptureFile(this, isTest ? "TEST" : "INTRUDER");

        ImageCapture.OutputFileOptions outputOptions =
                new ImageCapture.OutputFileOptions.Builder(outputFile).build();

        imageCapture.takePicture(outputOptions, cameraExecutor, new ImageCapture.OnImageSavedCallback() {
            @Override
            public void onImageSaved(@NonNull ImageCapture.OutputFileResults outputFileResults) {
                Intent broadcast = new Intent(ACTION_CAPTURE_SAVED);
                broadcast.setPackage(getPackageName());
                sendBroadcast(broadcast);
                runOnUiThread(() -> {
                    releaseCameraImmediately();
                    finish();
                    overridePendingTransition(0, 0);
                });
            }

            @Override
            public void onError(@NonNull ImageCaptureException exception) {
                runOnUiThread(() -> {
                    releaseCameraImmediately();
                    finish();
                    overridePendingTransition(0, 0);
                });
            }
        });
    }

    private void releaseCameraImmediately() {
        mainHandler.removeCallbacks(timeoutFinishRunnable);
        if (boundProvider != null) {
            try {
                boundProvider.unbindAll();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        releaseCameraImmediately();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        releaseCameraImmediately();
        if (cameraExecutor != null && !cameraExecutor.isShutdown()) {
            cameraExecutor.shutdownNow();
        }
        overridePendingTransition(0, 0);
    }
}
