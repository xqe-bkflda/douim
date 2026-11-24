package com.douyin.im;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** 手写 protobuf 编解码（不依赖 protoc / protobuf-java） */
public final class Pb {

    public static final int WT_VARINT = 0, WT_64 = 1, WT_LEN = 2, WT_32 = 5;

    // ---------------- Writer ----------------
    public static final class W {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream(256);

        public W raw(byte[] b) { o.write(b, 0, b.length); return this; }

        public W varint(long v) {
            while ((v & ~0x7FL) != 0) {
                o.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            o.write((int) v);
            return this;
        }

        public W tag(int field, int wt) { return varint(((long) field << 3) | wt); }

        public W vint(int field, long v) { if (v == 0) return this; tag(field, WT_VARINT); return varint(v); }

        public W vintForce(int field, long v) { tag(field, WT_VARINT); return varint(v); }

        public W str(int field, String s) {
            if (s == null || s.isEmpty()) return this;
            byte[] b = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            tag(field, WT_LEN); varint(b.length); return raw(b);
        }

        public W bytes(int field, byte[] b) {
            if (b == null) return this;
            tag(field, WT_LEN); varint(b.length); return raw(b);
        }

        public W sub(int field, W inner) { return bytes(field, inner.toByteArray()); }

        /** map<string,string> entry */
        public W mapStr(int field, String k, String v) {
            W e = new W();
            e.str(1, k);
            e.str(2, v);
            return sub(field, e);
        }

        public byte[] toByteArray() { return o.toByteArray(); }
    }

    // ---------------- Reader ----------------
    public static final class F {
        public int field;
        public int wireType;
        public long v;        // varint
        public byte[] b;      // length-delimited

        public String s() { return b == null ? "" : new String(b, java.nio.charset.StandardCharsets.UTF_8); }
        public long i() { return v; }

        public List<F> msg() { return parse(b); }

        public String asMapKey() {
            List<F> fs = msg();
            for (F f : fs) if (f.field == 1) return f.s();
            return "";
        }

        public String asMapValue() {
            List<F> fs = msg();
            for (F f : fs) if (f.field == 2) return f.s();
            return "";
        }
    }

    public static List<F> parse(byte[] d) {
        List<F> out = new ArrayList<>();
        if (d == null) return out;
        int p = 0, n = d.length;
        while (p < n) {
            long tv = 0; int shift = 0;
            while (p < n) {
                int b = d[p++] & 0xFF;
                tv |= ((long) (b & 0x7F)) << shift;
                shift += 7;
                if (shift > 63) break;
                if ((b & 0x80) == 0) break;
            }
            F f = new F();
            f.field = (int) (tv >>> 3);
            f.wireType = (int) (tv & 7);
            if (f.wireType == WT_VARINT) {
                long v = 0; int s2 = 0;
                while (p < n) {
                    int b = d[p++] & 0xFF;
                    v |= ((long) (b & 0x7F)) << s2;
                    s2 += 7;
                    if (s2 > 63) break;
                    if ((b & 0x80) == 0) break;
                }
                f.v = v;
            } else if (f.wireType == WT_LEN) {
                long len = 0; int s3 = 0;
                while (p < n) {
                    int b = d[p++] & 0xFF;
                    len |= ((long) (b & 0x7F)) << s3;
                    s3 += 7;
                    if (s3 > 63) break;
                    if ((b & 0x80) == 0) break;
                }
                int L = (int) Math.min(len, n - p);
                if (L < 0) L = 0;
                byte[] buf = new byte[L];
                System.arraycopy(d, p, buf, 0, L);
                p += L;
                f.b = buf;
            } else if (f.wireType == WT_64) {
                p += 8;
            } else if (f.wireType == WT_32) {
                p += 4;
            } else {
                break; // 未知 wiretype，停止
            }
            out.add(f);
        }
        return out;
    }

    public static F first(List<F> fs, int field) {
        for (F f : fs) if (f.field == field) return f;
        return null;
    }

    public static String str(List<F> fs, int field) {
        F f = first(fs, field);
        return f == null ? "" : f.s();
    }

    public static long num(List<F> fs, int field) {
        F f = first(fs, field);
        return f == null ? 0 : f.v;
    }

    public static List<F> all(List<F> fs, int field) {
        List<F> out = new ArrayList<>();
        for (F f : fs) if (f.field == field) out.add(f);
        return out;
    }
}
