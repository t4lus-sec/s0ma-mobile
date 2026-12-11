package com.s0ma.mobile;

public final class NativeBridge {
    static {
        System.loadLibrary("s0ma_mobile");
    }

    public interface SessionCallback {
        void onAttachEvent(String jsonLine);
        void onTerminalOutput(byte[] data);
        void onStateChanged(String state, String detail);
        void onClipboardCopy(String text);
    }

    public static native String nativeInit(String configDir);

    public static native String nativeValidateWgConfig(String wgText);

    public static native String nativeParseServerPin(String rawPinOrJson);

    public static native boolean nativeConnect(
            String host,
            int port,
            String serverPin,
            String wgText,
            int wgMode,
            String deviceName,
            SessionCallback callback
    );

    public static native boolean nativeSendAttachJson(String jsonLine);

    public static native boolean nativeOpenTerm(int cols, int rows, int xpixel, int ypixel);

    public static native void nativeCloseTerm();

    public static native void nativeSendInput(byte[] data);

    public static native void nativeResize(int cols, int rows, int xpixel, int ypixel);

    public static native void nativeDisconnect();
}
