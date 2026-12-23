package com.zyro.downloader;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import com.arthenica.ffmpegkit.FFmpegKit;
import com.arthenica.ffmpegkit.FFmpegSession;
import com.arthenica.ffmpegkit.ReturnCode;

import java.io.File;
import java.io.IOException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.Locale;

/** Genuinely working local media tools. No fake conversions. */
public final class MediaTools {
    private MediaTools() {}

    public static String displayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (Exception ignored) { }
        String seg = uri.getLastPathSegment();
        return seg == null ? "file" : seg;
    }

    public static long fileSize(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getLong(0);
        } catch (Exception ignored) { }
        return -1;
    }

    public static String mediaInfo(Context ctx, Uri uri) {
        StringBuilder sb = new StringBuilder();
        sb.append(displayName(ctx, uri)).append("\n");
        String type = ctx.getContentResolver().getType(uri);
        sb.append("Type: ").append(type == null ? "Unknown" : type).append("\n");
        long size = fileSize(ctx, uri);
        sb.append("Size: ").append(LinkLogic.formatSize(size)).append("\n");
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (dur != null) sb.append("Duration: ")
                .append(LinkLogic.formatDuration(Long.parseLong(dur))).append("\n");
            String w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            String h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            if (w != null && h != null) sb.append("Resolution: ").append(w).append(" x ").append(h).append("\n");
            String br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
            if (br != null) {
                long bps = Long.parseLong(br);
                sb.append("Bitrate: ").append(String.format(Locale.US, "%.0f kbps", bps / 1000.0)).append("\n");
            }
            String title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
            if (title != null && !title.isEmpty()) sb.append("Title: ").append(title).append("\n");
            String artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (artist != null && !artist.isEmpty()) sb.append("Artist: ").append(artist).append("\n");
            String album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM);
            if (album != null && !album.isEmpty()) sb.append("Album: ").append(album).append("\n");
            String genre = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE);
            if (genre != null && !genre.isEmpty()) sb.append("Genre: ").append(genre).append("\n");
            String year = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR);
            if (year != null && !year.isEmpty()) sb.append("Year: ").append(year).append("\n");
            String composer = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER);
            if (composer != null && !composer.isEmpty()) sb.append("Composer: ").append(composer).append("\n");
            String fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE);
            if (fps != null && !fps.isEmpty()) sb.append("Frame rate: ").append(fps).append(" fps\n");
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (rot != null && !rot.isEmpty() && !"0".equals(rot)) sb.append("Rotation: ").append(rot).append(" degrees\n");
        } catch (Exception e) {
            sb.append("No media details found in this file.\n");
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
        // Track-level facts (codec, sample rate, channels) from the file itself.
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(ctx, uri, null);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                sb.append(mime.startsWith("video/") ? "Video track: " : mime.startsWith("audio/") ? "Audio track: " : "Track: ")
                    .append(mime);
                if (f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                    sb.append(", ").append(f.getInteger(MediaFormat.KEY_SAMPLE_RATE)).append(" Hz");
                }
                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                    sb.append(", ").append(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).append(" channel(s)");
                }
                if (f.containsKey(MediaFormat.KEY_BIT_RATE)) {
                    sb.append(", ").append(String.format(Locale.US, "%.0f kbps",
                        f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000.0));
                }
                if (f.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    sb.append(", ").append(f.getInteger(MediaFormat.KEY_FRAME_RATE)).append(" fps");
                }
                sb.append("\n");
            }
        } catch (Exception ignored) {
        } finally {
            ex.release();
        }
        return sb.toString().trim();
    }

    /**
     * Extracts the audio track of a local video into an .m4a file in
     * Download/Zyro/Audio. Works when the audio track is AAC (most MP4/MOV
     * videos). Other codecs are reported honestly instead of faking a file.
     * Returns a user message.
     */
    public static String extractAudio(Context ctx, Uri uri) {
        File input = null, output = null;
        try {
            input = stageForFfmpeg(ctx, uri, "zyro-extract");
            output = File.createTempFile("zyro-extracted", ".m4a", ctx.getCacheDir());
            runFfmpeg("-y -i " + ffq(input) + " -vn -c:a aac -b:a 192k " + ffq(output),
                "This video has no audio track or its audio could not be extracted.");
            String name = baseName(ctx, uri) + ".m4a";
            Uri saved = saveToDownloads(ctx, output, name, "audio/mp4", "Download/Zyro/Audio");
            return saved == null ? "Audio could not be saved." : "Audio saved: " + name + "\nFolder: Download/Zyro/Audio";
        } catch (Exception e) {
            return "Audio extraction failed: " + cleanFfmpegError(e.getMessage());
        } finally {
            if (input != null) input.delete();
            if (output != null) output.delete();
        }
    }

    /** Local offline re-encoding to MP3/M4A/WAV/OPUS. */
    public static String convertAudio(Context ctx, Uri uri, String format) {
        String ext = (format == null ? "mp3" : format.toLowerCase(Locale.US));
        if (!("mp3".equals(ext) || "m4a".equals(ext) || "wav".equals(ext) || "opus".equals(ext)))
            return "Choose MP3, M4A, WAV or OPUS.";
        File input = null, output = null;
        try {
            input = stageForFfmpeg(ctx, uri, "zyro-audio-convert");
            output = File.createTempFile("zyro-converted", "." + ext, ctx.getCacheDir());
            String codec = "mp3".equals(ext) ? "-c:a libmp3lame -q:a 2"
                : "wav".equals(ext) ? "-c:a pcm_s16le"
                : "opus".equals(ext) ? "-c:a libopus -b:a 160k" : "-c:a aac -b:a 192k";
            runFfmpeg("-y -i " + ffq(input) + " -vn " + codec + " -map_metadata 0 " + ffq(output),
                "Audio conversion could not be completed.");
            String name = baseName(ctx, uri) + "." + ext;
            String mime = "mp3".equals(ext) ? "audio/mpeg" : "m4a".equals(ext) ? "audio/mp4"
                : "wav".equals(ext) ? "audio/wav" : "audio/ogg";
            Uri saved = saveToDownloads(ctx, output, name, mime, "Download/Zyro/Audio");
            return saved == null ? "Converted audio could not be saved." : "Saved: " + name;
        } catch (Exception e) {
            return "Audio conversion failed: " + cleanFfmpegError(e.getMessage());
        } finally {
            if (input != null) input.delete();
            if (output != null) output.delete();
        }
    }

    /** Offline denoise filter; source audio stays on-device. */
    public static String cleanAudio(Context ctx, Uri uri) {
        File input = null, output = null;
        try {
            input = stageForFfmpeg(ctx, uri, "zyro-noise-clean");
            output = File.createTempFile("zyro-cleaned", ".m4a", ctx.getCacheDir());
            runFfmpeg("-y -i " + ffq(input)
                + " -vn -af " + ffq("highpass=f=75,afftdn=nf=-25,lowpass=f=15000")
                + " -c:a aac -b:a 192k " + ffq(output),
                "The selected audio could not be cleaned by the offline noise filter.");
            String name = baseName(ctx, uri) + "-cleaned.m4a";
            Uri saved = saveToDownloads(ctx, output, name, "audio/mp4", "Download/Zyro/Audio");
            return saved == null ? "Cleaned audio could not be saved." : "Saved: " + name;
        } catch (Exception e) {
            return "Noise cleanup failed: " + cleanFfmpegError(e.getMessage());
        } finally {
            if (input != null) input.delete();
            if (output != null) output.delete();
        }
    }

    /** Compresses a local video with on-device encoding (no upload/server). */
    public static String compressVideo(Context ctx, Uri uri) {
        File input = null, output = null;
        try {
            input = stageForFfmpeg(ctx, uri, "zyro-video-compress");
            output = File.createTempFile("zyro-compressed", ".mp4", ctx.getCacheDir());
            runFfmpeg("-y -i " + ffq(input)
                + " -vf " + ffq("scale=w=min(1280\\,iw):h=-2")
                + " -c:v libopenh264 -b:v 1800k -maxrate 2200k -bufsize 3600k"
                + " -c:a aac -b:a 128k -movflags +faststart " + ffq(output),
                "Video compression could not be completed. The installed FFmpeg build may not include the requested encoder.");
            String name = baseName(ctx, uri) + "-compressed.mp4";
            Uri saved = saveToDownloads(ctx, output, name, "video/mp4", "Download/Zyro/Videos");
            return saved == null ? "Compressed video could not be saved." : "Saved: " + name;
        } catch (Exception e) {
            return "Video compression failed: " + cleanFfmpegError(e.getMessage());
        } finally {
            if (input != null) input.delete();
            if (output != null) output.delete();
        }
    }

    /** Manual SRT editor export. VTT is generated locally from the entered cues. */
    public static String saveSubtitle(Context ctx, Uri videoUri, String cues, String format) {
        if (cues == null || cues.trim().isEmpty()) return "Enter subtitle cues first.";
        String fmt = "vtt".equalsIgnoreCase(format) ? "vtt" : "srt";
        String text = "vtt".equals(fmt) ? toVtt(cues) : cues;
        File temp = null;
        try {
            temp = File.createTempFile("zyro-caption-export", "." + fmt, ctx.getCacheDir());
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            String name = baseName(ctx, videoUri) + "." + fmt;
            Uri saved = saveToDownloads(ctx, temp, name,
                "vtt".equals(fmt) ? "text/vtt" : "application/x-subrip", "Download/Zyro/Documents");
            return saved == null ? "Subtitle file could not be saved." : "Subtitle exported: " + name;
        } catch (Exception e) {
            return "Subtitle export failed.";
        } finally { if (temp != null) temp.delete(); }
    }

    /** Burns manually authored SRT captions into a local video with FFmpeg/libass. */
    public static String burnSubtitles(Context ctx, Uri videoUri, String cues) {
        if (cues == null || cues.trim().isEmpty()) return "Enter subtitle cues first.";
        File input = null, srt = null, output = null;
        try {
            input = stageForFfmpeg(ctx, videoUri, "zyro-caption-video");
            srt = File.createTempFile("zyro-captions", ".srt", ctx.getCacheDir());
            output = File.createTempFile("zyro-captioned", ".mp4", ctx.getCacheDir());
            try (FileOutputStream out = new FileOutputStream(srt)) {
                out.write(cues.getBytes(StandardCharsets.UTF_8));
            }
            FFmpegSession filterList = FFmpegKit.execute("-filters");
            String availableFilters = filterList == null || filterList.getOutput() == null
                ? "" : filterList.getOutput().toLowerCase(Locale.US);
            if (!availableFilters.contains("subtitles")) {
                throw new IOException("Subtitle burn-in needs the FFmpeg libass/subtitles filter, which is not included in this installed FFmpeg build. Export SRT or VTT instead.");
            }
            String filter = "subtitles=" + srt.getAbsolutePath() + ":fontsdir=/system/fonts";
            runFfmpeg("-y -i " + ffq(input) + " -vf " + ffq(filter)
                + " -c:v libopenh264 -b:v 2500k -c:a aac -b:a 160k -movflags +faststart " + ffq(output),
                "Captions could not be burned into this video. Check SRT timestamps and subtitle support.");
            String name = baseName(ctx, videoUri) + "-captioned.mp4";
            Uri saved = saveToDownloads(ctx, output, name, "video/mp4", "Download/Zyro/Videos");
            return saved == null ? "Captioned video could not be saved." : "Saved: " + name;
        } catch (Exception e) {
            return "Caption rendering failed: " + cleanFfmpegError(e.getMessage());
        } finally {
            if (input != null) input.delete();
            if (srt != null) srt.delete();
            if (output != null) output.delete();
        }
    }

    private static String toVtt(String srt) {
        String body = srt.replaceFirst("^\uFEFF?\\s*", "").trim()
            .replaceAll("(\\d{2}:\\d{2}:\\d{2}),(\\d{3})", "$1.$2");
        return "WEBVTT\n\n" + body + "\n";
    }

    private static File stageForFfmpeg(Context ctx, Uri uri, String prefix) throws Exception {
        String name = displayName(ctx, uri);
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot).replaceAll("[^.a-zA-Z0-9]", "") : ".bin";
        if (ext.length() > 8 || ext.length() < 2) ext = ".bin";
        File staged = File.createTempFile(prefix, ext, ctx.getCacheDir());
        try (InputStream in = ctx.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(staged)) {
            if (in == null) throw new java.io.IOException("Cannot open selected media.");
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
        if (staged.length() <= 0) throw new java.io.IOException("The selected media file is empty.");
        return staged;
    }

    private static String ffq(File f) { return ffq(f.getAbsolutePath()); }
    private static String ffq(String text) { return "'" + text.replace("'", "'\\''") + "'"; }

    private static void runFfmpeg(String command, String fallback) throws Exception {
        FFmpegSession session = FFmpegKit.execute(command);
        if (session == null || !ReturnCode.isSuccess(session.getReturnCode())) {
            String out = session == null ? "" : session.getOutput();
            throw new java.io.IOException(fallback + (out == null || out.trim().isEmpty()
                ? "" : "\n" + cleanFfmpegError(out)));
        }
    }

    private static String cleanFfmpegError(String message) {
        if (message == null || message.trim().isEmpty()) return "check the media format and available storage.";
        String value = message.trim();
        return value.length() > 500 ? value.substring(value.length() - 500) : value;
    }

    /** Saves a video frame as a JPEG in Download/Zyro/Images. Returns a user message. */
    public static String saveThumbnail(Context ctx, Uri uri, long atSec) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            Bitmap frame = r.getFrameAtTime(atSec * 1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST);
            if (frame == null) frame = r.getFrameAtTime(0);
            if (frame == null) return "No picture could be taken from this video.";
            String base = displayName(ctx, uri);
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            String outName = LinkLogic.sanitizeFileName(base) + "-" + atSec + "s.jpg";
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, outName);
            v.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Zyro/Images");
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri out = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (out == null) return "Thumbnail could not be saved.";
            try (OutputStream os = ctx.getContentResolver().openOutputStream(out)) {
                frame.compress(Bitmap.CompressFormat.JPEG, 92, os);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(out, done, null, null);
            record(ctx, out, outName, LinkLogic.IMAGE, "image/jpeg", fileSize(ctx, out));
            return "Thumbnail saved: " + outName + "\nFolder: Download/Zyro/Images";
        } catch (Exception e) {
            return "Thumbnail could not be taken from this file.";
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private static int findAacTrack(MediaExtractor ex) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if ("audio/mp4a-latm".equals(mime)) return i;
        }
        return -1;
    }

    /**
     * Trims an AAC audio file (M4A/MP4 audio) between startSec and endSec
     * (endSec <= 0 means to the end), keeping the original quality.
     * Other codecs are reported honestly: Android has no MP3 encoder, so
     * Zyro never fakes a conversion.
     */
    public static String trimAudio(Context ctx, Uri uri, long startSec, long endSec) {
        MediaExtractor ex = new MediaExtractor();
        File tmp = null;
        MediaMuxer muxer = null;
        try {
            ex.setDataSource(ctx, uri, null);
            int track = findAacTrack(ex);
            if (track < 0) {
                return "Trimming works for M4A/AAC audio. This file uses a different format, "
                    + "and Android cannot re-encode it here without losing quality.";
            }
            MediaFormat format = ex.getTrackFormat(track);
            String base = displayName(ctx, uri);
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            String outName = LinkLogic.sanitizeFileName(base) + "-trimmed.m4a";
            tmp = File.createTempFile("zyro-trim", ".m4a", ctx.getCacheDir());
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(format);
            ex.selectTrack(track);
            if (startSec > 0) ex.seekTo(startSec * 1_000_000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            muxer.start();
            ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            long firstPts = -1;
            int written = 0;
            while (true) {
                long pts = ex.getSampleTime();
                if (pts < 0) break;
                if (endSec > 0 && pts > endSec * 1_000_000L) break;
                int n = ex.readSampleData(buf, 0);
                if (n < 0) break;
                if (firstPts < 0) firstPts = pts;
                info.offset = 0;
                info.size = n;
                info.presentationTimeUs = Math.max(0, pts - firstPts);
                info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(outTrack, buf, info);
                written++;
                ex.advance();
            }
            muxer.stop();
            muxer.release();
            muxer = null;
            if (written == 0) return "Nothing was inside that time range. Check the start and end times.";
            Uri saved = saveToDownloads(ctx, tmp, outName, "audio/mp4", "Download/Zyro/Audio");
            if (saved == null) return "Trimmed audio could not be saved.";
            return "Trimmed audio saved: " + outName + "\nFolder: Download/Zyro/Audio (or your custom folder)";
        } catch (Exception e) {
            return "Trimming failed for this file.";
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) { } }
            ex.release();
            if (tmp != null) tmp.delete();
        }
    }

    /**
     * Joins two AAC audio files (M4A) into one, keeping original quality.
     * Both files must use the same sample rate and channel count.
     */
    public static String mergeAudio(Context ctx, Uri first, Uri second) {
        MediaExtractor ex1 = new MediaExtractor();
        MediaExtractor ex2 = new MediaExtractor();
        File tmp = null;
        MediaMuxer muxer = null;
        try {
            ex1.setDataSource(ctx, first, null);
            ex2.setDataSource(ctx, second, null);
            int t1 = findAacTrack(ex1);
            int t2 = findAacTrack(ex2);
            if (t1 < 0 || t2 < 0) {
                return "Joining works for M4A/AAC audio files. One of these files uses a different format.";
            }
            MediaFormat f1 = ex1.getTrackFormat(t1);
            MediaFormat f2 = ex2.getTrackFormat(t2);
            int sr1 = f1.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? f1.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
            int sr2 = f2.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? f2.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 0;
            int ch1 = f1.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? f1.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            int ch2 = f2.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? f2.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 0;
            if (sr1 != sr2 || ch1 != ch2) {
                return "These two files do not match (" + sr1 + " Hz/" + ch1 + "ch and "
                    + sr2 + " Hz/" + ch2 + "ch), so they cannot be joined without re-encoding.";
            }
            String base = displayName(ctx, first);
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            String outName = LinkLogic.sanitizeFileName(base) + "-joined.m4a";
            tmp = File.createTempFile("zyro-merge", ".m4a", ctx.getCacheDir());
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int outTrack = muxer.addTrack(f1);
            muxer.start();
            long offsetUs = 0;
            MediaExtractor[] both = {ex1, ex2};
            int[] tracks = {t1, t2};
            ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
            android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
            for (int k = 0; k < 2; k++) {
                MediaExtractor ex = both[k];
                ex.selectTrack(tracks[k]);
                long lastPts = 0;
                long firstPts = -1;
                while (true) {
                    long pts = ex.getSampleTime();
                    if (pts < 0) break;
                    int n = ex.readSampleData(buf, 0);
                    if (n < 0) break;
                    if (firstPts < 0) firstPts = pts;
                    long outPts = offsetUs + Math.max(0, pts - firstPts);
                    info.offset = 0;
                    info.size = n;
                    info.presentationTimeUs = outPts;
                    info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                        ? android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                    muxer.writeSampleData(outTrack, buf, info);
                    lastPts = outPts;
                    ex.advance();
                }
                // Next file starts just after this one (approx one frame later).
                offsetUs = lastPts + 23_000L;
            }
            muxer.stop();
            muxer.release();
            muxer = null;
            Uri saved = saveToDownloads(ctx, tmp, outName, "audio/mp4", "Download/Zyro/Audio");
            if (saved == null) return "Joined audio could not be saved.";
            return "Joined audio saved: " + outName + "\nFolder: Download/Zyro/Audio (or your custom folder)";
        } catch (Exception e) {
            return "Joining failed for these files.";
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) { } }
            ex1.release();
            ex2.release();
            if (tmp != null) tmp.delete();
        }
    }

    static Uri saveToDownloads(Context ctx, File src, String name, String mime, String folder)
            throws Exception {
        // Custom folder (Settings) wins when the user picked one.
        String kind = folder.endsWith("Videos") ? LinkLogic.VIDEO
            : folder.endsWith("Audio") ? LinkLogic.AUDIO
            : folder.endsWith("Images") ? LinkLogic.IMAGE
            : folder.endsWith("Documents") ? LinkLogic.DOCUMENT : LinkLogic.OTHER;
        Uri custom = SafStorage.copyToCustomFolder(ctx, src, name, mime, kind);
        if (custom != null) {
            record(ctx, custom, name, kind, mime, src.length());
            return custom;
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = ctx.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) return null;
        try (InputStream in = new FileInputStream(src);
             OutputStream out = ctx.getContentResolver().openOutputStream(uri)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        ctx.getContentResolver().update(uri, done, null, null);
        record(ctx, uri, name, kind, mime, src.length());
        return uri;
    }

    private static void record(Context ctx, Uri uri, String name, String kind, String mime, long size) {
        Db.Item it = new Db.Item();
        String shown = displayName(ctx, uri);
        it.filename = shown == null || shown.isEmpty() ? name : shown;
        it.kind = kind;
        it.mime = mime;
        it.uri = uri.toString();
        it.total = size;
        it.downloaded = size;
        it.status = Db.COMPLETED;
        it.extra = "Studio";
        Db.get(ctx).insert(it);
    }

    // ------------------------------------------------------------- Video tools

    /** One input file for remux(): which of its tracks go to which output tracks. */
    private static final class Source {
        final MediaExtractor ex = new MediaExtractor();
        final java.util.Map<Integer, Integer> tracks = new java.util.HashMap<>();
        final java.util.Set<Integer> finished = new java.util.HashSet<>();
        long baseUs = -1;
        boolean done = false;
    }

    private static int findTrack(MediaExtractor ex, String prefix) {
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith(prefix)) return i;
        }
        return -1;
    }

    private static boolean mp4Video(MediaFormat f) {
        String m = f.getString(MediaFormat.KEY_MIME);
        return "video/avc".equals(m) || "video/hevc".equals(m)
            || "video/mp4v-es".equals(m) || "video/3gpp".equals(m);
    }

    private static int rotationOf(Context ctx, Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            String rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            return rot == null ? 0 : Integer.parseInt(rot);
        } catch (Exception e) {
            return 0;
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    private static void addTrack(Source s, int track, MediaMuxer muxer, int[] bufferSize) {
        MediaFormat f = s.ex.getTrackFormat(track);
        if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            bufferSize[0] = Math.max(bufferSize[0], f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE));
        }
        s.tracks.put(track, muxer.addTrack(f));
        s.ex.selectTrack(track);
    }

    /**
     * Copies samples (no re-encoding) from all sources, always taking the earliest
     * one next so picture and sound stay interleaved. endUs <= 0 means no limit.
     * Returns the output length in microseconds.
     */
    private static long remux(MediaMuxer muxer, Source[] sources, long[] endUs, int bufferSize) {
        ByteBuffer buf = ByteBuffer.allocate(bufferSize);
        android.media.MediaCodec.BufferInfo info = new android.media.MediaCodec.BufferInfo();
        long length = 0;
        while (true) {
            int next = -1;
            long nextAt = Long.MAX_VALUE;
            for (int i = 0; i < sources.length; i++) {
                Source s = sources[i];
                if (s.done) continue;
                long pts = s.ex.getSampleTime();
                if (pts < 0) { s.done = true; continue; }
                if (s.baseUs < 0) s.baseUs = pts;
                if (pts - s.baseUs < nextAt) { nextAt = pts - s.baseUs; next = i; }
            }
            if (next < 0) return length;
            Source s = sources[next];
            int track = s.ex.getSampleTrackIndex();
            long pts = s.ex.getSampleTime();
            if (endUs[next] > 0 && pts > endUs[next]) {
                s.finished.add(track);
                if (s.finished.size() >= s.tracks.size()) s.done = true;
            }
            Integer out = s.tracks.get(track);
            if (out != null && !s.finished.contains(track)) {
                int n = s.ex.readSampleData(buf, 0);
                if (n < 0) { s.done = true; continue; }
                info.offset = 0;
                info.size = n;
                info.presentationTimeUs = Math.max(0, pts - s.baseUs);
                info.flags = (s.ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                muxer.writeSampleData(out, buf, info);
                length = Math.max(length, info.presentationTimeUs);
            }
            if (!s.ex.advance()) s.done = true;
        }
    }

    private static final int MIN_BUFFER = 8 * 1024 * 1024;

    private static String baseName(Context ctx, Uri uri) {
        String base = displayName(ctx, uri);
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        return LinkLogic.sanitizeFileName(base);
    }

    /** Cuts or mutes an MP4/MOV video without re-encoding. */
    private static String copyVideo(Context ctx, Uri uri, long startSec, long endSec,
                                    boolean keepAudio, String suffix) {
        Source s = new Source();
        File tmp = null;
        MediaMuxer muxer = null;
        try {
            s.ex.setDataSource(ctx, uri, null);
            int video = findTrack(s.ex, "video/");
            if (video < 0 || !mp4Video(s.ex.getTrackFormat(video))) {
                return "This video format is not supported. Try an MP4 (H.264 or H.265) video.";
            }
            tmp = File.createTempFile("zyro-video", ".mp4", ctx.getCacheDir());
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(rotationOf(ctx, uri));
            int[] size = {MIN_BUFFER};
            addTrack(s, video, muxer, size);
            boolean soundLost = false;
            if (keepAudio) {
                int audio = findAacTrack(s.ex);
                if (audio >= 0) addTrack(s, audio, muxer, size);
                else soundLost = findTrack(s.ex, "audio/") >= 0;
            }
            if (soundLost) return "The sound in this video is not AAC, so it cannot be trimmed here.";
            if (startSec > 0) s.ex.seekTo(startSec * 1_000_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            if (s.ex.getSampleTime() < 0
                    || (startSec > 0 && s.ex.getSampleTime() > startSec * 1_000_000L)) {
                return "Nothing was inside that time range. Check the start time.";
            }
            muxer.start();
            remux(muxer, new Source[]{s}, new long[]{endSec * 1_000_000L}, size[0]);
            muxer.stop();
            muxer.release();
            muxer = null;
            String outName = baseName(ctx, uri) + suffix + ".mp4";
            Uri saved = saveToDownloads(ctx, tmp, outName, "video/mp4", "Download/Zyro/Videos");
            if (saved == null) return "The video could not be saved.";
            return "Saved: " + outName;
        } catch (Exception e) {
            return "This video could not be processed.";
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) { } }
            s.ex.release();
            if (tmp != null) tmp.delete();
        }
    }

    public static String trimVideo(Context ctx, Uri uri, long startSec, long endSec) {
        String result = copyVideo(ctx, uri, startSec, endSec, true, "-trimmed");
        if (result.startsWith("Saved") && startSec > 0) {
            result += "\nThe cut starts at the nearest key frame, so it may begin a little early.";
        }
        return result;
    }

    public static String muteVideo(Context ctx, Uri uri) {
        return copyVideo(ctx, uri, 0, 0, false, "-muted");
    }

    /** Replaces the sound of a video with an M4A/AAC file, cut to the video length. */
    public static String changeSound(Context ctx, Uri videoUri, Uri audioUri) {
        Source v = new Source();
        Source a = new Source();
        File tmp = null;
        MediaMuxer muxer = null;
        try {
            v.ex.setDataSource(ctx, videoUri, null);
            a.ex.setDataSource(ctx, audioUri, null);
            int video = findTrack(v.ex, "video/");
            if (video < 0 || !mp4Video(v.ex.getTrackFormat(video))) {
                return "This video format is not supported. Try an MP4 (H.264 or H.265) video.";
            }
            int audio = findAacTrack(a.ex);
            if (audio < 0) return "The new sound must be an M4A/AAC file.";
            tmp = File.createTempFile("zyro-sound", ".mp4", ctx.getCacheDir());
            muxer = new MediaMuxer(tmp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(rotationOf(ctx, videoUri));
            int[] size = {MIN_BUFFER};
            MediaFormat vf = v.ex.getTrackFormat(video);
            long videoUs = vf.containsKey(MediaFormat.KEY_DURATION) ? vf.getLong(MediaFormat.KEY_DURATION) : 0;
            addTrack(v, video, muxer, size);
            addTrack(a, audio, muxer, size);
            muxer.start();
            remux(muxer, new Source[]{v, a}, new long[]{0, videoUs}, size[0]);
            muxer.stop();
            muxer.release();
            muxer = null;
            String outName = baseName(ctx, videoUri) + "-new-sound.mp4";
            Uri saved = saveToDownloads(ctx, tmp, outName, "video/mp4", "Download/Zyro/Videos");
            if (saved == null) return "The video could not be saved.";
            return "Saved: " + outName;
        } catch (Exception e) {
            return "The sound could not be changed for these files.";
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) { } }
            v.ex.release();
            a.ex.release();
            if (tmp != null) tmp.delete();
        }
    }

    /** Copies only the AAC sound of a local video file into out. False when there is none. */
    static boolean copyAudioTrack(File video, File out) {
        Source s = new Source();
        MediaMuxer muxer = null;
        try {
            s.ex.setDataSource(video.getAbsolutePath());
            int audio = findAacTrack(s.ex);
            if (audio < 0) return false;
            muxer = new MediaMuxer(out.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int[] size = {MIN_BUFFER / 8};
            addTrack(s, audio, muxer, size);
            muxer.start();
            remux(muxer, new Source[]{s}, new long[]{0}, size[0]);
            muxer.stop();
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (muxer != null) { try { muxer.release(); } catch (Exception ignored) { } }
            s.ex.release();
        }
    }

    /** Copies an audio file into Ringtones and makes it the phone ringtone. */
    public static String setRingtone(Context ctx, Uri uri) {
        try {
            String name = displayName(ctx, uri);
            String mime = ctx.getContentResolver().getType(uri);
            if (mime == null || !mime.startsWith("audio/")) mime = "audio/mp4";
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Ringtones/Zyro");
            v.put(MediaStore.Audio.AudioColumns.IS_RINGTONE, 1);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri out = ctx.getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
            if (out == null) return "The ringtone could not be saved.";
            try (InputStream in = ctx.getContentResolver().openInputStream(uri);
                 OutputStream os = ctx.getContentResolver().openOutputStream(out)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) os.write(buf, 0, n);
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            ctx.getContentResolver().update(out, done, null, null);
            android.media.RingtoneManager.setActualDefaultRingtoneUri(ctx,
                android.media.RingtoneManager.TYPE_RINGTONE, out);
            return "Ringtone set: " + name;
        } catch (Exception e) {
            return "This file could not be set as ringtone.";
        }
    }
}
