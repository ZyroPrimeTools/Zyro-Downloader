package com.zyro.downloader;

/** Strict parser for GNU sha256sum-style release manifests. */
public final class UpdateChecksum {
    private UpdateChecksum() { }

    public static String findSha256(String manifest, String expectedFileName) {
        if (manifest == null || expectedFileName == null || expectedFileName.trim().isEmpty()) return "";
        String expected = expectedFileName.trim();
        String[] lines = manifest.split("\\r?\\n");
        for (String line : lines) {
            if (line == null) continue;
            String value = line.trim();
            if (value.isEmpty()) continue;
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("^([a-fA-F0-9]{64})\\s+\\*?(.+?)\\s*$").matcher(value);
            if (!matcher.matches()) continue;
            String fileName = matcher.group(2).trim();
            int slash = Math.max(fileName.lastIndexOf('/'), fileName.lastIndexOf('\\\\'));
            if (slash >= 0) fileName = fileName.substring(slash + 1);
            if (expected.equalsIgnoreCase(fileName)) return matcher.group(1).toLowerCase(java.util.Locale.US);
        }
        return "";
    }
}
