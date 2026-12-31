package com.plza.recomp;

import android.view.Surface;

public final class NativeHost {
    private static boolean loaded;

    private NativeHost() {}

    public static synchronized void load() {
        if (loaded) return;
        System.loadLibrary("nxhost");
        System.loadLibrary("plza_jni");
        loaded = true;
    }

    public static native int start(String[] args, String[] env, String logPath, String cwd);
    public static native void note(String line);
    public static native void setSurface(Surface surface);
    public static native boolean hasInput();

    public static native int deviceAdded(int device, String name, boolean labelled);
    public static native void deviceRemoved(int device);
    public static native void deviceSetup(int device, String map, float deadzoneLeft, float deadzoneRight, float rangeLeft, float rangeRight, int invertRight);
    public static native int devicePlayer(int device);
    public static native boolean key(int device, int keyCode, boolean down);
    public static native boolean axes(int device, int[] axes, float[] values);
    public static native boolean padMotion(int device, float ax, float ay, float az, float gx, float gy, float gz);

    public static native void touch2(int action, int pointer, float x, float y, float size);
    public static native void touchTune(int pair, int diagonal, boolean dpadSlide, int method, int contact);
    public static native void touchInvert(int bits);
    public static native void touchLayout(float viewW, float viewH, float picX, float picY, float picW, float picH);
    public static native void touchControlsEnable(boolean on);
    public static native int touchControlsSet(float[] controls);
    public static native boolean touchDpadShape(int i, float wide, float tall, boolean centre);
    public static native void touchControlsState(long[] pressed, float[] stick);

    public static native boolean motionStart();
    public static native void motionStop();
    public static native void motionSens(float factor);
    public static native void motionRotation(int rotation);

    public static native boolean setRumbleListener(Object listener);
    public static native void rumbleRoute(int player, boolean on);

    public static native void lifecycle(int event);
    public static native int paused();
    public static native void audioInterrupt(boolean on);
    public static native void audioRouteChanged();
    public static native void presentationDeadlineSet(long deadlineNanos);

    public static native boolean fps(float[] out);
    public static native void fpsCapSet(int fps);
    public static native void fpsLimitSet(int fps);
    public static native void frameGenSet(boolean on, int multiplier, int targetRate, int flowPct);
    public static native void frameGenBackendSet(String name);
    public static native String frameGenStatus();
    public static native String frameGenBackend();

    public static native long prewarmProgress();
    public static native void prewarmSkip();
    public static native int warmStatus();

    public static native int pinThreads(boolean separateMain);
    public static native int unpinThreads();
}
