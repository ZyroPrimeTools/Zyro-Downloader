package com.zyro.downloader;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Public, unencrypted, static (VOD) DASH (.mpd) support.
 * Parses AdaptationSet/Representation into genuine quality choices and
 * expands SegmentTemplate / SegmentTimeline / SegmentList into an ordered
 * segment URL list (init segment first, handled by the download engine).
 * DRM (ContentProtection), live/dynamic and multi-period manifests are
 * detected and refused, never bypassed. No Android imports: unit-testable.
 */
public final class Dash {
    public static final class Representation {
        public String id = "";
        public String label = "Original";
        public String codecs = "";
        public String lang = "";
        public long bandwidth = 0;
        public int width = 0, height = 0;
        public double frameRate = 0;
        public int audioSamplingRate = 0;
        public long estimatedSize = -1;
        public String segmentExt = "mp4";
        public String initUrl = null;
        public final List<String> segmentUrls = new ArrayList<>();
        public boolean unsupported = false;
        public String unsupportedReason = "";
    }

    public static final class Manifest {
        public final List<Representation> video = new ArrayList<>();
        public final List<Representation> audio = new ArrayList<>();
        public boolean drm = false;
        public boolean dynamic = false;
        public boolean multiPeriod = false;
        public double durationSec = 0;
    }

    private static final int MAX_SEGMENTS = 20000;

    private Dash() {}

