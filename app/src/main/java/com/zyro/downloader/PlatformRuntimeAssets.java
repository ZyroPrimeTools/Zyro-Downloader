package com.zyro.downloader;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** Installs the pinned ARM64 QuickJS command-line runtime into private executable storage. */
public final class PlatformRuntimeAssets {
    private static final String QJS_ASSET = "runtime/arm64-v8a/qjs";

    private PlatformRuntimeAssets() { }

    public static File installQuickJs(Context context) {
        boolean arm64 = false;
        for (String abi : Build.SUPPORTED_ABIS) if ("arm64-v8a".equals(abi)) arm64 = true;
        if (!arm64) return null;
        File bin = new File(context.getFilesDir(), "bin");
        if (!bin.isDirectory() && !bin.mkdirs()) return null;
        File target = new File(bin, "qjs");
        File temp = new File(bin, "qjs.tmp");
        try (InputStream input = context.getAssets().open(QJS_ASSET);
             FileOutputStream output = new FileOutputStream(temp, false)) {
            byte[] buffer = new byte[16 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
            if (target.exists() && !target.delete()) return null;
            if (!temp.renameTo(target)) return null;
            target.setReadable(false, false);
            target.setReadable(true, true);
            target.setWritable(false, true);
            target.setExecutable(true, true);
            return target.isFile() && target.canExecute() ? target : null;
        } catch (Exception ignored) {
            if (temp.exists()) temp.delete();
            return target.isFile() && target.canExecute() ? target : null;
        }
    }
}
