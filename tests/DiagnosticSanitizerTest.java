import com.zyro.downloader.DiagnosticSanitizer;

public final class DiagnosticSanitizerTest {
    public static void main(String[] args) {
        String source = "{\"cookie\":\"session=COOKIE_SECRET\",\"Authorization\":\"Bearer AUTH_SECRET\","
            + "\"access_token\":\"TOKEN_SECRET\",\"api_key\":\"KEY_SECRET\","
            + "\"url\":\"https://example.com/watch?id=PRIVATE_QUERY\","
            + "\"email\":\"owner@example.com\",\"phone\":\"+1 202 555 0198\"}";
        String clean = DiagnosticSanitizer.sanitize(source);
        for (String secret : new String[]{"COOKIE_SECRET", "AUTH_SECRET", "TOKEN_SECRET",
                "KEY_SECRET", "PRIVATE_QUERY", "owner@example.com", "+1 202 555 0198"}) {
            if (clean.contains(secret)) throw new AssertionError("Sensitive value leaked: " + secret);
        }
        String header = DiagnosticSanitizer.sanitize("Authorization: Bearer HEADER_SECRET\\nCookie: SID=COOKIE_LINE");
        if (header.contains("HEADER_SECRET") || header.contains("COOKIE_LINE"))
            throw new AssertionError("Header value leaked");
        String safe = DiagnosticSanitizer.sanitize("HTTP 403 while reading https://example.com/video");
        if (!safe.contains("HTTP 403") || !safe.contains("example.com"))
            throw new AssertionError("Useful diagnostic context was lost");
        String version = DiagnosticSanitizer.sanitize("{\"yt_dlp_version\":\"2026.12.12\"}");
        if (!version.contains("2026.12.12"))
            throw new AssertionError("yt-dlp version was incorrectly redacted: " + version);
        String signedUrl = DiagnosticSanitizer.sanitize(
            "failed https://example.com/watch?id=123&token=SIGNED_SECRET#private-fragment");
        if (signedUrl.contains("id=123") || signedUrl.contains("SIGNED_SECRET")
                || signedUrl.contains("private-fragment") || !signedUrl.contains("example.com"))
            throw new AssertionError("Signed URL data was not safely redacted: " + signedUrl);
        System.out.println("DiagnosticSanitizerTest: PASS");
    }
}
