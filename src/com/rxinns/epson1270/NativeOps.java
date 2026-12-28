package com.rxinns.epson1270;

import java.io.FileDescriptor;

public final class NativeOps {
    static { System.loadLibrary("usbfd"); }
    private NativeOps() {}
    public static native int processPid(Process p);
    public static native boolean killGroup(int pgid, int sig);
    public static native int usbResetFd(int fd);
}
