import com.zyro.downloader.UpdateChecksum;

public final class UpdateChecksumTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    public static void main(String[] args) {
        String arm = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String x86 = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        String manifest = arm + "  Zyro-Downloader-v1.6.16-arm64-v8a.apk\n"
            + x86 + " *Zyro-Downloader-v1.6.16-x86_64.apk\n";
        check(arm.equals(UpdateChecksum.findSha256(manifest, "Zyro-Downloader-v1.6.16-arm64-v8a.apk")),
            "ARM64 checksum must match its filename");
        check(x86.equals(UpdateChecksum.findSha256(manifest, "Zyro-Downloader-v1.6.16-x86_64.apk")),
            "x86_64 checksum must match its filename");
        check("".equals(UpdateChecksum.findSha256(manifest, "other.apk")),
            "Unknown filename must not receive another APK's checksum");
        check("".equals(UpdateChecksum.findSha256(arm, "Zyro-Downloader-v1.6.16-arm64-v8a.apk")),
            "Hash without filename must not be accepted");
        check(arm.equals(UpdateChecksum.findSha256("  "+arm+"  ./dist/Zyro-Downloader-v1.6.16-arm64-v8a.apk  ",
            "Zyro-Downloader-v1.6.16-arm64-v8a.apk")), "Path-prefixed checksum entry must match basename");
        System.out.println("UpdateChecksumTest: 5 checks passed");
    }
}
