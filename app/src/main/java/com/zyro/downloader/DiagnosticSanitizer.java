package com.zyro.downloader;

import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Conservative export sanitizer for diagnostic text and serialized JSON. */
public final class DiagnosticSanitizer {
    private DiagnosticSanitizer() {}

    private static final Pattern SECRET_FIELD = Pattern.compile(
        "(?i)(\\\"?(?:cookie2?|set-cookie|authorization|proxy-authorization|token|access_token|refresh_token|id_token|api[_-]?key|password|passwd|secret|session(?:id)?|auth(?:orization)?[_-]?header)\\\"?\\s*[:=]\\s*)(\\\"[^\\\"]*\\\"|[^,}\\s]+)");
    private static final Pattern HEADER_LINE = Pattern.compile(
        "(?im)^(?:cookie2?|set-cookie|authorization|proxy-authorization|x-[a-z0-9-]*(?:token|key|auth)[a-z0-9-]*)\\s*:\\s*[^\\r\\n]*");
    private static final Pattern URL_QUERY_OR_FRAGMENT = Pattern.compile(
        "(https?://[^\\s\\\"'<>?#]+)(?:\\?[^\\s\\\"'<>#]*(?:#[^\\s\\\"'<>]*)?|#[^\\s\\\"'<>]*)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile(
        "(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b");
    private static final Pattern PHONE = Pattern.compile(
        "(?<![A-Za-z0-9])(?:\\+?\\d[\\d .()\\-]{7,}\\d)(?![A-Za-z0-9])");
    private static final Pattern VERSION_FIELD = Pattern.compile(
        "(?i)(\\\"(?:yt_dlp_version|python_version|curl_cffi_version|app_version)\\\"\\s*:\\s*\\\")([0-9][0-9A-Za-z.+_-]{0,79})(\\\")");

    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) return "";
        java.util.List<String> versions = new java.util.ArrayList<>();
        Matcher versionMatcher = VERSION_FIELD.matcher(input);
        StringBuffer protectedText = new StringBuffer();
        while (versionMatcher.find()) {
            String token = "__ZYRO_VERSION_" + versions.size() + "__";
            versions.add(versionMatcher.group(2));
            versionMatcher.appendReplacement(protectedText,
                Matcher.quoteReplacement(versionMatcher.group(1) + token + versionMatcher.group(3)));
        }
        versionMatcher.appendTail(protectedText);
        String value = HEADER_LINE.matcher(protectedText.toString()).replaceAll("[redacted-header]");
        value = SECRET_FIELD.matcher(value).replaceAll("$1\\\"[redacted]\\\"");
        value = URL_QUERY_OR_FRAGMENT.matcher(value).replaceAll("$1?[redacted]");
        value = EMAIL.matcher(value).replaceAll("[redacted-email]");
        value = PHONE.matcher(value).replaceAll("[redacted-phone]");
        for (int i = 0; i < versions.size(); i++) {
            value = value.replace("__ZYRO_VERSION_" + i + "__", versions.get(i));
        }
        return value.length() > 20000 ? value.substring(0, 20000) : value;
    }
}
