package com.tvshortcuts.launcher;

import java.nio.charset.Charset;

/** Pure Java helpers that rewrite the placeholder strings inside the stub template APK. */
public class StubPatcher {
    public static final String ID_PH = "com.tvshortcuts.s.zzzzzzzzzzzzzzzzzzzzzz";
    public static final String LABEL_PH = "TVSLABELPLACEHOLDER_________________________________________";
    public static final String TARGET_PH = "TVSTARGETPLACEHOLDER________________________________________________________________________________";
    private static final Charset U8 = Charset.forName("UTF-8");
    private static final Charset U16 = Charset.forName("UTF-16LE");

    private static int u8(byte[] d, int p) { return d[p] & 0xff; }
    private static int u16(byte[] d, int p) { return (d[p] & 0xff) | ((d[p + 1] & 0xff) << 8); }
    private static int u32(byte[] d, int p) { return u16(d, p) | (u16(d, p + 2) << 16); }

    /** Cut s so it has at most maxChars chars and at most maxBytes UTF-8 bytes. */
    public static String fit(String s, int maxChars, int maxBytes) {
        if (s == null) s = "";
        while (s.length() > maxChars || s.getBytes(U8).length > maxBytes) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** Replace placeholder strings in the string pool of a binary AndroidManifest.xml, in place. */
    public static byte[] patchManifest(byte[] src, String id, String label, String target) throws Exception {
        byte[] d = src.clone();
        String[] keys = new String[] { ID_PH, LABEL_PH, TARGET_PH };
        String[] vals = new String[] { id, fit(label, LABEL_PH.length(), LABEL_PH.length()), target };
        boolean[] done = new boolean[3];
        int pos = 8;
        if (u16(d, pos) != 0x0001) throw new Exception("Template manifest: string pool not found");
        int hdr = u16(d, pos + 2);
        int count = u32(d, pos + 8);
        int flags = u32(d, pos + 16);
        int strStart = u32(d, pos + 20);
        boolean utf8 = (flags & 0x100) != 0;
        for (int i = 0; i < count; i++) {
            int off = u32(d, pos + hdr + i * 4);
            int p = pos + strStart + off;
            if (utf8) {
                int cl = u8(d, p), clb = 1;
                if ((cl & 0x80) != 0) { cl = ((cl & 0x7f) << 8) | u8(d, p + 1); clb = 2; }
                int q = p + clb;
                int bl = u8(d, q), blb = 1;
                if ((bl & 0x80) != 0) { bl = ((bl & 0x7f) << 8) | u8(d, q + 1); blb = 2; }
                int ds = q + blb;
                if (clb != 1 || blb != 1) continue;
                String text = new String(d, ds, bl, U8);
                for (int k = 0; k < 3; k++) {
                    if (!text.equals(keys[k])) continue;
                    String v = fit(vals[k], cl, bl);
                    byte[] nb = v.getBytes(U8);
                    d[p] = (byte) v.length();
                    d[q] = (byte) nb.length;
                    System.arraycopy(nb, 0, d, ds, nb.length);
                    for (int z = ds + nb.length; z <= ds + bl; z++) d[z] = 0;
                    done[k] = true;
                }
            } else {
                int len = u16(d, p);
                int cs = p + 2;
                if ((len & 0x8000) != 0) continue;
                String text = new String(d, cs, len * 2, U16);
                for (int k = 0; k < 3; k++) {
                    if (!text.equals(keys[k])) continue;
                    String v = fit(vals[k], len, Integer.MAX_VALUE);
                    byte[] nb = v.getBytes(U16);
                    d[p] = (byte) (v.length() & 0xff);
                    d[p + 1] = (byte) ((v.length() >> 8) & 0xff);
                    System.arraycopy(nb, 0, d, cs, nb.length);
                    for (int z = cs + nb.length; z < cs + len * 2 + 2; z++) d[z] = 0;
                    done[k] = true;
                }
            }
        }
        for (int k = 0; k < 3; k++) if (!done[k]) throw new Exception("Template manifest: placeholder " + (k + 1) + " not found");
        return d;
    }

    /** Rename the package inside resources.arsc (fixed 256 byte field), in place. */
    public static byte[] patchArsc(byte[] src, String id) throws Exception {
        byte[] d = src.clone();
        int hdr = u16(d, 2);
        int pos = hdr;
        while (pos + 8 <= d.length) {
            int type = u16(d, pos);
            int size = u32(d, pos + 4);
            if (size <= 0) break;
            if (type == 0x0200) {
                for (int i = 0; i < 256; i++) d[pos + 12 + i] = 0;
                byte[] nb = id.getBytes(U16);
                if (nb.length > 254) throw new Exception("Package name too long");
                System.arraycopy(nb, 0, d, pos + 12, nb.length);
                return d;
            }
            pos += size;
        }
        throw new Exception("Template resources: package chunk not found");
    }
}
