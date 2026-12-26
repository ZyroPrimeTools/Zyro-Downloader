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
        System.out.println("DiagnosticSanitizerTest: PASS");
    }
}