    public static boolean isDashUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.US);
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        int h = u.indexOf('#');
        if (h >= 0) u = u.substring(0, h);
        return u.endsWith(".mpd");
    }

    public static boolean isDashMime(String mime) {
        return mime != null && mime.toLowerCase(Locale.US).contains("dash+xml");
    }

    public static Manifest parse(String xml, String baseUrl) throws Exception {
        Manifest m = new Manifest();
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        // XXE hardening: manifests are untrusted input.
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); }
        catch (Exception ignored) { }
        try { f.setFeature("http://xml.org/sax/features/external-general-entities", false); }
        catch (Exception ignored) { }
        try { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false); }
        catch (Exception ignored) { }
        f.setExpandEntityReferences(false);
        Document doc = f.newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Element mpd = doc.getDocumentElement();
        if (mpd == null || !"MPD".equals(local(mpd))) {
            throw new IllegalArgumentException("Not an MPD");
        }
        m.dynamic = "dynamic".equalsIgnoreCase(mpd.getAttribute("type"));
        m.durationSec = parseDuration(mpd.getAttribute("mediaPresentationDuration"));
        if (doc.getElementsByTagNameNS("*", "ContentProtection").getLength() > 0
                || doc.getElementsByTagName("ContentProtection").getLength() > 0) {
            m.drm = true;
        }
        String mpdBase = resolve(baseUrl, childText(mpd, "BaseURL"));

        List<Element> periods = children(mpd, "Period");
        m.multiPeriod = periods.size() > 1;
        if (periods.isEmpty() || m.multiPeriod) return m;
        Element period = periods.get(0);
        double periodDur = parseDuration(period.getAttribute("duration"));
        if (periodDur > 0) m.durationSec = periodDur;
        String periodBase = resolve(mpdBase, childText(period, "BaseURL"));

        for (Element as : children(period, "AdaptationSet")) {
            String asMime = attr(as, "mimeType");
            String contentType = attr(as, "contentType");
            boolean isVideo = startsWith(asMime, "video/") || "video".equals(contentType);
            boolean isAudio = startsWith(asMime, "audio/") || "audio".equals(contentType);
            if (!isVideo && !isAudio) continue; // subtitles/text/etc. are not offered
            String asBase = resolve(periodBase, childText(as, "BaseURL"));
            Element asTemplate = child(as, "SegmentTemplate");
            Element asList = child(as, "SegmentList");
            Element asBaseSeg = child(as, "SegmentBase");

            for (Element repEl : children(as, "Representation")) {
                Representation r = new Representation();
                r.id = attr(repEl, "id");
                r.bandwidth = parseLong(attr(repEl, "bandwidth"));
                r.width = firstInt(attr(repEl, "width"), attr(as, "width"));
                r.height = firstInt(attr(repEl, "height"), attr(as, "height"));
                r.frameRate = parseFrameRate(firstNonEmpty(attr(repEl, "frameRate"), attr(as, "frameRate")));
                r.audioSamplingRate = firstInt(
                    firstToken(attr(repEl, "audioSamplingRate")),
                    firstToken(attr(as, "audioSamplingRate")));
                r.codecs = firstNonEmpty(attr(repEl, "codecs"), attr(as, "codecs"));
                r.lang = firstNonEmpty(attr(as, "lang"), attr(repEl, "lang"));
                String mime = firstNonEmpty(attr(repEl, "mimeType"), asMime);
                boolean webm = mime.toLowerCase(Locale.US).contains("webm")
                    || r.codecs.toLowerCase(Locale.US).startsWith("vp9")
                    || r.codecs.toLowerCase(Locale.US).startsWith("vp09");
                r.segmentExt = webm ? "webm" : (isAudio ? "m4a" : "mp4");
                if (m.durationSec > 0 && r.bandwidth > 0) {
                    r.estimatedSize = (long) (r.bandwidth * m.durationSec / 8.0);
                }
                if (isVideo) {
                    r.label = r.height > 0 ? r.height + "p"
                        : r.bandwidth > 0 ? String.format(Locale.US, "%.1f Mbps", r.bandwidth / 1_000_000.0)
                        : "Original";
                } else {
                    r.label = r.bandwidth > 0
                        ? Math.round(r.bandwidth / 1000.0) + " kbps" : "Audio";
                }

                if (r.id.isEmpty()) {
                    r.id = (isVideo ? "v" : "a") + "-" + (isVideo ? m.video.size() : m.audio.size())
                        + "-" + r.bandwidth;
                }
                String repBase = resolve(asBase, childText(repEl, "BaseURL"));
                Element template = child(repEl, "SegmentTemplate");
                if (template == null) template = asTemplate;
                Element list = child(repEl, "SegmentList");
                if (list == null) list = asList;
                Element segBase = child(repEl, "SegmentBase");
                if (segBase == null) segBase = asBaseSeg;

                try {
                    if (template != null) {
                        expandTemplate(r, template, repBase, m.durationSec);
                    } else if (list != null) {
                        expandList(r, list, repBase);
                    } else if (segBase != null || !repBase.equals(asBase)
                            || childText(repEl, "BaseURL") != null) {
                        // Single-file representation: the BaseURL is the file.
                        r.segmentUrls.add(repBase);
                    } else {
                        r.unsupported = true;
                        r.unsupportedReason = "This stream quality has no downloadable parts.";
                    }
                } catch (Exception e) {
                    r.unsupported = true;
                    r.unsupportedReason = "This stream quality is not supported yet.";
                    r.segmentUrls.clear();
                    r.initUrl = null;
                }
                if (r.segmentUrls.size() > MAX_SEGMENTS) {
                    r.unsupported = true;
                    r.unsupportedReason = "This stream has too many parts to download safely.";
                    r.segmentUrls.clear();
                }
                (isVideo ? m.video : m.audio).add(r);
            }
        }
        m.video.sort((a, b) -> {
            if (a.height != b.height) return Integer.compare(b.height, a.height);
            return Long.compare(b.bandwidth, a.bandwidth);
        });
        m.audio.sort((a, b) -> Long.compare(b.bandwidth, a.bandwidth));
        return m;
    }

    private static void expandTemplate(Representation r, Element t, String base,
                                       double durationSec) {
        String init = attr(t, "initialization");
        String media = attr(t, "media");
        if (media.isEmpty()) throw new IllegalArgumentException("No media template");
        long startNumber = parseLong(attr(t, "startNumber"));
        if (startNumber <= 0) startNumber = 1;
        long timescale = parseLong(attr(t, "timescale"));
        if (timescale <= 0) timescale = 1;
        long segDuration = parseLong(attr(t, "duration"));

        // Build (number, time) pairs from SegmentTimeline when present.
        List<long[]> pairs = new ArrayList<>(); // {number, time}
        Element timeline = child(t, "SegmentTimeline");
        if (timeline != null) {
            long number = startNumber;
            long time = 0;
            List<Element> sList = children(timeline, "S");
            for (int i = 0; i < sList.size(); i++) {
                Element s = sList.get(i);
                long sT = parseLong(attr(s, "t"));
                if (attr(s, "t") != null && !attr(s, "t").isEmpty()) time = sT;
                long d = parseLong(attr(s, "d"));
                if (d <= 0) throw new IllegalArgumentException("Bad timeline");
                long repeat = parseLong(attr(s, "r"));
                long count;
                if (repeat >= 0) {
                    count = repeat + 1;
                } else {
                    // r="-1": until next S start or end of presentation.
                    long end;
                    if (i + 1 < sList.size() && !attr(sList.get(i + 1), "t").isEmpty()) {
                        end = parseLong(attr(sList.get(i + 1), "t"));
                    } else if (durationSec > 0) {
                        end = (long) Math.ceil(durationSec * timescale);
                    } else {
                        throw new IllegalArgumentException("Open-ended timeline");
                    }
                    count = Math.max(0, (long) Math.ceil((end - time) / (double) d));
                }
                if (count > MAX_SEGMENTS) throw new IllegalArgumentException("Too many segments");
                for (long k = 0; k < count; k++) {
                    pairs.add(new long[]{number++, time});
                    time += d;
                }
            }
        } else if (segDuration > 0 && durationSec > 0) {
            double segSec = segDuration / (double) timescale;
            long count = (long) Math.ceil(durationSec / segSec - 1e-9);
            if (count <= 0 || count > MAX_SEGMENTS) {
                throw new IllegalArgumentException("Bad segment count");
            }
            for (long k = 0; k < count; k++) {
                pairs.add(new long[]{startNumber + k, k * segDuration});
            }
        } else {
            throw new IllegalArgumentException("Cannot count segments");
        }
        if (!init.isEmpty()) {
            r.initUrl = resolve(base, substitute(init, r, startNumber, 0));
        }
        for (long[] p : pairs) {
            r.segmentUrls.add(resolve(base, substitute(media, r, p[0], p[1])));
        }
    }

    private static void expandList(Representation r, Element list, String base) {
        Element init = child(list, "Initialization");
        if (init != null && !attr(init, "sourceURL").isEmpty()) {
            r.initUrl = resolve(base, attr(init, "sourceURL"));
        }
        for (Element seg : children(list, "SegmentURL")) {
            String media = attr(seg, "media");
            if (media.isEmpty()) throw new IllegalArgumentException("Segment without media");
            // mediaRange (byte-range segments) is not merged by the engine.
            if (!attr(seg, "mediaRange").isEmpty()) {
                throw new IllegalArgumentException("Byte-range DASH segments");
            }
            r.segmentUrls.add(resolve(base, media));
        }
        if (r.segmentUrls.isEmpty()) throw new IllegalArgumentException("Empty SegmentList");
    }

    private static final Pattern VAR = Pattern.compile("\\$(\\w+)(%0(\\d+)d)?\\$");

    private static String substitute(String template, Representation r, long number, long time) {
        if (template.contains("$$")) template = template.replace("$$", "\u0001");
        Matcher matcher = VAR.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String name = matcher.group(1);
            String width = matcher.group(3);
            String value;
            switch (name) {
                case "RepresentationID": value = r.id; break;
                case "Bandwidth": value = String.valueOf(r.bandwidth); break;
                case "Number": value = pad(number, width); break;
                case "Time": value = pad(time, width); break;
                default: throw new IllegalArgumentException("Unknown template variable " + name);
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(sb);
        return sb.toString().replace("\u0001", "$");
    }

    private static String pad(long v, String width) {
        if (width == null) return String.valueOf(v);
        return String.format(Locale.US, "%0" + width + "d", v);
    }

    /** ISO-8601 duration (PT1H2M3.5S) to seconds; 0 when absent/invalid. */
    public static double parseDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        Matcher mt = Pattern.compile(
            "^P(?:(\\d+(?:\\.\\d+)?)D)?(?:T(?:(\\d+(?:\\.\\d+)?)H)?"
                + "(?:(\\d+(?:\\.\\d+)?)M)?(?:(\\d+(?:\\.\\d+)?)S)?)?$")
            .matcher(s.trim());
        if (!mt.matches()) return 0;
        double total = 0;
        if (mt.group(1) != null) total += Double.parseDouble(mt.group(1)) * 86400;
        if (mt.group(2) != null) total += Double.parseDouble(mt.group(2)) * 3600;
        if (mt.group(3) != null) total += Double.parseDouble(mt.group(3)) * 60;
        if (mt.group(4) != null) total += Double.parseDouble(mt.group(4));
        return total;
    }

    private static double parseFrameRate(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            if (s.contains("/")) {
                String[] p = s.split("/");
                double den = Double.parseDouble(p[1]);
                return den == 0 ? 0 : Double.parseDouble(p[0]) / den;
            }
            return Double.parseDouble(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static String local(Node n) {
        String ln = n.getLocalName();
        if (ln != null) return ln;
        String name = n.getNodeName();
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n instanceof Element && name.equals(local(n))) out.add((Element) n);
        }
        return out;
    }

    private static Element child(Element parent, String name) {
        List<Element> c = children(parent, name);
        return c.isEmpty() ? null : c.get(0);
    }

    private static String childText(Element parent, String name) {
        Element c = child(parent, name);
        if (c == null) return null;
        String t = c.getTextContent();
        return t == null || t.trim().isEmpty() ? null : t.trim();
    }

    private static String attr(Element e, String name) {
        String v = e.getAttribute(name);
        return v == null ? "" : v.trim();
    }

    private static String resolve(String base, String ref) {
        if (ref == null || ref.isEmpty()) return base;
        try {
            return new URL(new URL(base), ref).toString();
        } catch (Exception e) {
            return ref;
        }
    }

    private static boolean startsWith(String s, String prefix) {
        return s != null && s.toLowerCase(Locale.US).startsWith(prefix);
    }

    private static String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : (b == null ? "" : b);
    }

    private static String firstToken(String s) {
        if (s == null || s.isEmpty()) return "";
        return s.trim().split("\\s+")[0];
    }

    private static int firstInt(String a, String b) {
        int v = parseInt(a);
        return v > 0 ? v : parseInt(b);
    }

    private static int parseInt(String s) {
        try { return s == null || s.isEmpty() ? 0 : Integer.parseInt(s.trim()); }
        catch (Exception e) { return 0; }
    }

    private static long parseLong(String s) {
        try { return s == null || s.isEmpty() ? 0 : Long.parseLong(s.trim()); }
        catch (Exception e) {
            try { return (long) Double.parseDouble(s.trim()); }
            catch (Exception e2) { return 0; }
        }
    }
}
