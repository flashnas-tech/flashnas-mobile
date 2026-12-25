package com.hea.cli.tailcat;

/** Internal C ABI bridge. Loading is lazy, retained for process lifetime; creates no peer.
 * Calls may block: the KMP owner supplies IO threads, cancellation and handle lifetime.
 * No raw provider error messages or capabilities are returned to UI or logs.
 */
public final class NativeTailcat {
    static { System.loadLibrary("flashnas_tailcat_jni"); }
    private NativeTailcat() {}
    public static native int abiVersion();
    /** [status, opaque handle]; even a successful cancelled call must release its handle. */
    public static native long[] token(long timeoutNanos);
    public static native int cancel(long token);
    public static native int close(long handle);
    /** UTF-8 JSON; no NUL bytes. */
    public static native long[] client(byte[] config);
    public static native long[] dial(long client, long token, int port);
    /** Official discovery response only; packed status/count, bounded caller buffer. */
    public static native long probePath(long client, long token, byte[] output);
    /** Upper 32 bits: status. Lower 32 bits: byte count, including on errors. */
    public static native long read(long connection, long token, byte[] bytes, int offset, int length);
    public static native long write(long connection, long token, byte[] bytes, int offset, int length);
    public static native int closeWrite(long connection, long token);
}
