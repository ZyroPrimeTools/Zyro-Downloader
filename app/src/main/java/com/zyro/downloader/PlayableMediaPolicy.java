package com.zyro.downloader;

import java.util.Locale;

/**
 * Shared format predicate used when deciding whether an extractor profile
 * exposed downloadable media. Image thumbnails must not count as playable
 * audio/video streams, otherwise provider fallback logic can be skipped.
 */
public final class PlayableMediaPolicy {
    private PlayableMediaPolicy() { }

    public static boolean isPlayableAudioVideo(String mediaUrl, String extension, String videoCodec, String audioCodec) {
        if (mediaUrl == null || mediaUrl.trim().isEmpty()) return false;
        boolean hasMediaCodec = hasCodec(videoCodec) || hasCodec(audioCodec);
        if (isImageExtension(extension)
                && !("gif".equalsIgnoreCase(extension) && hasMediaCodec)) return false;
        return hasMediaCodec;
    }

    private static boolean isImageExtension(String extension) {
        if (extension == null) return false;
        String ext = extension.toLowerCase(Locale.US);
        return "jpg".equals(ext) || "jpeg".equals(ext) || "png".equals(ext)
            || "gif".equals(ext) || "webp".equals(ext) || "bmp".equals(ext)
            || "svg".equals(ext) || "heic".equals(ext) || "heif".equals(ext)
            || "avif".equals(ext) || "tiff".equals(ext) || "tif".equals(ext);
    }

    private static boolean hasCodec(String codec) {
        return codec != null && !codec.trim().isEmpty()
            && !"none".equalsIgnoreCase(codec) && !"null".equalsIgnoreCase(codec);
    }
}
