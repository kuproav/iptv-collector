package com.iptvcollector.providers;

import android.content.Context;

import com.iptvcollector.core.Logx;
import com.iptvcollector.m3u.M3uEntry;
import com.iptvcollector.net.Net;
import com.iptvcollector.util.Text;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * VK Видео as an IPTV source.
 *
 * <p>VK publishes official live TV channels under <code>vkvideo.ru/tvchannels</code>
 * as ordinary public videos (<code>video-owner_id</code>). Unlike the catalog
 * itself, the player endpoint needs no account: a plain GET of</p>
 *
 * <pre>https://vk.com/al_video.php?act=show&amp;al=1&amp;module=video&amp;video=&lt;owner&gt;_&lt;id&gt;</pre>
 *
 * <p>answers with the channel's player markup containing a ready HLS URL
 * (<code>*.okcdn.ru/hls/.../index.m3u8</code> or <code>*.vkuser.net/video.m3u8</code>).
 * The link carries a signed token bound to the requesting IP, so it is resolved
 * on the device and refreshed with every source pass.</p>
 *
 * <p>The catalog itself (which channels exist and their ids) is shipped as the
 * <code>vk_channels.json</code> asset: VK's catalog API requires a web session
 * token, while the ids are stable per channel.</p>
 */
public final class VkCatalog {

    /** Pseudo-URL of the source row in the database. */
    public static final String SOURCE_URL = "vk://tvchannels";
    public static final String KIND = "vk";
    public static final String SOURCE_NAME = "VK Видео — телеканалы";

    /** Desktop browser UA: the mobile one is redirected to the login page. */
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    /** The player markup is ~220 KB; the HLS URL sits near the end. */
    private static final int MAX_BODY = 512 * 1024;
    private static final int MAX_CHANNELS = 200;

    /**
     * The URL arrives inside a JSON string, where VK escapes every slash as
     * {@code \/}; the pattern therefore must not require a literal "://".
     */
    private static final Pattern HLS = Pattern.compile("https?:[^\"]*?\\.m3u8[^\"]*");

    /** Last failure details, for the collector log. */
    private static volatile String lastError = "";

    public static final class Result {
        public final List<M3uEntry> entries = new ArrayList<M3uEntry>();
        public int resolved;
        public int failed;
        public String error = "";
    }

    private VkCatalog() {
    }

    /** Reads the bundled catalog and resolves every channel to a live HLS URL. */
    public static Result load(Context context) {
        Result out = new Result();
        List<String[]> rows = readAsset(context);
        if (rows.isEmpty()) {
            out.error = "empty-catalog";
            return out;
        }
        long deadline = System.currentTimeMillis() + 5 * 60_000L;
        int consecutiveFailures = 0;
        for (String[] row : rows) {
            if (out.entries.size() >= MAX_CHANNELS) {
                break;
            }
            if (System.currentTimeMillis() > deadline) {
                out.error = "time-budget";
                break;
            }
            String id = row[0];
            String url = resolve(id);
            if (url == null) {
                out.failed++;
                if (out.failed <= 3) {
                    Logx.w("vk", "Нет потока для " + id + ": " + lastError);
                }
                if (++consecutiveFailures >= 8) {
                    out.error = "vk-unreachable";
                    break;
                }
                continue;
            }
            consecutiveFailures = 0;
            M3uEntry e = new M3uEntry();
            e.name = row[1];
            e.group = row[2];
            e.tvgId = row[3];
            // tvg-name mirrors the name so the player's guide lookup has a
            // clean label even before the channel is matched with other lists
            e.tvgName = row[1];
            e.url = url;
            out.entries.add(e);
            out.resolved++;
        }
        if (out.resolved == 0) {
            out.error = "no-streams";
        }
        return out;
    }

    /**
     * @return the HLS URL of a public VK live video, or null when the video is
     *         private, removed or the response does not carry a playlist
     */
    public static String resolve(String ownerId) {
        if (Text.isBlank(ownerId)) {
            return null;
        }
        final StringBuilder sb = new StringBuilder(262144);
        try {
            String api = "https://vk.com/al_video.php?act=show&al=1&module=video&video="
                    + ownerId;
            Net.Response r = Net.fetch(api, Net.headers(
                            "User-Agent", UA,
                            "Accept", "text/html, */*",
                            "X-Requested-With", "XMLHttpRequest",
                            "Referer", "https://vk.com/video" + ownerId),
                    8000, 12000, MAX_BODY, new Net.BodySink() {
                        @Override
                        public void read(InputStream in, Net.Response meta)
                                throws java.io.IOException {
                            byte[] buf = new byte[8192];
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                sb.append(new String(buf, 0, n, "UTF-8"));
                                if (sb.length() > MAX_BODY) {
                                    break;
                                }
                            }
                        }
                    });
            if (!r.ok() || sb.length() == 0) {
                lastError = r.describe() + " " + r.finalUrl;
                return null;
            }
            Matcher m = HLS.matcher(sb);
            if (!m.find()) {
                lastError = "no-hls " + r.describe() + " " + r.finalUrl
                        + " head=" + Text.oneLine(sb.substring(0, Math.min(160, sb.length())), 120);
                return null;
            }
            String url = m.group().replace("\\/", "/")
                    .replace("\\u0026", "&")
                    .replace("\\u003d", "=")
                    .replace("\\u003f", "?");
            return url.startsWith("http") ? url : null;
        } catch (Throwable t) {
            Logx.w("vk", "Развёртывание " + ownerId + ": " + t.getClass().getSimpleName());
            return null;
        }
    }

    /** @return rows of {id, name, group, tvgId}. */
    private static List<String[]> readAsset(Context context) {
        List<String[]> rows = new ArrayList<String[]>();
        InputStream in = null;
        try {
            in = context.getAssets().open("vk_channels.json");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(16384);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 512 * 1024) {
                    break;
                }
            }
            JSONArray arr = new JSONArray(new String(bos.toByteArray(), "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String id = o.optString("id", "").trim();
                String name = o.optString("name", "").trim();
                if (id.isEmpty() || name.isEmpty()) {
                    continue;
                }
                rows.add(new String[]{id, name, o.optString("group", ""),
                        o.optString("tvg", "")});
            }
        } catch (Throwable t) {
            Logx.w("vk", "Каталог: " + t.getClass().getSimpleName());
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
        return rows;
    }
}
