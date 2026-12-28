package br.com.pedro.agaleria;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.media.MediaMuxer;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Size;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

// Agaleria v1.2: permissão só de fotos/vídeos (sem acesso a todos os arquivos).
// Coleções são virtuais (localStorage do HTML, DomStorage ligado): o nativo não
// cria pasta alguma para elas. Vídeo por streaming com Range e seek direto no
// descritor (sem pular bytes lendo), mediaPlaybackRequiresUserGesture=false.
// Miniaturas de 512px (mais nítidas que os 256px da v1.1) via loadThumbnail do
// sistema + cache em disco + Cache-Control, sem decodificar a foto inteira.
// Leitura/escrita via MediaStore (content URIs); operações em arquivos de outros
// apps pedem a confirmação do sistema (createWriteRequest/createDeleteRequest)
// quando o Android exige, e são reaplicadas após a aprovação.
// Performance: varredura única com cache em memória e mapas por id (sem
// revarrer a cada chamada), sem abrir EXIF foto a foto (orientação vem da
// coluna do MediaStore), miniaturas de 256px via loadThumbnail do sistema
// (cache do Android) + cache em disco, nunca decodifica a foto inteira na grade.
public class MainActivity extends Activity {
    private WebView web;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private JSONObject db; // {items:{id:{...}}, albums:{id:{name,parentId,rel}}}
    private long lastRefresh = 0;
    private Runnable pendingRetry;           // operação a reaplicar após consentimento de escrita
    private List<String> pendingDeleteIds;   // ids cuja exclusão aguarda consentimento
    private static final int REQ_PERM = 41, REQ_CONSENT = 42;

