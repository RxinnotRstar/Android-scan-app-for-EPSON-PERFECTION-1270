package com.rxinns.epson1270;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/** Extracts the minimal SANE rootfs once and builds proot commands without LD_PRELOAD or root. */
public class ProotEnv {
    public interface Progress { void log(String msg); }

    private final Context ctx;
    private final File baseDir;
    private final File unpackDir;
    private final File rootfs;
    private final File workDir;
    private final File tmpDir;

    public ProotEnv(Context ctx) {
        this.ctx = ctx;
        this.baseDir = new File(ctx.getFilesDir(), "epsonroot");
        this.unpackDir = new File(baseDir, "unpack");
        this.rootfs = new File(unpackDir, "rootfs");
        this.workDir = new File(baseDir, "work");
        this.tmpDir = new File(ctx.getCacheDir(), "proot-tmp");
    }

    public File getWorkDir() { return workDir; }

    private File versionFile() { return new File(baseDir, ".rootfs.version"); }

    private String assetVersion() throws IOException {
        InputStream in = ctx.getAssets().open("rootfs.version");
        BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        String s = br.readLine();
        br.close();
        return s == null ? "" : s.trim();
    }

    private String readMarker() {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(versionFile()), "UTF-8"));
            String s = br.readLine();
            br.close();
            return s == null ? "" : s.trim();
        } catch (Exception e) { return ""; }
    }

    private boolean isReady() {
        return new File(rootfs, "usr/bin/scanimage").isFile() &&
               new File(rootfs, "usr/lib/aarch64-linux-gnu/sane/libsane-snapscan.so.1.2.1").isFile() &&
               new File(rootfs, "usr/share/sane/snapscan/esfw3e.bin").isFile() &&
               new File(rootfs, "usr/bin/usbfd_exec").isFile() &&
               new File(rootfs, "usr/bin/pnm2img").isFile();
    }

    public synchronized boolean prepare(Progress p) throws Exception {
        baseDir.mkdirs(); workDir.mkdirs(); tmpDir.mkdirs();
        String want = assetVersion();
        if (isReady() && want.equals(readMarker())) {
            p.log("运行环境已就绪（版本指纹一致，无需重解压）");
            return true;
        }
        p.log("首次或环境已更新：正在解压精简 SANE 环境…");
        deleteRecursive(unpackDir);
        unpackDir.mkdirs();
        File tar = new File(baseDir, "rootfs.tar.gz");
        InputStream in = ctx.getAssets().open("rootfs.tar.gz");
        OutputStream out = new FileOutputStream(tar);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close(); in.close();

        List<String> cmd = new ArrayList<String>();
        cmd.add("/system/bin/toybox");
        cmd.add("tar");
        cmd.add("-xzf");
        cmd.add(tar.getAbsolutePath());
        cmd.add("-C");
        cmd.add(unpackDir.getAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream()));
        String line;
        StringBuilder last = new StringBuilder();
        while ((line = br.readLine()) != null) {
            last.append(line).append('\n');
            if (last.length() > 3000) last.delete(0, last.length() - 2000);
        }
        int code = proc.waitFor();
        tar.delete();
        if (code != 0) p.log("toybox tar 退出码=" + code + "（老版本 chown 警告，继续检查文件完整性）");
        // Recreate the 4 top-level symlinks natively as App uid (avoids toybox tar symlink target checks).
        makeLink("usr/bin", new File(rootfs, "bin"));
        makeLink("usr/lib", new File(rootfs, "lib"));
        makeLink("usr/sbin", new File(rootfs, "sbin"));
        makeLink("../usr/share/zoneinfo/Etc/UTC", new File(rootfs, "etc/localtime"));
        new File(rootfs, "tmp").setWritable(true, false);
        new File(rootfs, "tmp").setExecutable(true, false);
        new File(rootfs, "tmp").setReadable(true, false);
        if (!isReady()) throw new IOException("rootfs 解压失败 exit=" + code + "，缺少文件: " + last);
        FileOutputStream vo = new FileOutputStream(versionFile());
        vo.write((want + "\n").getBytes("UTF-8"));
        vo.close();
        p.log("精简 SANE 环境解压完成");
        return true;
    }

    private void copyAsset(String name, File dst) { /* intentionally unused: no hook library */ }

    private List<String> commonProotPrefix() { return commonProotPrefix(workDir); }

    private List<String> commonProotPrefix(File hostWorkDir) {
        List<String> cmd = new ArrayList<String>();
        File nativeDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        cmd.add(new File(nativeDir, "libproot_exec.so").getAbsolutePath());
        cmd.add("--root-id");
        cmd.add("--link2symlink");
        cmd.add("--kill-on-exit");
        cmd.add("-r"); cmd.add(rootfs.getAbsolutePath());
        cmd.add("-w"); cmd.add("/");
        cmd.add("-b"); cmd.add("/dev");
        cmd.add("-b"); cmd.add("/proc");
        cmd.add("-b"); cmd.add("/sys");
        cmd.add("-b"); cmd.add(hostWorkDir.getAbsolutePath() + ":/workspace");
        cmd.add("/usr/bin/env");
        cmd.add("-i");
        cmd.add("HOME=/root");
        cmd.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
        cmd.add("LANG=C.UTF-8");
        cmd.add("TMPDIR=/tmp");
        return cmd;
    }

    private ProcessBuilder wrapBuilder(List<String> cmd) {
        File nativeDir = new File(ctx.getApplicationInfo().nativeLibraryDir);
        List<String> wrapped = new ArrayList<String>();
        wrapped.add(new File(nativeDir, "libjobexec.so").getAbsolutePath());
        wrapped.addAll(cmd);
        ProcessBuilder pb = new ProcessBuilder(wrapped);
        pb.redirectErrorStream(true);
        pb.environment().put("PROOT_LOADER", new File(nativeDir, "libproot_loader.so").getAbsolutePath());
        pb.environment().put("PROOT_TMP_DIR", tmpDir.getAbsolutePath());
        pb.environment().put("TMPDIR", tmpDir.getAbsolutePath());
        pb.environment().remove("LD_PRELOAD");
        return pb;
    }

    public ProcessBuilder buildProot(String sockName, String[] innerCmd) {
        return buildProot(sockName, innerCmd, workDir);
    }

    public ProcessBuilder buildProot(String sockName, String[] innerCmd, File hostWorkDir) {
        List<String> cmd = commonProotPrefix(hostWorkDir);
        cmd.add("/usr/bin/usbfd_exec");
        cmd.add(sockName);
        for (String s : innerCmd) cmd.add(s);
        return wrapBuilder(cmd);
    }

    public ProcessBuilder buildLocalProot(String[] innerCmd) {
        return buildLocalProot(innerCmd, workDir);
    }

    public ProcessBuilder buildLocalProot(String[] innerCmd, File hostWorkDir) {
        List<String> cmd = commonProotPrefix(hostWorkDir);
        for (String s : innerCmd) cmd.add(s);
        return wrapBuilder(cmd);
    }

    private static void makeLink(String target, File link) throws Exception {
        if (java.nio.file.Files.isSymbolicLink(link.toPath()) || link.exists()) link.delete();
        android.system.Os.symlink(target, link.getAbsolutePath());
    }

    private static void deleteRecursive(File f) {
        if (f == null) return;
        if (java.nio.file.Files.isSymbolicLink(f.toPath())) { f.delete(); return; }
        if (!f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRecursive(k);
        f.delete();
    }
}
