import com.zyro.downloader.PlayableMediaPolicy;

/** Regression tests for extractor-profile fallback decisions. */
public class PlayableMediaPolicyTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean actual, boolean expected) {
        if (actual == expected) passed++;
        else {
            failed++;
            System.out.println("FAIL " + name + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        check("thumbnail jpg is not playable video", PlayableMediaPolicy.isPlayableAudioVideo("jpg", "none", "none"), false);
        check("thumbnail webp is not playable video", PlayableMediaPolicy.isPlayableAudioVideo("webp", "none", "none"), false);
        check("video codec is playable", PlayableMediaPolicy.isPlayableAudioVideo("mp4", "avc1.64001f", "none"), true);
        check("audio codec is playable", PlayableMediaPolicy.isPlayableAudioVideo("m4a", "none", "mp4a.40.2"), true);
        check("missing codecs are not playable", PlayableMediaPolicy.isPlayableAudioVideo("mp4", "none", "none"), false);
        check("null codecs are not playable", PlayableMediaPolicy.isPlayableAudioVideo("mp4", "null", "null"), false);
        System.out.println("Playable media policy: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
