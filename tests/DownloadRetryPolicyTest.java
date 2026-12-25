import com.zyro.downloader.DownloadRetryPolicy;

public class DownloadRetryPolicyTest {
    static int passed = 0, failed = 0;
    static void check(String name, long actual, long expected) {
        if (actual == expected) passed++;
        else { failed++; System.out.println("FAIL " + name + ": expected=" + expected + " actual=" + actual); }
    }
    public static void main(String[] args) {
        check("retry seconds parsed", DownloadRetryPolicy.parseRetryAfterMillis("12", 1_000L), 12_000L);
        check("retry zero parsed", DownloadRetryPolicy.parseRetryAfterMillis("0", 1_000L), 0L);
        check("retry-after invalid ignored", DownloadRetryPolicy.parseRetryAfterMillis("later", 1_000L), -1L);
        check("retry-after HTTP date parsed",
            DownloadRetryPolicy.parseRetryAfterMillis("Thu, 1 Jan 1970 00:00:10 GMT", 1_000L), 9_000L);
        check("retry-after capped", DownloadRetryPolicy.parseRetryAfterMillis("999", 1_000L), 60_000L);
        check("backoff first attempt", DownloadRetryPolicy.backoffMillis(0), 2_000L);
        check("backoff increases", DownloadRetryPolicy.backoffMillis(1), 4_000L);
        check("server retry-after respected", DownloadRetryPolicy.backoffMillis(0, 12_000L), 12_000L);
        check("retry-after does not reduce backoff", DownloadRetryPolicy.backoffMillis(2, 1_000L), 8_000L);
        System.out.println("Retry policy: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}