package com.rxinns.epson1270;

import android.hardware.usb.UsbDeviceConnection;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.io.FileDescriptor;

/** Serves one UsbManager-owned fd per Unix-socket connection via SCM_RIGHTS (official cross-process fd passing). */
public class UsbFdServer {
    static { System.loadLibrary("usbfd"); }
    private static native boolean nativeSendFd(FileDescriptor sockFd, int usbFd);
    public interface Log { void log(String s); }

    private static LocalSocket keepAlive;
    private final LocalSocket server = new LocalSocket(LocalSocket.SOCKET_STREAM);
    private final UsbDeviceConnection conn;
    private final Log logger;
    private volatile boolean running = true;
    private volatile FileDescriptor listenFd;
    private Thread thread;

    public UsbFdServer(String sockName, UsbDeviceConnection conn, Log logger) throws Exception {
        this.conn = conn;
        this.logger = logger;
        server.bind(new LocalSocketAddress(sockName, LocalSocketAddress.Namespace.ABSTRACT));
        keepAlive = server;
        listenFd = server.getFileDescriptor();
        Os.listen(listenFd, 8);
        thread = new Thread(new Runnable() { public void run() { loop(); } }, "usb-fd-server");
        thread.setDaemon(true);
        thread.start();
    }

    private void loop() {
        while (running) {
            FileDescriptor cfd = null;
            try {
                cfd = Os.accept(listenFd, null);
                int realFd = conn.getFileDescriptor();
                boolean ok = nativeSendFd(cfd, realFd);
                logger.log((ok ? "已通过 JNI 向 guest 发送 USB fd" : "JNI 发送 USB fd 失败") + "（原 fd=" + realFd + "）");
            } catch (Throwable t) {
                if (running) logger.log("USB fd socket 异常: " + t);
            } finally {
                if (cfd != null) try { Os.close(cfd); } catch (Exception ignored) {}
            }
        }
    }

    public void stop() {
        running = false;
        try { server.close(); } catch (Exception ignored) {}
        if (keepAlive == server) keepAlive = null;
    }
}
