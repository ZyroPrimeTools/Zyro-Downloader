package com.zyro.downloader;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Installs the pinned ARM64 QuickJS command-line runtime into private executable storage. */
public final class PlatformRuntimeAssets {
    private static final String QJS_ASSET = "runtime/arm64-v8a/qjs";
    private static volatile String lastVersion = "";
    private static volatile String lastError = "qjs not checked";
    public static String lastVersion() { return lastVersion; }
    public static String lastError() { return lastError; }

    private PlatformRuntimeAssets() { }

    public static File installQuickJs(Context context) {
        boolean arm64 = false;
        for (String abi : Build.SUPPORTED_ABIS) if ("arm64-v8a".equals(abi)) arm64 = true;
        if (!arm64) { lastError = "QuickJS asset is only built for arm64-v8a"; return null; }
        File bin = new File(context.getFilesDir(), "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) { lastError = "Could not create private files/bin directory"; return null; }
        File target = new File(bin, "qjs");
        File temp = new File(bin, "qjs.tmp");
        try (InputStream input = context.getAssets().open(QJS_ASSET);
             FileOutputStream output = new FileOutputStream(temp, false)) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
            if (target.exists() && !target.delete()) throw new java.io.IOException("Could not replace existing qjs executable");
            if (!temp.renameTo(target)) throw new java.io.IOException("Could not atomically install qjs executable");
            try {
                android.system.Os.chmod(target.getAbsolutePath(), 0755);
            } catch (Exception chmodError) {
                target.setReadable(true, true);
                target.setWritable(false, true);
                target.setExecutable(true, true);
            }
            if (!target.isFile() || !target.canExecute()) {
                lastError = "qjs file is missing or not executable";
                return null;
            }
            Process process = new ProcessBuilder(target.getAbsolutePath(), "--version")
                .redirectErrorStream(true).start();
            process.waitFor();
            ByteArrayOutputStream versionOutput = new ByteArrayOutputStream();
            try (InputStream stream = process.getInputStream()) {
                byte[] readBuffer = new byte[256];
                int readCount;
                while ((readCount = stream.read(readBuffer)) != -1) versionOutput.write(readBuffer, 0, readCount);
            }
            String version = new String(versionOutput.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0 || version.isEmpty()) {
                lastError = "qjs --version failed (exit " + process.exitValue() + ")";
                return null;
            }
            lastVersion = version.substring(0, Math.min(160, version.length()));
            lastError = "";
            return target;
        } catch (Exception error) {
            if (temp.exists()) temp.delete();
            lastError = error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
            return null;
        }
    }
}
