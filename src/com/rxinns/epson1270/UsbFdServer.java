package com.rxinns.epson1270;

import android.hardware.usb.UsbDeviceConnection;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.StructCmsghdr;
import android.system.StructMsghdr;

import java.io.FileDescriptor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Serves one UsbManager-owned fd per Unix-socket connection via SCM_RIGHTS (official cross-process fd passing). */
public class UsbFdServer {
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
                byte[] payload = new byte[]{(byte) '1'};
                byte[] fdBytes = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder()).putInt(realFd).array();
                StructCmsghdr cmsg = new StructCmsghdr(1, 1, fdBytes); // SOL_SOCKET, SCM_RIGHTS
                StructMsghdr msg = new StructMsghdr(null, new ByteBuffer[]{ByteBuffer.wrap(payload)},
                        new StructCmsghdr[]{cmsg}, 0);
                Os.sendmsg(cfd, msg, 0);
                logger.log("SCM_RIGHTS 已向 guest 发送 USB fd（原 fd=" + realFd + "）");
            } catch (Throwable t) {
                if (running) logger.log("USB fd socket 异常: " + t);
            } finally {
                if (cfd != null) try { Os.close(cfd); } catch (Exception ignored) {}
            }
        }
    }

    public void stop() {
        running = false;
        try { Os.close(listenFd); } catch (Exception ignored) {}
        if (keepAlive == server) keepAlive = null;
    }
}
