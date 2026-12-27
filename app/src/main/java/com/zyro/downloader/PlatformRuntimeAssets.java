package com.zyro.downloader;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/** Resolves the packaged ARM64 QuickJS executable from Android's extracted native-library directory. */
public final class PlatformRuntimeAssets {
    private static volatile String lastVersion = "";
    private static volatile String lastError = "qjs not checked";
    public static String lastVersion() { return lastVersion; }
    public static String lastError() { return lastError; }

    private PlatformRuntimeAssets() { }

    public static File installQuickJs(Context context) {
        File target = new File(context.getApplicationInfo().nativeLibraryDir, "libqjs.so");
        if (!target.isFile()) {
            lastError = "native QuickJS library missing: " + target.getAbsolutePath();
            return null;
        }
        if (!target.canExecute()) {
            lastError = "native QuickJS is not executable: " + target.getAbsolutePath();
            return null;
        }
        Process process = null;
        try {
            process = new ProcessBuilder(target.getAbsolutePath(), "--version")
                .redirectErrorStream(true).start();
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                lastError = "qjs --version timed out after 8 seconds: " + target.getAbsolutePath();
                return null;
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (InputStream stream = process.getInputStream()) {
                byte[] buffer = new byte[512];
                int count;
                while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            String result = new String(output.toByteArray(), java.nio.charset.StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0 || result.isEmpty()) {
                lastError = "qjs --version exit=" + process.exitValue() + " output="
                    + result.substring(0, Math.min(500, result.length()));
                return null;
            }
            lastVersion = result.substring(0, Math.min(160, result.length()));
            lastError = "";
            return target;
        } catch (Exception error) {
            if (process != null) process.destroyForcibly();
            lastError = error.getClass().getName() + ": " + String.valueOf(error.getMessage())
                + " [path=" + target.getAbsolutePath() + "]";
            return null;
        }
    }
}
