package com.tvshortcuts.launcher;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Base64;

import androidx.core.content.FileProvider;

import com.android.apksig.ApkSigner;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

@CapacitorPlugin(name = "AppLauncher")
public class AppLauncherPlugin extends Plugin {

    private static final String STUB_PREFIX = "com.tvshortcuts.s.";

    @PluginMethod
    public void list(final PluginCall call) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    PackageManager pm = getContext().getPackageManager();
                    String self = getContext().getPackageName();
                    Map<String, JSObject> map = new LinkedHashMap<String, JSObject>();
                    addAll(pm, Intent.CATEGORY_LEANBACK_LAUNCHER, true, map, self);
                    addAll(pm, Intent.CATEGORY_LAUNCHER, false, map, self);
                    List<JSObject> items = new ArrayList<JSObject>(map.values());
                    Collections.sort(items, new Comparator<JSObject>() {
                        @Override
                        public int compare(JSObject a, JSObject b) {
                            return a.optString("name").toLowerCase().compareTo(b.optString("name").toLowerCase());
                        }
                    });
                    JSArray arr = new JSArray();
                    for (JSObject o : items) arr.put(o);
                    JSObject res = new JSObject();
                    res.put("apps", arr);
                    call.resolve(res);
                } catch (Exception e) {
                    call.reject(msg(e));
                }
            }
        }).start();
    }

    @PluginMethod
    public void launch(PluginCall call) {
        String pkg = call.getString("package");
        if (pkg == null || pkg.isEmpty()) {
            call.reject("No package given");
            return;
        }
        try {
            PackageManager pm = getContext().getPackageManager();
            Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = pm.getLaunchIntentForPackage(pkg);
            if (i == null) {
                call.reject("App is not installed or has no launcher");
                return;
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject(msg(e));
        }
    }

    /* ---------- recorded actions ---------- */

    @PluginMethod
    public void macroStatus(PluginCall call) {
        try {
            JSObject res = new JSObject();
            res.put("on", MacroService.instance != null);
            res.put("sdk", Build.VERSION.SDK_INT);
            res.put("items", new JSArray(MacroService.load(getContext()).toString()));
            call.resolve(res);
        } catch (Exception e) {
            call.reject(msg(e));
        }
    }

    @PluginMethod
    public void macroSettings(PluginCall call) {
        try {
            Intent s = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(s);
            call.resolve();
        } catch (Exception e) {
            call.reject("Open TV Settings, then Accessibility");
        }
    }

    @PluginMethod
    public void macroRecord(PluginCall call) {
        MacroService s = MacroService.instance;
        String pkg = call.getString("package");
        if (s == null) {
            call.reject("Turn on TV Shortcuts in Accessibility first");
            return;
        }
        if (pkg == null || pkg.isEmpty()) {
            call.reject("No package given");
            return;
        }
        s.record(pkg, call.getString("name", "My action"), call.getString("mode", "tap"));
        call.resolve();
    }

    @PluginMethod
    public void macroRun(PluginCall call) {
        MacroService s = MacroService.instance;
        JSONObject m = MacroService.find(getContext(), call.getString("id", ""));
        if (s == null) {
            call.reject("Turn on TV Shortcuts in Accessibility first");
            return;
        }
        if (m == null) {
            call.reject("Action not found");
            return;
        }
        s.run(m);
        call.resolve();
    }

    /** Change "auto" for one action, or delete it when "remove" is true. */
    @PluginMethod
    public void macroUpdate(PluginCall call) {
        try {
            String id = call.getString("id", "");
            boolean remove = Boolean.TRUE.equals(call.getBoolean("remove", false));
            boolean auto = Boolean.TRUE.equals(call.getBoolean("auto", false));
            JSONArray in = MacroService.load(getContext());
            String pkg = "";
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.getJSONObject(i);
                if (o.optString("id").equals(id)) pkg = o.optString("pkg");
            }
            JSONArray out = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.getJSONObject(i);
                if (o.optString("id").equals(id)) {
                    if (remove) continue;
                    o.put("auto", auto);
                } else if (auto && o.optString("pkg").equals(pkg)) {
                    o.put("auto", false);
                }
                out.put(o);
            }
            MacroService.save(getContext(), out);
            call.resolve();
        } catch (Exception e) {
            call.reject(msg(e));
        }
    }

    /** Build a small shortcut app for the given app, sign it and open the installer. */
    @PluginMethod
    public void makeStub(final PluginCall call) {
        final String target = call.getString("package");
        final String name = call.getString("name");
        Boolean f = call.getBoolean("force");
        final boolean force = f != null && f.booleanValue();
        if (target == null || target.isEmpty()) {
            call.reject("No package given");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Context ctx = getContext();
                    PackageManager pm = ctx.getPackageManager();
                    String id = stubId(target);
                    JSObject res = new JSObject();
                    res.put("stubPackage", id);
                    if (!force) {
                        boolean there = true;
                        try {
                            pm.getPackageInfo(id, 0);
                        } catch (PackageManager.NameNotFoundException nf) {
                            there = false;
                        }
                        if (there) {
                            res.put("status", "exists");
                            call.resolve(res);
                            return;
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 26 && !pm.canRequestPackageInstalls()) {
                        Intent s = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName()));
                        s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(s);
                        call.reject("Allow installs for TV Shortcuts in the screen that opened, press Back, then press this button again.");
                        return;
                    }
                    String label = (name == null || name.trim().isEmpty()) ? target : name.trim();
                    byte[] png = bannerPng(pm, target, label);
                    byte[] tpl = readAsset("stub-template.apk");
                    byte[] key = readAsset("stub.key");
                    byte[] crt = readAsset("stub.crt");
                    File dir = new File(ctx.getCacheDir(), "stubs");
                    dir.mkdirs();
                    File unsigned = new File(dir, id + "-u.apk");
                    File signed = new File(dir, id + ".apk");
                    buildApk(tpl, unsigned, id, label, target, png);
                    sign(unsigned, signed, key, crt);
                    unsigned.delete();
                    Uri uri = FileProvider.getUriForFile(ctx, ctx.getPackageName() + ".fileprovider", signed);
                    Intent in = new Intent(Intent.ACTION_VIEW);
                    in.setDataAndType(uri, "application/vnd.android.package-archive");
                    in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    ctx.startActivity(in);
                    res.put("status", "started");
                    call.resolve(res);
                } catch (Throwable e) {
                    call.reject(msg(e));
                }
            }
        }).start();
    }

    private void addAll(PackageManager pm, String category, boolean tv, Map<String, JSObject> map, String self) {
        Intent q = new Intent(Intent.ACTION_MAIN, null);
        q.addCategory(category);
        List<ResolveInfo> found = pm.queryIntentActivities(q, 0);
        for (ResolveInfo ri : found) {
            String pkg = ri.activityInfo.packageName;
            if (pkg.equals(self) || pkg.startsWith(STUB_PREFIX) || map.containsKey(pkg)) continue;
            JSObject o = new JSObject();
            o.put("pkg", pkg);
            o.put("name", String.valueOf(ri.loadLabel(pm)));
            o.put("tv", tv);
            o.put("icon", iconB64(ri.loadIcon(pm)));
            map.put(pkg, o);
        }
    }

    private String iconB64(Drawable d) {
        try {
            int s = 112;
            Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            d.setBounds(0, 0, s, s);
            d.draw(c);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, bo);
            b.recycle();
            return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String msg(Throwable e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    /** Same id the GitHub stub builder makes: prefix + "a" + first 16 hex of md5(target). */
    private static String stubId(String target) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] h = md.digest(target.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder(STUB_PREFIX).append('a');
        for (int i = 0; i < 8; i++) sb.append(String.format("%02x", h[i] & 0xff));
        return sb.toString();
    }

    private byte[] readAsset(String name) throws Exception {
        InputStream in = getContext().getAssets().open(name);
        try {
            return readAll(in);
        } finally {
            in.close();
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    private byte[] bannerPng(PackageManager pm, String target, String label) {
        int w = 640, h = 360;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Drawable d = null;
        try {
            d = pm.getApplicationIcon(target);
        } catch (Throwable t) {
            d = null;
        }
        if (d != null) {
            int left = 0xFF0A0F1E, right = 0xFF22346B;
            Bitmap ic = Bitmap.createBitmap(h, h, Bitmap.Config.ARGB_8888);
            Canvas ci = new Canvas(ic);
            d.setBounds(0, 0, h, h);
            d.draw(ci);
            int pl = ic.getPixel(4, h / 2);
            int pr = ic.getPixel(h - 5, h / 2);
            if (Color.alpha(pl) == 255) left = pl;
            if (Color.alpha(pr) == 255) right = pr;
            Paint bg = new Paint();
            bg.setShader(new LinearGradient(0, 0, w, 0, left, right, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bg);
            c.drawBitmap(ic, (w - h) / 2f, 0, null);
            ic.recycle();
        } else {
            Paint bg = new Paint();
            bg.setShader(new LinearGradient(0, 0, w, h, 0xFF0A0F1E, 0xFF22346B, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bg);
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(Color.WHITE);
            tp.setTextSize(48f);
            tp.setTypeface(Typeface.DEFAULT_BOLD);
            StaticLayout sl = new StaticLayout(label, tp, w - 80, Layout.Alignment.ALIGN_NORMAL, 1f, 0f, false);
            c.save();
            c.translate(40, (h - sl.getHeight()) / 2f);
            sl.draw(c);
            c.restore();
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.PNG, 100, bo);
        b.recycle();
        return bo.toByteArray();
    }

    private void buildApk(byte[] tpl, File out, String id, String label, String target, byte[] png) throws Exception {
        ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(tpl));
        ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(out));
        try {
            ZipEntry e;
            boolean banner = false;
            while ((e = zin.getNextEntry()) != null) {
                String n = e.getName();
                if (e.isDirectory() || n.startsWith("META-INF/")) {
                    zin.closeEntry();
                    continue;
                }
                byte[] data = readAll(zin);
                if (n.equals("AndroidManifest.xml")) {
                    data = StubPatcher.patchManifest(data, id, label, target);
                } else if (n.equals("resources.arsc")) {
                    data = StubPatcher.patchArsc(data, id);
                } else if (n.matches("res/drawable[^/]*/banner\\.png")) {
                    data = png;
                    banner = true;
                }
                zout.putNextEntry(new ZipEntry(n));
                zout.write(data);
                zout.closeEntry();
            }
            if (!banner) throw new Exception("Template has no banner image");
        } finally {
            zin.close();
            zout.close();
        }
    }

    private void sign(File in, File out, byte[] key, byte[] crt) throws Exception {
        PrivateKey pk = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key));
        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(crt));
        ApkSigner.SignerConfig sc = new ApkSigner.SignerConfig.Builder("stub", pk, Collections.singletonList(cert)).build();
        if (out.exists()) out.delete();
        new ApkSigner.Builder(Collections.singletonList(sc))
                .setInputApk(in)
                .setOutputApk(out)
                .setMinSdkVersion(21)
                .setV1SigningEnabled(true)
                .setV2SigningEnabled(true)
                .build()
                .sign();
    }
}