    // ---------- DB ----------
    private File dbFile() { return new File(getFilesDir(), "agaleria.json"); }
    private synchronized JSONObject db() {
        if (db == null) {
            try {
                byte[] b = readAll(new FileInputStream(dbFile()));
                db = new JSONObject(new String(b, "UTF-8"));
            } catch (Exception e) { db = new JSONObject(); }
            try {
                if (!db.has("items")) db.put("items", new JSONObject());
                if (!db.has("albums")) db.put("albums", new JSONObject());
            } catch (Exception ignored) {}
        }
        return db;
    }
    private synchronized void saveDb() {
        try {
            File tmp = new File(getFilesDir(), "agaleria.json.tmp");
            FileOutputStream o = new FileOutputStream(tmp);
            o.write(db().toString().getBytes("UTF-8")); o.close();
            tmp.renameTo(dbFile());
        } catch (Exception ignored) {}
    }
    private JSONObject items() { return db().optJSONObject("items"); }
    private JSONObject albumsDb() { return db().optJSONObject("albums"); }
    private JSONObject rec(String id) {
        JSONObject r = items().optJSONObject(id);
        if (r == null) { r = new JSONObject(); try { items().put(id, r); } catch (Exception ignored) {} }
        return r;
    }
    private JSONObject recFor(String id, Row row) {
        JSONObject r = rec(id);
        try {
            if (row != null) { r.put("mediaId", row.mediaId); r.put("video", row.video); }
        } catch (Exception ignored) {}
        return r;
    }
    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close(); return o.toByteArray();
    }
    private static long copyStream(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536]; int n; long total = 0;
        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); total += n; }
        in.close(); out.close(); return total;
    }

    // ---------- Permissão: só fotos e vídeos ----------
    private String[] mediaPerms() {
        if (Build.VERSION.SDK_INT >= 34)
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO,
                    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"};
        if (Build.VERSION.SDK_INT >= 33)
            return new String[]{Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO};
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }
    private boolean hasMediaAccess() {
        for (String p : mediaPerms())
            if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) return true;
        return false;
    }
    private void askMediaAccess() {
        try { requestPermissions(mediaPerms(), REQ_PERM); } catch (Exception ignored) {}
    }
    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        invalidate();
        refreshJs(true);
    }
    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_CONSENT) {
            if (result == RESULT_OK) {
                if (pendingDeleteIds != null) {
                    for (String id : pendingDeleteIds) items().remove(id);
                    saveDb();
                }
                Runnable r = pendingRetry;
                pendingRetry = null; pendingDeleteIds = null;
                invalidate();
                if (r != null) Executors.newSingleThreadExecutor().execute(() -> { r.run(); invalidate(); refreshJs(true); });
            } else { pendingRetry = null; pendingDeleteIds = null; }
            invalidate();
            refreshJs(true);
        }
    }

    @Override protected void onCreate(Bundle s) {
        super.onCreate(s);
        web = new WebView(this);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (u != null && "appassets.androidplatform.net".equals(u.getHost())) {
                    try { return serve(u, req); } catch (Exception e) { return null; }
                }
                return super.shouldInterceptRequest(v, req);
            }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidGallery");
        setContentView(web);
        web.loadUrl("https://appassets.androidplatform.net/index.html");
        if (!hasMediaAccess()) askMediaAccess();
        purgeTrash();
    }
    private void refreshJs(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastRefresh < 1500) return;
        lastRefresh = now;
        ui.post(() -> { if (web != null) web.evaluateJavascript("window.Agaleria&&Agaleria.refresh&&Agaleria.refresh()", null); });
    }
    @Override protected void onResume() { super.onResume(); if (web != null) web.onResume(); refreshJs(false); }
    @Override protected void onPause() { if (web != null) web.onPause(); super.onPause(); }
    @Override public void onBackPressed() {
        web.evaluateJavascript("window.Agaleria?Agaleria.back():false", v -> {
            if (!"true".equals(v)) finish();
        });
    }

    // ---------- MediaStore com cache ----------
    private static class Row {
        long mediaId; String id, name, mime, rel, data;
        long size, date, added, dur; int w, h, orientation; boolean video;
        Uri uri() {
            return ContentUris.withAppendedId(video
                    ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, mediaId);
        }
    }
    private List<Row> cacheRows;
    private Map<String, Row> cacheById;
    private long cacheAt = 0;
    private synchronized void invalidate() { cacheRows = null; cacheById = null; cacheAt = 0; }

    private synchronized List<Row> scan(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cacheRows != null && now - cacheAt < 4000) return cacheRows;
        if (force && cacheRows != null && now - cacheAt < 800) return cacheRows;
        // mapa mediaId -> id canônico (uma passada no db, não por foto)
        Map<String, String> canon = new HashMap<>();
        Iterator<String> it = items().keys();
        while (it.hasNext()) {
            String id = it.next(); JSONObject r = items().optJSONObject(id);
            if (r != null && !r.optBoolean("private") && r.optLong("mediaId", -1) >= 0)
                canon.put((r.optBoolean("video") ? "v" : "i") + r.optLong("mediaId"), id);
        }
        List<Row> out = new ArrayList<>();
        scanInto(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, canon, out);
        scanInto(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, canon, out);
        Map<String, Row> byId = new HashMap<>();
        for (Row r : out) byId.put(r.id, r);
        cacheRows = out; cacheById = byId; cacheAt = now;
        return out;
    }
    private void scanInto(Uri uri, boolean video, Map<String, String> canon, List<Row> out) {
        boolean q29 = Build.VERSION.SDK_INT >= 29;
        String relCol = q29 ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
        String[] cols = video
                ? new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                    MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATA,
                    MediaStore.Video.Media.DURATION, relCol}
                : new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                    MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATA,
                    MediaStore.Images.Media.ORIENTATION, relCol};
        String order = MediaStore.MediaColumns.DATE_TAKEN + " DESC, " + MediaStore.MediaColumns.DATE_ADDED + " DESC";
        try (Cursor c = getContentResolver().query(uri, cols, null, null, order)) {
            if (c == null) return;
            while (c.moveToNext()) {
                Row r = new Row(); r.video = video;
                r.mediaId = c.getLong(0); r.name = c.getString(1); r.mime = c.getString(2);
                r.size = c.getLong(3); r.w = c.getInt(4); r.h = c.getInt(5);
                r.date = c.getLong(6); r.added = c.getLong(7) * 1000; r.data = c.getString(8);
                if (video) r.dur = c.getLong(9); else r.orientation = c.getInt(9);
                r.rel = q29 ? c.getString(10) : relOf(r.data);
                if (r.rel == null) r.rel = "";
                if (r.date <= 0) r.date = r.added;
                if (r.orientation == 90 || r.orientation == 270) { int t = r.w; r.w = r.h; r.h = t; }
                String key = (video ? "v" : "i") + r.mediaId;
                r.id = canon.containsKey(key) ? canon.get(key) : key;
                out.add(r);
            }
        } catch (Exception ignored) {}
    }
    private String relOf(String data) {
        if (data == null) return "";
        File p = new File(data).getParentFile();
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        if (p == null) return "";
        String s = p.getAbsolutePath();
        return s.startsWith(root) ? s.substring(root.length()).replaceAll("^/+", "") + "/" : "";
    }
    private Row rowFor(String id) {
        scan(false);
        synchronized (this) { if (cacheById != null && cacheById.containsKey(id)) return cacheById.get(id); }
        scan(true);
        synchronized (this) { return cacheById == null ? null : cacheById.get(id); }
    }
    private File privateFile(String id) {
        JSONObject rec = items().optJSONObject(id);
        if (rec != null && rec.optBoolean("private") && rec.has("privFile")) return new File(rec.optString("privFile"));
        return null;
    }
    private String albumIdForRel(String rel) {
        if (rel == null || rel.isEmpty()) return null;
        String clean = rel.replaceAll("/+$", "");
        Iterator<String> it = albumsDb().keys();
        while (it.hasNext()) {
            String id = it.next();
            if (clean.equals(albumsDb().optJSONObject(id).optString("rel").replaceAll("/+$", ""))) return id;
        }
        return "dir:" + clean;
    }
    private String relForAlbum(String albumId) {
        if (albumId == null || albumId.isEmpty()) return null;
        if (albumId.startsWith("dir:")) return albumId.substring(4) + "/";
        JSONObject a = albumsDb().optJSONObject(albumId);
        return a == null ? null : a.optString("rel");
    }

    // ---------- Consentimento do sistema (arquivos de outros apps) ----------
    private void askConsent(PendingIntent pi) {
        ui.post(() -> {
            try { startIntentSenderForResult(pi.getIntentSender(), REQ_CONSENT, null, 0, 0, 0); }
            catch (Exception ignored) {}
        });
    }
    // Retorna true se aplicou; false se precisa de consentimento (uri entra na lista).
    private boolean tryUpdate(Row r, ContentValues v, List<Uri> needConsent) {
        try {
            return getContentResolver().update(r.uri(), v, null, null) > 0;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= 30) { needConsent.add(r.uri()); return false; }
            if (Build.VERSION.SDK_INT == 29 && e instanceof android.app.RecoverableSecurityException) {
                pendingRetry = null;
                askConsent(((android.app.RecoverableSecurityException) e).getUserAction().getActionIntent());
                return false;
            }
            return false;
        }
    }
    private void flushWriteConsent(List<Uri> uris, Runnable retry) {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < 30) return;
        pendingRetry = retry;
        askConsent(MediaStore.createWriteRequest(getContentResolver(), uris));
    }
    private boolean tryDelete(Row r, List<Uri> needConsent) {
        try {
            return getContentResolver().delete(r.uri(), null, null) > 0;
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= 30) { needConsent.add(r.uri()); return false; }
            if (Build.VERSION.SDK_INT == 29 && e instanceof android.app.RecoverableSecurityException) {
                askConsent(((android.app.RecoverableSecurityException) e).getUserAction().getActionIntent());
                return false;
            }
            return false;
        }
    }
    private void flushDeleteConsent(List<Uri> uris, List<String> ids) {
        if (uris.isEmpty() || Build.VERSION.SDK_INT < 30) return;
        pendingDeleteIds = ids;
        askConsent(MediaStore.createDeleteRequest(getContentResolver(), uris));
    }

    // ---------- Servir mídia/miniatura na mesma origem, com Range ----------
    private WebResourceResponse serve(Uri u, WebResourceRequest req) throws Exception {
        String path = u.getPath();
        if (path == null || path.equals("/") || path.equals("/index.html"))
            return new WebResourceResponse("text/html", "UTF-8", getAssets().open("index.html"));
        String[] seg = path.split("/");
        if (seg.length < 3) return null;
        String kind = seg[1], id = Uri.decode(seg[2]);
        if (kind.equals("thumb")) {
            File t = thumb(id);
            if (t == null) return new WebResourceResponse("text/plain", "UTF-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
            Map<String, String> h = new HashMap<>();
            h.put("Content-Length", String.valueOf(t.length()));
            h.put("Cache-Control", "private, max-age=604800, immutable");
            return new WebResourceResponse("image/jpeg", null, 200, "OK", h, new FileInputStream(t));
        }
        Row r = rowFor(id);
        File priv = privateFile(id);
        boolean isPriv = priv != null && priv.exists();
        if (!isPriv && r == null)
            return new WebResourceResponse("text/plain", "UTF-8", 404, "Not found", null, new ByteArrayInputStream(new byte[0]));
        long len = isPriv ? priv.length() : r.size;
        String mime = isPriv ? mimeOf(id, priv.getName()) : (r.mime != null ? r.mime : mimeOf(id, r.name));
        String range = req.getRequestHeaders() == null ? null : req.getRequestHeaders().get("Range");
        if (range != null && range.startsWith("bytes=") && len > 0) {
            String spec = range.substring(6).split(",")[0].trim();
            String[] p = spec.split("-", -1);
            long start, end;
            if (p[0].isEmpty()) { // sufixo: últimos N bytes
                long n = p.length > 1 && !p[1].isEmpty() ? Long.parseLong(p[1]) : 0;
                start = Math.max(0, len - n); end = len - 1;
            } else {
                start = Long.parseLong(p[0]);
                end = (p.length > 1 && !p[1].isEmpty()) ? Math.min(Long.parseLong(p[1]), len - 1) : len - 1;
            }
            if (start >= len || end < start) {
                Map<String, String> h = new HashMap<>();
                h.put("Content-Range", "bytes */" + len);
                return new WebResourceResponse(mime, null, 416, "Range Not Satisfiable", h, new ByteArrayInputStream(new byte[0]));
            }
            InputStream in = openAt(r, priv, start);
            if (in == null) return null;
            Map<String, String> h = new HashMap<>();
            h.put("Content-Range", "bytes " + start + "-" + end + "/" + len);
            h.put("Accept-Ranges", "bytes");
            h.put("Content-Length", String.valueOf(end - start + 1));
            return new WebResourceResponse(mime, null, 206, "Partial Content", h, new Limited(in, end - start + 1));
        }
        InputStream in = openAt(r, priv, 0);
        if (in == null) return null;
        Map<String, String> h = new HashMap<>();
        h.put("Accept-Ranges", "bytes");
        if (len > 0) h.put("Content-Length", String.valueOf(len));
        return new WebResourceResponse(mime, null, 200, "OK", h, in);
    }
    // Abre já posicionado em `start` (seek no descritor, sem ler/pular bytes):
    // avançar/voltar no vídeo responde na hora mesmo em arquivo grande.
    private InputStream openAt(Row r, File priv, long start) {
        try {
            if (priv != null && priv.exists()) {
                FileInputStream in = new FileInputStream(priv);
                if (start > 0) in.getChannel().position(start);
                return in;
            }
            if (r == null) return null;
            AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(r.uri(), "r");
            if (afd != null) {
                FileInputStream in = new FileInputStream(afd.getFileDescriptor());
                in.getChannel().position(afd.getStartOffset() + start);
                return new SeekStream(in, afd);
            }
            InputStream in = getContentResolver().openInputStream(r.uri());
            if (in != null && start > 0) {
                long skipped = 0;
                while (skipped < start) { long s = in.skip(start - skipped); if (s <= 0) break; skipped += s; }
            }
            return in;
        } catch (Exception e) { return null; }
    }
    static class SeekStream extends FilterInputStream {
        private final AssetFileDescriptor afd;
        SeekStream(InputStream in, AssetFileDescriptor afd) { super(in); this.afd = afd; }
        @Override public void close() throws java.io.IOException {
            try { super.close(); } finally { afd.close(); }
        }
    }
    static class Limited extends InputStream {
        private final InputStream in; private long left;
        Limited(InputStream in, long n) { this.in = in; left = n; }
        @Override public int read() throws java.io.IOException {
            if (left <= 0) return -1; int r = in.read(); if (r >= 0) left--; return r;
        }
        @Override public int read(byte[] b, int off, int len) throws java.io.IOException {
            if (left <= 0) return -1;
            int r = in.read(b, off, (int) Math.min(len, left));
            if (r > 0) left -= r; return r;
        }
        @Override public void close() throws java.io.IOException { in.close(); }
    }
    private String mimeOf(String id, String name) {
        JSONObject r = items().optJSONObject(id);
        if (r != null && r.has("mime")) return r.optString("mime");
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".mov")) return "video/quicktime";
        if (n.endsWith(".mkv")) return "video/x-matroska";
        if (n.endsWith(".webm")) return "video/webm";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".heic")) return "image/heic";
        return "image/jpeg";
    }

    // Miniatura de 512px (nítida na grade e na capa do vídeo): sistema (cache do
    // Android) -> disco -> decodificação amostrada. Nunca a foto inteira.
    private final ConcurrentHashMap<String, Object> thumbLocks = new ConcurrentHashMap<>();
    private File thumb(String id) {
        // Uma geração por foto de cada vez; pedidos repetidos esperam o cache.
        Object lock = thumbLocks.computeIfAbsent(id, k -> new Object());
        synchronized (lock) { return thumbLocked(id); }
    }
    private File thumbLocked(String id) {
        try {
            Row r = rowFor(id);
            File priv = privateFile(id);
            long size = priv != null && priv.exists() ? priv.length() : (r != null ? r.size : 0);
            long stamp = priv != null && priv.exists() ? priv.lastModified() : (r != null ? r.date : 0);
            File dir = new File(getCacheDir(), "thumbs"); dir.mkdirs();
            File t = new File(dir, id.replaceAll("[^A-Za-z0-9_-]", "_") + "_" + size + "_" + stamp + "_512.jpg");
            if (t.exists() && t.length() > 0) return t;
            Bitmap bmp = null;
            if (r != null && Build.VERSION.SDK_INT >= 29) {
                try { bmp = getContentResolver().loadThumbnail(r.uri(), new Size(512, 512), null); }
                catch (Exception ignored) {}
            }
            if (bmp == null) {
                boolean video = r != null ? r.video
                        : items().optJSONObject(id) != null && items().optJSONObject(id).optBoolean("video");
                if (video) {
                    MediaMetadataRetriever mm = new MediaMetadataRetriever();
                    try {
                        if (priv != null && priv.exists()) mm.setDataSource(priv.getAbsolutePath());
                        else if (r != null) mm.setDataSource(this, r.uri());
                        if (Build.VERSION.SDK_INT >= 27)
                            bmp = mm.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512);
                        else bmp = mm.getFrameAtTime(0);
                    } catch (Exception ignored) {}
                    mm.release();
                } else {
                    BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
                    InputStream in1 = openMedia(id, r, priv);
                    if (in1 != null) { BitmapFactory.decodeStream(in1, null, o); in1.close(); }
                    int s = 1; while (Math.max(o.outWidth, o.outHeight) / (s * 2) >= 512) s *= 2;
                    o.inJustDecodeBounds = false; o.inSampleSize = s;
                    InputStream in2 = openMedia(id, r, priv);
                    if (in2 != null) { bmp = BitmapFactory.decodeStream(in2, null, o); in2.close(); }
                    if (bmp != null && priv != null && priv.exists()) bmp = applyExif(priv, bmp);
                    else if (bmp != null && r != null && (r.orientation == 90 || r.orientation == 180 || r.orientation == 270)) {
                        Matrix m = new Matrix(); m.postRotate(r.orientation);
                        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                    }
                }
            }
            if (bmp == null) return null;
            if (Math.max(bmp.getWidth(), bmp.getHeight()) > 512) {
                float k = 512f / Math.max(bmp.getWidth(), bmp.getHeight());
                bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, (int) (bmp.getWidth() * k)),
                        Math.max(1, (int) (bmp.getHeight() * k)), true);
            }
            File tmp = new File(dir, t.getName() + "." + Thread.currentThread().getId() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            bmp.compress(Bitmap.CompressFormat.JPEG, 88, out); out.close();
            tmp.renameTo(t);
            return t;
        } catch (Exception e) { return null; }
    }
    private InputStream openMedia(String id, Row r, File priv) throws Exception {
        if (priv != null && priv.exists()) return new FileInputStream(priv);
        if (r != null) return getContentResolver().openInputStream(r.uri());
        return null;
    }
    private Bitmap applyExif(File f, Bitmap bmp) {
        try {
            int o = new ExifInterface(f.getAbsolutePath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
            Matrix m = new Matrix();
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
                default: return bmp;
            }
            return Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        } catch (Exception e) { return bmp; }
    }

    private void purgeTrash() {
        Executors.newSingleThreadExecutor().execute(() -> {
            long now = System.currentTimeMillis(); boolean changed = false;
            List<String> dead = new ArrayList<>();
            Iterator<String> it = items().keys();
            while (it.hasNext()) {
                String id = it.next(); JSONObject r = items().optJSONObject(id);
                if (r != null && r.optBoolean("trashed") && r.optLong("trashedAt") > 0
                        && now - r.optLong("trashedAt") >= 30L * 24 * 3600 * 1000) dead.add(id);
            }
            for (String id : dead) if (deleteForeverOne(id, false)) changed = true;
            if (changed) { saveDb(); invalidate(); }
        });
    }
    // prompt=false: só apaga se não precisar de confirmação (ex.: limpeza ao abrir).
    private boolean deleteForeverOne(String id, boolean prompt) {
        try {
            File priv = privateFile(id);
            if (priv != null) {
                if (priv.exists()) priv.delete();
                items().remove(id);
                return true;
            }
            Row r = rowFor(id);
            if (r == null) { items().remove(id); return true; }
            List<Uri> need = new ArrayList<>();
            if (tryDelete(r, need)) { items().remove(id); return true; }
            if (prompt && !need.isEmpty()) flushDeleteConsent(need, new ArrayList<>(java.util.Collections.singletonList(id)));
            return false;
        } catch (Exception e) { return false; }
    }
    private String ok() { return "{\"ok\":true}"; }
    private String err(String m) {
        try { return new JSONObject().put("ok", false).put("error", m).toString(); }
        catch (Exception e) { return "{\"ok\":false}"; }
    }
    private List<String> ids(String json) {
        List<String> out = new ArrayList<>();
        try { JSONArray a = new JSONArray(json); for (int i = 0; i < a.length(); i++) out.add(a.optString(i)); }
        catch (Exception ignored) {}
        return out;
    }
    // Insere mídia nova no MediaStore (arquivo nosso, sem pedir consentimento).
    private Uri insertMedia(boolean video, String name, String mime, String rel) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        if (Build.VERSION.SDK_INT >= 29) {
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        } else {
            File dest = new File(Environment.getExternalStorageDirectory(), rel + name);
            dest.getParentFile().mkdirs();
            v.put(MediaStore.MediaColumns.DATA, dest.getAbsolutePath());
        }
        return getContentResolver().insert(video
                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
    }
    private void finishInsert(Uri u) {
        if (Build.VERSION.SDK_INT >= 29 && u != null) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            try { getContentResolver().update(u, v, null, null); } catch (Exception ignored) {}
        }
        invalidate();
    }

    public class Bridge {
        @JavascriptInterface public String listMedia() {
            try {
                JSONArray arr = new JSONArray();
                Set<String> seen = new HashSet<>();
                for (Row r : scan(true)) {
                    seen.add(r.id);
                    JSONObject rec = items().optJSONObject(r.id);
                    JSONObject o = new JSONObject();
                    o.put("id", r.id); o.put("name", r.name);
                    o.put("type", r.video ? "video" : "image");
                    o.put("mime", r.mime);
                    o.put("uri", "https://appassets.androidplatform.net/media/" + Uri.encode(r.id));
                    o.put("thumbUri", "https://appassets.androidplatform.net/thumb/" + Uri.encode(r.id));
                    o.put("size", r.size);
                    o.put("width", r.w); o.put("height", r.h); o.put("duration", r.dur);
                    o.put("date", rec != null && rec.has("date") ? rec.optLong("date") : r.date);
                    o.put("dateAdded", r.added);
                    o.put("trashedAt", rec != null && rec.optLong("trashedAt") > 0 ? rec.optLong("trashedAt") : JSONObject.NULL);
                    String alb = albumIdForRel(r.rel);
                    o.put("albumId", alb == null ? JSONObject.NULL : alb);
                    o.put("path", r.data != null ? r.data : r.rel + r.name);
                    o.put("favorite", rec != null && rec.optBoolean("favorite"));
                    o.put("trashed", rec != null && rec.optBoolean("trashed"));
                    o.put("private", false);
                    arr.put(o);
                }
                Iterator<String> it = items().keys();
                while (it.hasNext()) {
                    String id = it.next();
                    if (seen.contains(id)) continue;
                    JSONObject rec = items().optJSONObject(id);
                    if (rec == null || !rec.optBoolean("private")) continue;
                    File f = new File(rec.optString("privFile"));
                    if (!f.exists()) continue;
                    JSONObject o = new JSONObject();
                    o.put("id", id); o.put("name", rec.optString("name", f.getName()));
                    o.put("type", rec.optBoolean("video") ? "video" : "image");
                    o.put("mime", rec.optString("mime", "image/jpeg"));
                    o.put("uri", "https://appassets.androidplatform.net/media/" + Uri.encode(id));
                    o.put("thumbUri", "https://appassets.androidplatform.net/thumb/" + Uri.encode(id));
                    o.put("size", f.length());
                    o.put("width", rec.optInt("w")); o.put("height", rec.optInt("h"));
                    o.put("duration", rec.optLong("dur"));
                    o.put("date", rec.optLong("date", f.lastModified()));
                    o.put("dateAdded", rec.optLong("added", f.lastModified()));
                    o.put("trashedAt", rec.optLong("trashedAt") > 0 ? rec.optLong("trashedAt") : JSONObject.NULL);
                    o.put("albumId", rec.has("albumId") ? rec.optString("albumId") : JSONObject.NULL);
                    o.put("path", f.getAbsolutePath());
                    o.put("favorite", rec.optBoolean("favorite"));
                    o.put("trashed", rec.optBoolean("trashed"));
                    o.put("private", true);
                    arr.put(o);
                }
                return arr.toString();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }

        @JavascriptInterface public String listAlbums() {
            try {
                Map<String, JSONObject> map = new HashMap<>();
                for (Row r : scan(false)) {
                    String rel = r.rel == null ? "" : r.rel.replaceAll("/+$", "");
                    while (!rel.isEmpty()) {
                        String id = albumIdForRel(rel + "/");
                        if (!map.containsKey(id)) {
                            String parent = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/')) : "";
                            JSONObject o = new JSONObject();
                            o.put("id", id);
                            o.put("name", rel.substring(rel.lastIndexOf('/') + 1));
                            o.put("parentId", parent.isEmpty() ? JSONObject.NULL : albumIdForRel(parent + "/"));
                            map.put(id, o);
                        }
                        if (!rel.contains("/")) break;
                        rel = rel.substring(0, rel.lastIndexOf('/'));
                    }
                }
                Iterator<String> it = albumsDb().keys();
                while (it.hasNext()) {
                    String id = it.next(); JSONObject a = albumsDb().optJSONObject(id);
                    if (map.containsKey(id)) continue;
                    JSONObject o = new JSONObject();
                    o.put("id", id); o.put("name", a.optString("name"));
                    o.put("parentId", a.has("parentId") && !a.isNull("parentId") ? a.optString("parentId") : JSONObject.NULL);
                    map.put(id, o);
                }
                JSONArray arr = new JSONArray();
                for (JSONObject o : map.values()) arr.put(o);
                return arr.toString();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }

        @JavascriptInterface public String pickMedia(String albumId) {
            ui.post(() -> askMediaAccess());
            return ok();
        }
        @JavascriptInterface public String createAlbum(String id, String name, String parentId) {
            try {
                String parentRel = (parentId == null || parentId.isEmpty()) ? "Pictures/Agaleria/" : relForAlbum(parentId);
                if (parentRel == null) parentRel = "Pictures/Agaleria/";
                String rel = parentRel + name.replaceAll("[/\\\\]", "-") + "/";
                if (Build.VERSION.SDK_INT < 29)
                    new File(Environment.getExternalStorageDirectory(), rel).mkdirs();
                JSONObject a = new JSONObject();
                a.put("name", name); a.put("rel", rel);
                if (parentId != null && !parentId.isEmpty()) a.put("parentId", parentId);
                albumsDb().put(id, a); saveDb();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String updateAlbum(String id, String name, String parentId) {
            try {
                String rel = relForAlbum(id);
                if (rel == null) return err("Álbum não encontrado");
                String clean = rel.replaceAll("/+$", "");
                String parentRel = (parentId == null || parentId.isEmpty())
                    ? (clean.contains("/") ? clean.substring(0, clean.lastIndexOf('/') + 1) : "")
                    : relForAlbum(parentId);
                if (parentRel == null) parentRel = "";
                String newRel = parentRel + name.replaceAll("[/\\\\]", "-") + "/";
                if (!newRel.equals(rel)) {
                    // move a mídia da pasta (e subpastas) pelo MediaStore
                    List<Uri> need = new ArrayList<>();
                    List<Object[]> failed = new ArrayList<>();
                    for (Row r : scan(false)) {
                        if (r.rel != null && (r.rel.equals(rel) || r.rel.startsWith(rel))) {
                            ContentValues v = new ContentValues();
                            v.put(MediaStore.MediaColumns.RELATIVE_PATH, newRel + r.rel.substring(rel.length()));
                            if (!tryUpdate(r, v, need)) failed.add(new Object[]{r, v});
                        }
                    }
                    flushWriteConsent(need, () -> {
                        List<Uri> n2 = new ArrayList<>();
                        for (Object[] f : failed) tryUpdate((Row) f[0], (ContentValues) f[1], n2);
                    });
                    Iterator<String> it = albumsDb().keys();
                    while (it.hasNext()) {
                        JSONObject a = albumsDb().optJSONObject(it.next());
                        String rr = a.optString("rel");
                        if (rr.startsWith(rel)) try { a.put("rel", newRel + rr.substring(rel.length())); } catch (Exception ignored) {}
                    }
                }
                JSONObject a = albumsDb().optJSONObject(id);
                if (a == null) { a = new JSONObject(); albumsDb().put(id, a); }
                a.put("name", name); a.put("rel", newRel);
                if (parentId != null && !parentId.isEmpty()) a.put("parentId", parentId); else a.remove("parentId");
                saveDb(); invalidate();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String deleteAlbum(String id) {
            albumsDb().remove(id); saveDb();
            return ok();
        }

        @JavascriptInterface public String moveMedia(String idsJson, String albumId) {
            try {
                String rel = (albumId == null || albumId.isEmpty()) ? "Pictures/Agaleria/" : relForAlbum(albumId);
                if (rel == null) return err("Álbum não encontrado");
                List<Uri> need = new ArrayList<>();
                List<Object[]> failed = new ArrayList<>();
                for (String id : ids(idsJson)) {
                    JSONObject rec = items().optJSONObject(id);
                    if (rec != null && rec.optBoolean("private")) { rec.put("albumId", albumId); continue; }
                    Row r = rowFor(id);
                    if (r == null) continue;
                    recFor(id, r);
                    if (Build.VERSION.SDK_INT >= 29) {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.RELATIVE_PATH, rel);
                        if (!tryUpdate(r, v, need)) failed.add(new Object[]{r, v});
                    } else {
                        File dest = new File(Environment.getExternalStorageDirectory(), rel + r.name);
                        dest.getParentFile().mkdirs();
                        copyStream(new FileInputStream(r.data), new FileOutputStream(dest));
                        new File(r.data).delete();
                        MediaScannerConnection.scanFile(MainActivity.this, new String[]{dest.getAbsolutePath()}, null, null);
                    }
                }
                flushWriteConsent(need, () -> {
                    List<Uri> n2 = new ArrayList<>();
                    for (Object[] f : failed) tryUpdate((Row) f[0], (ContentValues) f[1], n2);
                });
                saveDb(); invalidate();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String setFavorite(String idsJson, boolean fav) {
            try {
                for (String id : ids(idsJson)) recFor(id, rowFor(id)).put("favorite", fav);
                saveDb(); return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String setTrashed(String idsJson, boolean trashed, long trashedAtMs) {
            try {
                for (String id : ids(idsJson)) {
                    JSONObject r = recFor(id, rowFor(id));
                    r.put("trashed", trashed);
                    r.put("trashedAt", trashed ? trashedAtMs : 0);
                }
                saveDb(); return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String setPrivate(String idsJson, boolean priv) {
            try {
                List<Uri> needDelete = new ArrayList<>();
                List<String> deleteIds = new ArrayList<>();
                for (String id : ids(idsJson)) {
                    JSONObject rec = rec(id);
                    if (priv && !rec.optBoolean("private")) {
                        Row r = rowFor(id);
                        if (r == null) continue;
                        File dir = new File(getFilesDir(), "private"); dir.mkdirs();
                        File dest = new File(dir, id + "_" + r.name);
                        long copied = copyStream(getContentResolver().openInputStream(r.uri()), new FileOutputStream(dest));
                        if (r.size > 0 && copied != r.size) { dest.delete(); return err("Cópia incompleta"); }
                        rec.put("private", true); rec.put("privFile", dest.getAbsolutePath());
                        rec.put("name", r.name); rec.put("mime", r.mime); rec.put("video", r.video);
                        rec.put("mediaId", r.mediaId);
                        rec.put("w", r.w); rec.put("h", r.h); rec.put("dur", r.dur);
                        rec.put("date", r.date); rec.put("added", r.added);
                        rec.put("origRel", r.rel);
                        String alb = albumIdForRel(r.rel);
                        if (alb != null) rec.put("albumId", alb);
                        List<Uri> need = new ArrayList<>();
                        if (!tryDelete(r, need)) { needDelete.addAll(need); deleteIds.add(id); }
                    } else if (!priv && rec.optBoolean("private")) {
                        File src = new File(rec.optString("privFile"));
                        String rel = rec.optString("origRel", "Pictures/Agaleria/");
                        if (rel.isEmpty()) rel = "Pictures/Agaleria/";
                        Uri u = insertMedia(rec.optBoolean("video"), rec.optString("name", src.getName()),
                                rec.optString("mime", "image/jpeg"), rel);
                        if (u == null) return err("Não foi possível devolver o arquivo");
                        copyStream(new FileInputStream(src), getContentResolver().openOutputStream(u));
                        finishInsert(u);
                        rec.put("mediaId", ContentUris.parseId(u));
                        rec.put("private", false); rec.remove("privFile");
                        src.delete();
                    }
                }
                // exclusão do original após copiar p/ privado: se o usuário negar,
                // o item continua visível fora do privado (nada é perdido).
                if (!needDelete.isEmpty() && Build.VERSION.SDK_INT >= 30)
                    askConsent(MediaStore.createDeleteRequest(getContentResolver(), needDelete));
                saveDb(); invalidate();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        private Uri shareUri(String id) {
            File priv = privateFile(id);
            if (priv != null && priv.exists())
                return Uri.parse("content://br.com.pedro.agaleria.fileprovider" + Uri.encode(priv.getAbsolutePath(), "/"));
            Row r = rowFor(id);
            return r != null ? r.uri() : null;
        }
        @JavascriptInterface public String shareFiles(String idsJson) {
            try {
                ArrayList<Uri> uris = new ArrayList<>(); String mime = "*/*";
                for (String id : ids(idsJson)) {
                    Uri u = shareUri(id); if (u == null) continue;
                    uris.add(u);
                    Row r = rowFor(id);
                    mime = r != null && r.mime != null ? r.mime : mimeOf(id, null);
                }
                if (uris.isEmpty()) return err("Arquivo não encontrado");
                Intent i;
                if (uris.size() == 1) {
                    i = new Intent(Intent.ACTION_SEND); i.setType(mime);
                    i.putExtra(Intent.EXTRA_STREAM, uris.get(0));
                } else {
                    i = new Intent(Intent.ACTION_SEND_MULTIPLE); i.setType("*/*");
                    i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
                }
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ui.post(() -> startActivity(Intent.createChooser(i, "Compartilhar")));
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String renameFile(String id, String name) {
            try {
                JSONObject rec = rec(id);
                if (rec.optBoolean("private")) {
                    File src = new File(rec.optString("privFile"));
                    File dest = new File(src.getParentFile(), id + "_" + name);
                    if (!src.renameTo(dest)) copyStream(new FileInputStream(src), new FileOutputStream(dest));
                    if (src.exists() && !src.equals(dest)) src.delete();
                    rec.put("privFile", dest.getAbsolutePath()); rec.put("name", name);
                } else {
                    Row r = rowFor(id); if (r == null) return err("Arquivo não encontrado");
                    recFor(id, r);
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                    List<Uri> need = new ArrayList<>();
                    if (!tryUpdate(r, v, need))
                        flushWriteConsent(need, () -> tryUpdate(r, v, new ArrayList<>()));
                    rec.put("name", name);
                }
                saveDb(); invalidate();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String setDateTime(String id, String epochMs) {
            try {
                long ms = Long.parseLong(epochMs);
                JSONObject rec = rec(id); rec.put("date", ms);
                File priv = privateFile(id);
                if (priv != null && priv.exists()) {
                    priv.setLastModified(ms);
                    if (!rec.optBoolean("video")) {
                        try {
                            ExifInterface ex = new ExifInterface(priv.getAbsolutePath());
                            String s = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date(ms));
                            ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, s);
                            ex.setAttribute(ExifInterface.TAG_DATETIME, s);
                            ex.saveAttributes();
                        } catch (Exception ignored) {}
                    }
                } else {
                    Row r = rowFor(id);
                    if (r != null) {
                        recFor(id, r); rec.put("date", ms);
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.DATE_TAKEN, ms);
                        v.put(MediaStore.MediaColumns.DATE_MODIFIED, ms / 1000);
                        List<Uri> need = new ArrayList<>();
                        if (!tryUpdate(r, v, need))
                            flushWriteConsent(need, () -> tryUpdate(r, v, new ArrayList<>()));
                    }
                }
                saveDb(); invalidate();
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String deleteForever(String idsJson) {
            List<Uri> need = new ArrayList<>();
            List<String> pending = new ArrayList<>();
            for (String id : ids(idsJson)) {
                File priv = privateFile(id);
                if (priv != null) { if (priv.exists()) priv.delete(); items().remove(id); continue; }
                Row r = rowFor(id);
                if (r == null) { items().remove(id); continue; }
                List<Uri> n = new ArrayList<>();
                if (tryDelete(r, n)) items().remove(id);
                else if (!n.isEmpty()) { need.addAll(n); pending.add(id); }
            }
            flushDeleteConsent(need, pending);
            saveDb(); invalidate();
            return ok();
        }
        @JavascriptInterface public String openFile(String id) {
            try {
                Uri u = shareUri(id); if (u == null) return err("Arquivo não encontrado");
                Row r = rowFor(id);
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(u, r != null && r.mime != null ? r.mime : mimeOf(id, null));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                ui.post(() -> startActivity(Intent.createChooser(i, "Abrir com")));
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String saveImage(String srcId, String dataUrl, String name, String albumId) {
            try {
                String b64 = dataUrl.contains(",") ? dataUrl.substring(dataUrl.indexOf(',') + 1) : dataUrl;
                byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                JSONObject src = items().optJSONObject(srcId);
                boolean priv = src != null && src.optBoolean("private");
                String newId;
                if (priv) {
                    newId = "i" + System.currentTimeMillis();
                    File dir = new File(getFilesDir(), "private"); dir.mkdirs();
                    File dest = new File(dir, newId + "_" + name);
                    FileOutputStream o = new FileOutputStream(dest); o.write(bytes); o.close();
                    JSONObject rec = rec(newId);
                    rec.put("private", true); rec.put("privFile", dest.getAbsolutePath());
                    rec.put("name", name); rec.put("mime", "image/jpeg"); rec.put("video", false);
                    rec.put("date", System.currentTimeMillis()); rec.put("added", System.currentTimeMillis());
                    if (albumId != null && !albumId.isEmpty()) rec.put("albumId", albumId);
                    BitmapFactory.Options op = new BitmapFactory.Options(); op.inJustDecodeBounds = true;
                    BitmapFactory.decodeFile(dest.getAbsolutePath(), op);
                    rec.put("w", op.outWidth); rec.put("h", op.outHeight);
                } else {
                    String rel = (albumId == null || albumId.isEmpty()) ? "Pictures/Agaleria/" : relForAlbum(albumId);
                    if (rel == null) rel = "Pictures/Agaleria/";
                    Uri u = insertMedia(false, name, "image/jpeg", rel);
                    if (u == null) return err("Não foi possível salvar a cópia");
                    OutputStream o = getContentResolver().openOutputStream(u);
                    o.write(bytes); o.close();
                    finishInsert(u);
                    newId = "i" + ContentUris.parseId(u);
                }
                saveDb(); invalidate();
                return new JSONObject().put("ok", true).put("id", newId).toString();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
        @JavascriptInterface public String exportVideo(String srcId, String optsJson) {
            try {
                JSONObject o = new JSONObject(optsJson);
                String jobId = o.optString("jobId");
                Executors.newSingleThreadExecutor().execute(() -> {
                    String newId = null; String error = null;
                    try { newId = doExport(srcId, o); }
                    catch (Exception e) { error = String.valueOf(e.getMessage()); }
                    final String nid = newId, er = error;
                    invalidate();
                    ui.post(() -> web.evaluateJavascript(
                        "window.Agaleria&&Agaleria.onExport('" + jobId + "'," + (er == null) + ",'" +
                        (er == null ? nid : er.replace("'", " ")) + "')", null));
                });
                return ok();
            } catch (Exception e) { return err(String.valueOf(e.getMessage())); }
        }
    }

    // Estúdio: remux com corte, mudo, velocidade (escala de timestamps) e rotação (orientation hint).
    // Brilho/saturação exigiriam transcodificação com GL: ignorados nesta versão.
    private String doExport(String srcId, JSONObject o) throws Exception {
        Row row = rowFor(srcId);
        File privSrc = privateFile(srcId);
        if (row == null && (privSrc == null || !privSrc.exists())) throw new Exception("Vídeo não encontrado");
        long startMs = o.optLong("startMs", 0);
        long endMs = o.optLong("endMs", 0);
        double speed = o.optDouble("speed", 1.0); if (speed <= 0) speed = 1.0;
        boolean mute = o.optBoolean("mute");
        int rotate = o.optInt("rotate", 0);
        String name = o.optString("name", "video-editado.mp4");
        if (!name.toLowerCase(Locale.ROOT).endsWith(".mp4")) name += ".mp4";
        boolean priv = o.optBoolean("private");
        String albumId = o.optString("albumId", "");
        File dest;
        String newId = "v" + System.currentTimeMillis();
        if (priv) {
            File dir = new File(getFilesDir(), "private"); dir.mkdirs();
            dest = new File(dir, newId + "_" + name);
        } else {
            File dir = new File(getCacheDir(), "export"); dir.mkdirs();
            dest = new File(dir, newId + "_" + name);
        }
        MediaExtractor ex = new MediaExtractor();
        if (privSrc != null && privSrc.exists()) ex.setDataSource(privSrc.getAbsolutePath());
        else ex.setDataSource(this, row.uri(), null);
        MediaMuxer mux = new MediaMuxer(dest.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        Map<Integer, Integer> trackMap = new HashMap<>();
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat fmt = ex.getTrackFormat(i);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            if (mute && mime != null && mime.startsWith("audio")) continue;
            ex.selectTrack(i);
            trackMap.put(i, mux.addTrack(fmt));
        }
        if (rotate != 0) mux.setOrientationHint(((rotate % 360) + 360) % 360);
        mux.start();
        if (startMs > 0) ex.seekTo(startMs * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        ByteBuffer buf = ByteBuffer.allocate(1024 * 1024);
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long firstPts = -1;
        while (true) {
            int track = ex.getSampleTrackIndex();
            if (track < 0) break;
            long pts = ex.getSampleTime();
            if (endMs > 0 && pts > endMs * 1000) break;
            int size = ex.readSampleData(buf, 0);
            if (size < 0) break;
            if (trackMap.containsKey(track)) {
                if (firstPts < 0) firstPts = pts;
                info.offset = 0; info.size = size;
                info.presentationTimeUs = (long) ((pts - firstPts) / speed);
                info.flags = (ex.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                    ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
                mux.writeSampleData(trackMap.get(track), buf, info);
            }
            ex.advance();
        }
        mux.stop(); mux.release(); ex.release();
        if (priv) {
            JSONObject rec = rec(newId);
            rec.put("private", true); rec.put("privFile", dest.getAbsolutePath());
            rec.put("name", name); rec.put("mime", "video/mp4"); rec.put("video", true);
            rec.put("date", System.currentTimeMillis()); rec.put("added", System.currentTimeMillis());
            if (!albumId.isEmpty()) rec.put("albumId", albumId);
            MediaMetadataRetriever mm = new MediaMetadataRetriever();
            mm.setDataSource(dest.getAbsolutePath());
            rec.put("dur", Long.parseLong(mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
            rec.put("w", Integer.parseInt(mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)));
            rec.put("h", Integer.parseInt(mm.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)));
            mm.release();
            saveDb();
        } else {
            String rel = albumId.isEmpty() ? "Movies/Agaleria/" : relForAlbum(albumId);
            if (rel == null) rel = "Movies/Agaleria/";
            Uri u = insertMedia(true, name, "video/mp4", rel);
            if (u == null) throw new Exception("Não foi possível salvar o vídeo");
            copyStream(new FileInputStream(dest), getContentResolver().openOutputStream(u));
            finishInsert(u);
            dest.delete();
            newId = "v" + ContentUris.parseId(u);
        }
        return newId;
    }
}
