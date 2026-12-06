package com.nyxis.launcher;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.DisplayCutout;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {
    static final int REQ_ROLE = 11, REQ_PERM = 12;

    WebView ui;
    FrameLayout root, box;
    final Map<Integer, WebView> tabs = new HashMap<>();
    int cur = -1;
    float density;
    float safeTop = 0; // chiều cao tai thỏ (dp)
    SharedPreferences prefs;
    View customView;
    WebChromeClient.CustomViewCallback customCb;
    // Khóa: bật khi mở app và mỗi khi tắt màn hình; tắt khi nhập đúng mật khẩu
    volatile boolean locked = true;

    final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            locked = true;
            if (ui != null) ui.evaluateJavascript("window.onScreenOff&&onScreenOff()", null);
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("nyxis", MODE_PRIVATE);
        density = getResources().getDisplayMetrics().density;
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        IntentFilter sf = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenRx, sf, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenRx, sf);

        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF121214);
        // Tràn viền: chỉ chừa chỗ cho bàn phím; tai thỏ báo cho giao diện qua biến --safe-top
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            int t = 0;
            if (Build.VERSION.SDK_INT >= 28) {
                DisplayCutout c = ins.getDisplayCutout();
                if (c != null) t = c.getSafeInsetTop();
            }
            safeTop = t / density;
            applySafeTop();
            v.setPadding(0, 0, 0, ins.getSystemWindowInsetBottom());
            return ins;
        });

        ui = new WebView(this);
        ui.setBackgroundColor(0xFF121214);
        // Không cho autofill/lưu mật khẩu chen vào ô nhập mật khẩu ẩn
        ui.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WebSettings s = ui.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setMediaPlaybackRequiresUserGesture(false);
        ui.setOverScrollMode(View.OVER_SCROLL_NEVER);
        ui.addJavascriptInterface(new Bridge(), "Android");
        ui.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String u) {
                applySafeTop();
            }
        });
        root.addView(ui, new FrameLayout.LayoutParams(-1, -1));

        box = new FrameLayout(this);
        box.setVisibility(View.GONE);
        root.addView(box, new FrameLayout.LayoutParams(0, 0));

        setContentView(root);
        hideBars();
        ui.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(screenRx);
        } catch (Exception e) {
        }
        super.onDestroy();
    }

    void applySafeTop() {
        if (ui != null) {
            ui.evaluateJavascript("document.documentElement.style.setProperty('--safe-top','" + safeTop
                    + "px');window.stay&&stay()", null);
        }
    }

    void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onWindowFocusChanged(boolean f) {
        super.onWindowFocusChanged(f);
        if (f) hideBars();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.evaluateJavascript("window.onResumeApp&&onResumeApp()", null);
        askPerms();
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        // Bấm nút Home thì về đồng hồ
        ui.evaluateJavascript("window.onHome&&onHome()", null);
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            hideCustom();
            return;
        }
        WebView w = tabs.get(cur);
        if (box.getVisibility() == View.VISIBLE && w != null && w.canGoBack()) {
            w.goBack();
            return;
        }
        ui.evaluateJavascript("window.onBackKey&&onBackKey()", null);
    }

    // Thoát toàn màn hình video: về lại chiều dọc
    void hideCustom() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        if (customCb != null) customCb.onCustomViewHidden();
        customCb = null;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
    }

    // ---- Quyền ----
    boolean hasStorage() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    void requestStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERM);
        }
    }

    boolean isHome() {
        if (Build.VERSION.SDK_INT >= 29) {
            return getSystemService(RoleManager.class).isRoleHeld(RoleManager.ROLE_HOME);
        }
        ResolveInfo ri = getPackageManager().resolveActivity(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && getPackageName().equals(ri.activityInfo.packageName);
    }

    void requestHome() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_ROLE);
                }
            } else {
                startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
            }
        } catch (Exception e) {
        }
    }

    // Lần lượt hỏi: quyền tệp, rồi đặt làm màn hình chính (mỗi thứ hỏi 1 lần)
    void askPerms() {
        if (!hasStorage() && !prefs.getBoolean("s", false)) {
            prefs.edit().putBoolean("s", true).apply();
            requestStorage();
            return;
        }
        if (!isHome() && !prefs.getBoolean("h", false)) {
            prefs.edit().putBoolean("h", true).apply();
            requestHome();
        }
    }

    void toast(String m) {
        runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
    }

    // ---- Mật khẩu (chỉ lưu bản băm) ----
    static String hash(String s) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            byte[] b = d.digest(("nyxis:" + s).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    // ---- Browser thật: mỗi tab là một WebView, đặt đè lên vùng viewport của giao diện ----
    @SuppressLint("SetJavaScriptEnabled")
    WebView newTab(final int id) {
        WebView w = new WebView(this);
        w.setBackgroundColor(0); // trong suốt: trang trống để lộ nền của app
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setUserAgentString(s.getUserAgentString().replace("; wv", ""));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                String u = r.getUrl().toString();
                if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("about:")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, r.getUrl()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) {
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView v, String u, Bitmap f) {
                push(id, v);
            }

            @Override
            public void onPageFinished(WebView v, String u) {
                push(id, v);
            }

            @Override
            public void doUpdateVisitedHistory(WebView v, String u, boolean r) {
                push(id, v);
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onReceivedTitle(WebView v, String t) {
                push(id, v);
            }

            // Phóng to video (YouTube...): phủ toàn màn hình và xoay ngang
            @Override
            public void onShowCustomView(View v, CustomViewCallback cb) {
                if (customView != null) {
                    cb.onCustomViewHidden();
                    return;
                }
                customView = v;
                customCb = cb;
                v.setBackgroundColor(0xFF000000);
                root.addView(v, new FrameLayout.LayoutParams(-1, -1));
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }

            @Override
            public void onHideCustomView() {
                hideCustom();
            }

            @Override
            public Bitmap getDefaultVideoPoster() {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
            }
        });
        w.setDownloadListener((url, ua, cd, mime, len) -> download(url, ua, cd, mime));
        return w;
    }

    void push(int id, WebView v) {
        try {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("title", v.getTitle() == null ? "" : v.getTitle());
            o.put("url", v.getUrl() == null ? "" : v.getUrl());
            o.put("back", v.canGoBack());
            o.put("fwd", v.canGoForward());
            ui.evaluateJavascript("window.onBrowserState&&onBrowserState(" + o + ")", null);
        } catch (Exception e) {
        }
    }

    void download(String url, String ua, String cd, String mime) {
        try {
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
            r.setMimeType(mime);
            r.addRequestHeader("User-Agent", ua);
            String ck = CookieManager.getInstance().getCookie(url);
            if (ck != null) r.addRequestHeader("Cookie", ck);
            String name = URLUtil.guessFileName(url, cd, mime);
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            toast("Đang tải: " + name);
        } catch (Exception e) {
            toast("Không tải được file này");
        }
    }

    // ---- File: mở và cài đặt ----
    void openFile(String path) {
        try {
            File f = new File(path);
            Uri u = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            String n = f.getName().toLowerCase();
            int d = n.lastIndexOf('.');
            String mime = d < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(n.substring(d + 1));
            Intent i = new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime == null ? "*/*" : mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            toast("Không có ứng dụng để mở file này");
        }
    }

    static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        int r;
        while ((r = in.read(b)) != -1) out.write(b, 0, r);
    }

    void copy(PackageInstaller.Session s, String name, InputStream in, long size) throws IOException {
        try (OutputStream out = s.openWrite(name, 0, size)) {
            pipe(in, out);
            s.fsync(out);
        }
    }

    // apk: 1 file; xapk / apks / apkm: giải nén các file .apk bên trong rồi cài cùng lúc
    void doInstall(String path) throws Exception {
        PackageInstaller pi = getPackageManager().getPackageInstaller();
        int id = pi.createSession(new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL));
        PackageInstaller.Session s = pi.openSession(id);
        try {
            int n = 0;
            if (path.toLowerCase().endsWith(".apk")) {
                File f = new File(path);
                try (InputStream in = new FileInputStream(f)) {
                    copy(s, "base.apk", in, f.length());
                }
                n = 1;
            } else {
                try (ZipFile z = new ZipFile(path)) {
                    Enumeration<? extends ZipEntry> en = z.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (e.isDirectory() || !e.getName().toLowerCase().endsWith(".apk")) continue;
                        try (InputStream in = z.getInputStream(e)) {
                            copy(s, "s" + (n++) + ".apk", in, e.getSize());
                        }
                    }
                }
            }
            if (n == 0) throw new IOException("Không có file apk bên trong");
            PendingIntent pe = PendingIntent.getBroadcast(this, id, new Intent(this, InstallReceiver.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            s.commit(pe.getIntentSender());
        } catch (Exception e) {
            s.abandon();
            throw e;
        } finally {
            s.close();
        }
    }

    static String norm(String s) {
        return s == null ? "" : s.toLowerCase().replaceAll("\\s+", "");
    }

    // ---- Thao tác file: tạo, xóa, đổi tên, chép, cắt, nén, giải nén ----
    static File[] files(JSONArray a) throws Exception {
        File[] r = new File[a.length()];
        for (int i = 0; i < r.length; i++) r[i] = new File(a.getString(i));
        return r;
    }

    // Trùng tên thì thêm " (1)", " (2)"...
    static File unique(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int d = name.lastIndexOf('.');
        String base = d > 0 ? name.substring(0, d) : name;
        String ext = d > 0 ? name.substring(d) : "";
        for (int i = 1; ; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
    }

    static void deleteRec(File f) throws IOException {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) for (File x : c) deleteRec(x);
        }
        if (!f.delete() && f.exists()) throw new IOException("Không xóa được " + f.getName());
    }

    static void copyRec(File s, File t) throws IOException {
        if (s.isDirectory()) {
            t.mkdirs();
            File[] c = s.listFiles();
            if (c != null) for (File x : c) copyRec(x, new File(t, x.getName()));
        } else {
            try (InputStream in = new FileInputStream(s); OutputStream out = new FileOutputStream(t)) {
                pipe(in, out);
            }
        }
    }

    static void addZip(ZipOutputStream z, File f, String name, File skip) throws IOException {
        if (f.getCanonicalFile().equals(skip)) return;
        if (f.isDirectory()) {
            z.putNextEntry(new ZipEntry(name + "/"));
            z.closeEntry();
            File[] c = f.listFiles();
            if (c != null) for (File x : c) addZip(z, x, name + "/" + x.getName(), skip);
        } else {
            z.putNextEntry(new ZipEntry(name));
            try (InputStream in = new FileInputStream(f)) {
                pipe(in, z);
            }
            z.closeEntry();
        }
    }

    static void unzip(File zip, File dest) throws IOException {
        String base = dest.getCanonicalPath() + File.separator;
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                File t = new File(dest, e.getName());
                if (!t.getCanonicalPath().startsWith(base)) throw new IOException("Đường dẫn không hợp lệ trong file nén");
                if (e.isDirectory()) {
                    t.mkdirs();
                    continue;
                }
                t.getParentFile().mkdirs();
                try (InputStream in = z.getInputStream(e); OutputStream out = new FileOutputStream(t)) {
                    pipe(in, out);
                }
            }
        }
    }

    void fsRun(JSONObject o) throws Exception {
        String op = o.getString("op");
        if (op.equals("mkdir")) {
            File f = new File(o.getString("path"));
            if (f.exists()) throw new IOException("Tên đã tồn tại");
            if (!f.mkdirs()) throw new IOException("Không tạo được thư mục");
        } else if (op.equals("touch")) {
            File f = new File(o.getString("path"));
            if (f.exists()) throw new IOException("Tên đã tồn tại");
            if (!f.createNewFile()) throw new IOException("Không tạo được tập tin");
        } else if (op.equals("newzip")) {
            File f = new File(o.getString("path"));
            if (f.exists()) throw new IOException("Tên đã tồn tại");
            try (FileOutputStream out = new FileOutputStream(f)) {
                // File zip rỗng hợp lệ (chỉ có phần kết thúc)
                out.write(new byte[]{0x50, 0x4B, 5, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});
            }
        } else if (op.equals("delete")) {
            for (File f : files(o.getJSONArray("src"))) deleteRec(f);
        } else if (op.equals("rename")) {
            File f = new File(o.getString("path"));
            File t = new File(f.getParentFile(), o.getString("name"));
            if (t.exists()) throw new IOException("Tên đã tồn tại");
            if (!f.renameTo(t)) throw new IOException("Không đổi tên được");
        } else if (op.equals("copy") || op.equals("move")) {
            File d = new File(o.getString("dst"));
            boolean mv = op.equals("move");
            for (File s : files(o.getJSONArray("src"))) {
                if (mv && d.getCanonicalFile().equals(s.getCanonicalFile().getParentFile())) continue;
                File t = unique(d, s.getName());
                if (s.isDirectory() && t.getCanonicalPath().startsWith(s.getCanonicalPath() + File.separator)) {
                    throw new IOException("Không thể chép thư mục vào chính nó");
                }
                if (mv) {
                    if (!s.renameTo(t)) {
                        copyRec(s, t);
                        deleteRec(s);
                    }
                } else {
                    copyRec(s, t);
                }
            }
        } else if (op.equals("zip")) {
            File z = unique(new File(o.getString("dir")), o.getString("name"));
            File skip = z.getCanonicalFile();
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(z))) {
                for (File s : files(o.getJSONArray("src"))) addZip(out, s, s.getName(), skip);
            }
        } else if (op.equals("unzip")) {
            unzip(new File(o.getString("zip")), new File(o.getString("dir")));
        }
    }

    // ---- Cầu nối cho giao diện HTML ----
    class Bridge {
        @JavascriptInterface
        public String home() {
            return Environment.getExternalStorageDirectory().getAbsolutePath();
        }

        @JavascriptInterface
        public boolean hasStorage() {
            return MainActivity.this.hasStorage();
        }

        @JavascriptInterface
        public void askStorage() {
            runOnUiThread(() -> requestStorage());
        }

        @JavascriptInterface
        public void msg(String m) {
            MainActivity.this.toast(m);
        }

        // Mật khẩu: "new" = chưa đặt lần nào, "set" = đã có, "off" = đã xóa (không khóa)
        @JavascriptInterface
        public String pwState() {
            if (prefs.contains("pw")) return "set";
            return prefs.getBoolean("pwoff", false) ? "off" : "new";
        }

        @JavascriptInterface
        public boolean pwCheck(String p) {
            String h = prefs.getString("pw", null);
            return h != null && !h.isEmpty() && h.equals(hash(p));
        }

        @JavascriptInterface
        public void pwSet(String p) {
            prefs.edit().putString("pw", hash(p)).remove("pwoff").apply();
        }

        @JavascriptInterface
        public void pwClear() {
            prefs.edit().remove("pw").putBoolean("pwoff", true).apply();
        }

        // Trạng thái khóa: bật khi mở app và khi tắt màn hình; vuốt xuống ở đồng hồ cũng khóa nhanh
        @JavascriptInterface
        public boolean isLocked() {
            return locked;
        }

        @JavascriptInterface
        public void setLocked(boolean v) {
            locked = v;
            if (v) runOnUiThread(() -> ui.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS));
        }

        // Bật / tắt bàn phím
        @JavascriptInterface
        public void kbd(boolean show) {
            runOnUiThread(() -> {
                InputMethodManager m = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (show) {
                    ui.requestFocus();
                    m.showSoftInput(ui, 0);
                } else {
                    m.hideSoftInputFromWindow(ui.getWindowToken(), 0);
                }
            });
        }

        @JavascriptInterface
        public String list(String path) {
            JSONArray arr = new JSONArray();
            try {
                File[] fs = new File(path).listFiles();
                if (fs != null) {
                    Arrays.sort(fs, (a, c) -> {
                        if (a.isDirectory() != c.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(c.getName());
                    });
                    for (File f : fs) {
                        JSONObject o = new JSONObject();
                        o.put("name", f.getName());
                        o.put("dir", f.isDirectory());
                        arr.put(o);
                    }
                }
            } catch (Exception e) {
            }
            return arr.toString();
        }

        // Tìm file theo tên trong bộ nhớ (không phân biệt hoa thường); dùng cho wallpaper và avatar
        @JavascriptInterface
        public String findFile(String name) {
            try {
                if (name.startsWith("/") && new File(name).isFile()) return name;
                String want = name.toLowerCase();
                ArrayDeque<File> q = new ArrayDeque<>();
                q.add(Environment.getExternalStorageDirectory());
                int seen = 0;
                while (!q.isEmpty() && seen < 40000) {
                    File[] fs = q.poll().listFiles();
                    if (fs == null) continue;
                    for (File f : fs) {
                        seen++;
                        if (f.isDirectory()) {
                            if (!f.getName().equals("Android")) q.add(f);
                        } else if (f.getName().toLowerCase().equals(want)) {
                            return f.getAbsolutePath();
                        }
                    }
                }
            } catch (Exception e) {
            }
            return "";
        }

        @JavascriptInterface
        public String readText(String path) {
            try (FileInputStream in = new FileInputStream(path)) {
                byte[] buf = new byte[100000];
                int n = in.read(buf);
                return new String(buf, 0, Math.max(n, 0), "UTF-8");
            } catch (Exception e) {
                return "";
            }
        }

        // Chạy thao tác file ở luồng riêng, xong thì gọi lại window.onFs(id, ok, msg)
        @JavascriptInterface
        public void fs(String json, int cb) {
            new Thread(() -> {
                boolean ok = true;
                String m = "";
                try {
                    fsRun(new JSONObject(json));
                } catch (Exception e) {
                    ok = false;
                    m = String.valueOf(e.getMessage());
                }
                final boolean fok = ok;
                final String fm = m;
                runOnUiThread(() -> ui.evaluateJavascript(
                        "window.onFs&&onFs(" + cb + "," + fok + "," + JSONObject.quote(fm) + ")", null));
            }).start();
        }

        @JavascriptInterface
        public void open(String path) {
            runOnUiThread(() -> openFile(path));
        }

        @JavascriptInterface
        public void install(String path) {
            if (!getPackageManager().canRequestPackageInstalls()) {
                runOnUiThread(() -> {
                    MainActivity.this.toast("Hãy bật cho phép cài ứng dụng, rồi quay lại bấm Cài đặt lần nữa");
                    startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + getPackageName())));
                });
                return;
            }
            try {
                doInstall(path);
            } catch (Exception e) {
                MainActivity.this.toast("Lỗi cài đặt: " + e.getMessage());
            }
        }

        // Mở ứng dụng theo tên (ví dụ: discord)
        @JavascriptInterface
        public boolean launchApp(String q) {
            String k = norm(q);
            if (k.isEmpty()) return false;
            PackageManager pm = getPackageManager();
            Intent m = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            String best = null;
            int rank = 9;
            for (ResolveInfo r : pm.queryIntentActivities(m, 0)) {
                String n = norm(String.valueOf(r.loadLabel(pm)));
                int rk = n.equals(k) ? 0 : n.startsWith(k) ? 1 : n.contains(k) ? 2 : 9;
                if (rk < rank) {
                    rank = rk;
                    best = r.activityInfo.packageName;
                }
            }
            if (best == null) return false;
            Intent li = pm.getLaunchIntentForPackage(best);
            if (li == null) return false;
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(li);
            return true;
        }

        // Trả về "57|1": phần trăm pin và có đang sạc không (1 = đang sạc)
        @JavascriptInterface
        public String battery() {
            Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null) return "";
            int lv = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int sc = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int st = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            boolean ch = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            return (lv * 100 / sc) + "|" + (ch ? "1" : "0");
        }

        // Vùng viewport của browser (đơn vị CSS px) và có đang hiện không
        @JavascriptInterface
        public void browserLayout(double l, double t, double w, double h, boolean vis) {
            runOnUiThread(() -> {
                FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(Math.round((float) w * density), Math.round((float) h * density));
                p.leftMargin = Math.round((float) l * density);
                p.topMargin = Math.round((float) t * density);
                box.setLayoutParams(p);
                box.setVisibility(vis ? View.VISIBLE : View.GONE);
            });
        }

        @JavascriptInterface
        public void tabOpen(int id, String url) {
            runOnUiThread(() -> {
                WebView w = newTab(id);
                w.setVisibility(View.GONE);
                tabs.put(id, w);
                box.addView(w, new FrameLayout.LayoutParams(-1, -1));
                w.loadUrl(url == null || url.isEmpty() ? "about:blank" : url);
            });
        }

        @JavascriptInterface
        public void tabSelect(int id) {
            runOnUiThread(() -> {
                cur = id;
                for (Map.Entry<Integer, WebView> e : tabs.entrySet()) {
                    e.getValue().setVisibility(e.getKey() == id ? View.VISIBLE : View.GONE);
                }
                WebView w = tabs.get(id);
                if (w != null) push(id, w);
            });
        }

        @JavascriptInterface
        public void tabClose(int id) {
            runOnUiThread(() -> {
                WebView w = tabs.remove(id);
                if (w != null) {
                    box.removeView(w);
                    w.destroy();
                }
            });
        }

        @JavascriptInterface
        public void tabGo(int id, String url) {
            runOnUiThread(() -> {
                WebView w = tabs.get(id);
                if (w != null) w.loadUrl(url);
            });
        }

        @JavascriptInterface
        public void tabNav(int id, String act) {
            runOnUiThread(() -> {
                WebView w = tabs.get(id);
                if (w == null) return;
                if (act.equals("back") && w.canGoBack()) w.goBack();
                else if (act.equals("forward") && w.canGoForward()) w.goForward();
                else if (act.equals("reload")) w.reload();
            });
        }
    }
                }
