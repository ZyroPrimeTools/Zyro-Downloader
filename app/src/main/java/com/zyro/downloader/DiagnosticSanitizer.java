package com.zyro.downloader;

import java.util.regex.Pattern;

/** Conservative export sanitizer for diagnostic text and serialized JSON. */
public final class DiagnosticSanitizer {
    private DiagnosticSanitizer() {}

    private static final Pattern SECRET_FIELD = Pattern.compile(
        "(?i)(\\\"?(?:cookie2?|set-cookie|authorization|proxy-authorization|token|access_token|refresh_token|id_token|api[_-]?key|password|passwd|secret|session(?:id)?|auth(?:orization)?[_-]?header)\\\"?\\s*[:=]\\s*)(\\\"[^\\\"]*\\\"|[^,}\\s]+)");
    private static final Pattern HEADER_LINE = Pattern.compile(
        "(?im)^(?:cookie2?|set-cookie|authorization|proxy-authorization|x-[a-z0-9-]*(?:token|key|auth)[a-z0-9-]*)\\s*:\\s*[^\\r\\n]*");
    private static final Pattern URL_QUERY = Pattern.compile(
        "(https?://[^\\s\\\"'<>?]+)\\?[^\\s\\\"'<>]*", Pattern.CASE_INSENSITIVE);
    private static final Pattern EMAIL = Pattern.compile(
        "(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b");
    private static final Pattern PHONE = Pattern.compile(
        "(?<![A-Za-z0-9])(?:\\+?\\d[\\d .()\\-]{7,}\\d)(?![A-Za-z0-9])");

    public static String sanitize(String input) {
        if (input == null || input.isEmpty()) return "";
        String value = HEADER_LINE.matcher(input).replaceAll("[redacted-header]");
        value = SECRET_FIELD.matcher(value).replaceAll("$1\"[redacted]\"");
        value = URL_QUERY.matcher(value).replaceAll("$1?[redacted]");
        value = EMAIL.matcher(value).replaceAll("[redacted-email]");
        value = PHONE.matcher(value).replaceAll("[redacted-phone]");
        return value.length() > 20000 ? value.substring(0, 20000) : value;
    }
}
