import com.zyro.downloader.MediaSizeEstimator;

public class MediaSizeEstimatorTest {
    private static int passed;
    private static int failed;

    private static void check(String name, long actual, long expected) {
        if (actual == expected) passed++;
        else {
            failed++;
            System.out.println("FAIL " + name + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        check("exact size has priority", MediaSizeEstimator.estimateBytes(1234, 5678, 60, 1000), 1234);
        check("approximate size is second priority", MediaSizeEstimator.estimateBytes(-1, 5678, 60, 1000), 5678);
        check("duration and bitrate estimate", MediaSizeEstimator.estimateBytes(-1, -1, 60, 1000), 7500000);
        check("missing duration has no estimate", MediaSizeEstimator.estimateBytes(-1, -1, 0, 1000), -1);
        check("missing bitrate has no estimate", MediaSizeEstimator.estimateBytes(-1, -1, 60, 0), -1);
        check("invalid bitrate has no estimate", MediaSizeEstimator.estimateBytes(-1, -1, 60, Double.NaN), -1);
        System.out.println("Media size estimator: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
