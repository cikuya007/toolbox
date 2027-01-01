package com.cikuya.toolbox;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minimal pure-Java Android Binary XML (AXML) patcher implementing MT Manager's
 * fast cloning method: updates manifest package, provider authorities, app
 * permissions, prefixes third-party uses-permission entries, and optionally
 * overrides application android:label without touching class names or DEX files.
 */
final class AxmlPatcher {
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;

    private static final int FLAG_UTF8 = 1 << 8;
    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;

    private static final int ATTR_RES_NAME = 0x01010003;
    private static final int ATTR_RES_LABEL = 0x01010001;
    private static final int ATTR_RES_AUTHORITIES = 0x01010018;
    private static final int ATTR_RES_SCREEN_ORIENTATION = 0x0101001E;
    private static final int SCREEN_ORIENTATION_SENSOR_LANDSCAPE = 6;

    private AxmlPatcher() {
    }

    static byte[] patchManifest(byte[] axml, String oldPkg, String newPkg, String newLabel) throws Exception {
        return patchManifest(axml, oldPkg, newPkg, newLabel, false);
    }

    static byte[] patchManifest(byte[] axml, String oldPkg, String newPkg, String newLabel,
                                boolean forceLandscape) throws Exception {
        if (axml == null || axml.length < 8) {
            throw new IllegalArgumentException("Invalid AXML data");
        }
        ByteBuffer in = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        int fileType = in.getShort(0) & 0xFFFF;
        int fileHeaderSize = in.getShort(2) & 0xFFFF;
        if (fileType != RES_XML_TYPE) {
            throw new IllegalArgumentException("Not a binary XML file");
        }

        int pos = fileHeaderSize;
        if (pos + 8 > axml.length) {
            throw new IllegalArgumentException("Truncated AXML");
        }

        // First chunk must be RES_STRING_POOL_TYPE
        int spType = in.getShort(pos) & 0xFFFF;
        int spHeaderSize = in.getShort(pos + 2) & 0xFFFF;
        int spChunkSize = in.getInt(pos + 4);
        if (spType != RES_STRING_POOL_TYPE
                || spHeaderSize < 28
                || spChunkSize < spHeaderSize
                || spChunkSize > axml.length - pos) {
            throw new IllegalArgumentException("Missing AXML string pool");
        }

        int stringCount = in.getInt(pos + 8);
        int styleCount = in.getInt(pos + 12);
        int flags = in.getInt(pos + 16);
        int stringsStart = in.getInt(pos + 20);
        int stylesStart = in.getInt(pos + 24);
        if (stringCount < 0 || styleCount < 0 || stringCount > 100_000 || styleCount > 100_000) {
            throw new IllegalArgumentException("Invalid AXML string pool counts");
        }
        int spEnd = pos + spChunkSize;
        int offsetsBase = pos + spHeaderSize;
        long totalOffsetsBytes = ((long) stringCount + styleCount) * 4L;
        if (totalOffsetsBytes > spEnd - offsetsBase) {
            throw new IllegalArgumentException("Truncated AXML offset table");
        }
        if (stringsStart < 0 || stringsStart > spChunkSize) {
            throw new IllegalArgumentException("Invalid AXML stringsStart");
        }
        boolean isUtf8 = (flags & FLAG_UTF8) != 0;

        List<String> strings = new ArrayList<>(stringCount);
        int stringsBase = pos + stringsStart;
        for (int i = 0; i < stringCount; i++) {
            int off = in.getInt(offsetsBase + i * 4);
            if (off < 0 || off > spEnd - stringsBase) {
                strings.add("");
            } else {
                strings.add(readPoolString(axml, stringsBase + off, spEnd, isUtf8));
            }
        }

        // Preserve any raw styles block verbatim if present
        byte[] rawStyles = new byte[0];
        if (styleCount > 0 && stylesStart > 0 && stylesStart < spChunkSize) {
            rawStyles = Arrays.copyOfRange(axml, pos + stylesStart, spEnd);
        }
        int[] styleOffsets = new int[styleCount];
        for (int i = 0; i < styleCount; i++) {
            styleOffsets[i] = in.getInt(offsetsBase + (stringCount + i) * 4);
        }

        // Copy body chunks after string pool so we can patch attributes cleanly
        int bodyStart = spEnd;
        byte[] body = Arrays.copyOfRange(axml, bodyStart, axml.length);
        ByteBuffer bodyBuf = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN);

        // Read optional resource map immediately following string pool
        int[] resMap = new int[0];
        int bPos = 0;
        while (bPos >= 0 && body.length - bPos >= 8) {
            int cType = bodyBuf.getShort(bPos) & 0xFFFF;
            int cHeader = bodyBuf.getShort(bPos + 2) & 0xFFFF;
            int cSize = bodyBuf.getInt(bPos + 4);
            if (cSize < 8 || cHeader < 8 || cSize < cHeader || cSize > body.length - bPos) {
                break;
            }
            if (cType == RES_XML_RESOURCE_MAP_TYPE) {
                int count = (cSize - cHeader) / 4;
                resMap = new int[count];
                for (int i = 0; i < count; i++) {
                    resMap[i] = bodyBuf.getInt(bPos + cHeader + i * 4);
                }
            } else if (cType == RES_XML_START_ELEMENT_TYPE && cSize >= 36) {
                int nameIdx = bodyBuf.getInt(bPos + 20);
                String tag = getString(strings, nameIdx);
                int attrStart = bodyBuf.getShort(bPos + 24) & 0xFFFF;
                int attrSize = bodyBuf.getShort(bPos + 26) & 0xFFFF;
                int attrCount = bodyBuf.getShort(bPos + 28) & 0xFFFF;
                if (attrSize < 20 || attrStart > cSize - 16) {
                    bPos += cSize;
                    continue;
                }
                int attrsPos = bPos + 16 + attrStart;

                for (int i = 0; i < attrCount; i++) {
                    long aOffL = (long) attrsPos + (long) i * attrSize;
                    if (aOffL < 0 || aOffL + 20 > bPos + cSize) break;
                    int aOff = (int) aOffL;
                    int attrNameIdx = bodyBuf.getInt(aOff + 4);
                    int attrRawIdx = bodyBuf.getInt(aOff + 8);
                    int attrDataType = bodyBuf.get(aOff + 15) & 0xFF;
                    int attrData = bodyBuf.getInt(aOff + 16);

                    String attrName = getString(strings, attrNameIdx);
                    int attrResId = (attrNameIdx >= 0 && attrNameIdx < resMap.length) ? resMap[attrNameIdx] : 0;

                    if ("manifest".equals(tag) && "package".equals(attrName)) {
                        int newIdx = addString(strings, newPkg);
                        bodyBuf.putInt(aOff + 8, newIdx);
                        bodyBuf.put(aOff + 15, (byte) TYPE_STRING);
                        bodyBuf.putInt(aOff + 16, newIdx);
                    } else if ("provider".equals(tag)
                            && (attrResId == ATTR_RES_AUTHORITIES || "authorities".equals(attrName))
                            && attrDataType == TYPE_STRING) {
                        String cur = getString(strings, attrRawIdx >= 0 ? attrRawIdx : attrData);
                        if (cur != null) {
                            String updated = rewriteAuthorities(cur, oldPkg, newPkg);
                            if (!updated.equals(cur)) {
                                int newIdx = addString(strings, updated);
                                bodyBuf.putInt(aOff + 8, newIdx);
                                bodyBuf.putInt(aOff + 16, newIdx);
                            }
                        }
                    } else if ("permission".equals(tag)
                            && (attrResId == ATTR_RES_NAME || "name".equals(attrName))
                            && attrDataType == TYPE_STRING) {
                        String cur = getString(strings, attrRawIdx >= 0 ? attrRawIdx : attrData);
                        if (cur != null && (cur.equals(oldPkg) || cur.startsWith(oldPkg + "."))) {
                            String updated = newPkg + cur.substring(oldPkg.length());
                            int newIdx = addString(strings, updated);
                            bodyBuf.putInt(aOff + 8, newIdx);
                            bodyBuf.putInt(aOff + 16, newIdx);
                        }
                    } else if (("uses-permission".equals(tag) || "uses-permission-sdk-23".equals(tag))
                            && (attrResId == ATTR_RES_NAME || "name".equals(attrName))
                            && attrDataType == TYPE_STRING) {
                        String cur = getString(strings, attrRawIdx >= 0 ? attrRawIdx : attrData);
                        if (cur != null) {
                            String updated = rewriteUsesPermission(cur, oldPkg, newPkg);
                            if (!updated.equals(cur)) {
                                int newIdx = addString(strings, updated);
                                bodyBuf.putInt(aOff + 8, newIdx);
                                bodyBuf.putInt(aOff + 16, newIdx);
                            }
                        }
                    } else if ("application".equals(tag)
                            && newLabel != null && !newLabel.isEmpty()
                            && (attrResId == ATTR_RES_LABEL || "label".equals(attrName))) {
                        int newIdx = addString(strings, newLabel);
                        bodyBuf.putInt(aOff + 8, newIdx);
                        bodyBuf.put(aOff + 15, (byte) TYPE_STRING);
                        bodyBuf.putInt(aOff + 16, newIdx);
                    } else if (forceLandscape
                            && ("activity".equals(tag) || "activity-alias".equals(tag))
                            && (attrResId == ATTR_RES_SCREEN_ORIENTATION || "screenOrientation".equals(attrName))) {
                        bodyBuf.putInt(aOff + 8, -1);
                        bodyBuf.put(aOff + 15, (byte) TYPE_INT_DEC);
                        bodyBuf.putInt(aOff + 16, SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    }
                }
            }
            bPos += cSize;
        }

        byte[] newStringPool = buildStringPool(strings, styleOffsets, rawStyles, flags);
        int totalSize = fileHeaderSize + newStringPool.length + body.length;

        ByteBuffer out = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        out.put(axml, 0, fileHeaderSize);
        out.putInt(4, totalSize);
        out.put(newStringPool);
        out.put(body);
        return out.array();
    }

    private static String rewriteAuthorities(String authorities, String oldPkg, String newPkg) {
        String[] parts = authorities.split(";");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(';');
            String p = parts[i];
            if (p.equals(oldPkg) || p.startsWith(oldPkg + ".")) {
                sb.append(newPkg).append(p.substring(oldPkg.length()));
            } else if (!p.isEmpty() && !p.startsWith(newPkg + "_") && !p.startsWith(newPkg + ".")) {
                sb.append(newPkg).append('.').append(p);
            } else {
                sb.append(p);
            }
        }
        return sb.toString();
    }

    private static String rewriteUsesPermission(String perm, String oldPkg, String newPkg) {
        if (perm.equals(oldPkg) || perm.startsWith(oldPkg + ".")) {
            return newPkg + perm.substring(oldPkg.length());
        }
        // Leave standard Android/system permissions untouched; prefix third-party signature perms
        // (matching MT Manager's new cloning method) to avoid INSTALL_FAILED_DUPLICATE_PERMISSION.
        if (perm.startsWith("android.")
                || perm.startsWith("com.android.vending.BILLING")
                || perm.startsWith(newPkg + "_")) {
            return perm;
        }
        if (perm.contains("gms.permission.AD_ID")
                || perm.contains("c2dm.permission.RECEIVE")
                || perm.contains("finsky.permission.BIND_GET_INSTALL_REFERRER_SERVICE")
                || perm.contains("mapsagent.permission.READ_APP_INFO")) {
            return newPkg + "_" + perm;
        }
        return perm;
    }

    private static String getString(List<String> strings, int idx) {
        if (idx < 0 || idx >= strings.size()) return null;
        return strings.get(idx);
    }

    private static int addString(List<String> strings, String value) {
        int existing = strings.indexOf(value);
        if (existing >= 0) return existing;
        strings.add(value);
        return strings.size() - 1;
    }

    private static String readPoolString(byte[] data, int off, int limit, boolean isUtf8) {
        int maxEnd = Math.min(data.length, limit);
        if (off < 0 || off >= maxEnd) return "";
        if (isUtf8) {
            int p = off;
            if (p >= maxEnd) return "";
            int u16Len = data[p++] & 0xFF;
            if ((u16Len & 0x80) != 0) p++;
            if (p >= maxEnd) return "";
            int byteLen = data[p++] & 0xFF;
            if ((byteLen & 0x80) != 0) {
                if (p >= maxEnd) return "";
                byteLen = ((byteLen & 0x7F) << 8) | (data[p++] & 0xFF);
            }
            if (byteLen < 0 || byteLen > maxEnd - p) byteLen = Math.max(0, maxEnd - p);
            return new String(data, p, byteLen, StandardCharsets.UTF_8);
        } else {
            int p = off;
            if (maxEnd - p < 2) return "";
            int u16Len = ((data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8));
            p += 2;
            if ((u16Len & 0x8000) != 0) {
                if (maxEnd - p < 2) return "";
                int lo = ((data[p] & 0xFF) | ((data[p + 1] & 0xFF) << 8));
                u16Len = ((u16Len & 0x7FFF) << 16) | lo;
                p += 2;
            }
            int availChars = Math.max(0, (maxEnd - p) / 2);
            int safeChars = (u16Len < 0) ? 0 : Math.min(u16Len, availChars);
            return new String(data, p, safeChars * 2, StandardCharsets.UTF_16LE);
        }
    }

    private static byte[] buildStringPool(List<String> strings, int[] styleOffsets,
                                          byte[] rawStyles, int flags) throws Exception {
        boolean isUtf8 = (flags & FLAG_UTF8) != 0;
        int stringCount = strings.size();
        int styleCount = styleOffsets.length;
        int headerSize = 28;

        int[] offsets = new int[stringCount];
        ByteArrayOutputStream strData = new ByteArrayOutputStream();
        for (int i = 0; i < stringCount; i++) {
            offsets[i] = strData.size();
            String s = strings.get(i) != null ? strings.get(i) : "";
            if (isUtf8) {
                writeLen8(strData, s.length());
                byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
                writeLen8(strData, utf8.length);
                strData.write(utf8);
                strData.write(0);
            } else {
                writeLen16(strData, s.length());
                byte[] utf16 = s.getBytes(StandardCharsets.UTF_16LE);
                strData.write(utf16);
                strData.write(0);
                strData.write(0);
            }
        }
        // Pad string data to 4-byte boundary
        while ((strData.size() & 3) != 0) {
            strData.write(0);
        }
        byte[] strBytes = strData.toByteArray();

        int stringsStart = headerSize + (stringCount + styleCount) * 4;
        int stylesStart = styleCount > 0 ? stringsStart + strBytes.length : 0;
        int chunkSize = stringsStart + strBytes.length + rawStyles.length;
        int paddedChunkSize = (chunkSize + 3) & ~3;

        ByteBuffer out = ByteBuffer.allocate(paddedChunkSize).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort((short) RES_STRING_POOL_TYPE);
        out.putShort((short) headerSize);
        out.putInt(paddedChunkSize);
        out.putInt(stringCount);
        out.putInt(styleCount);
        out.putInt(flags);
        out.putInt(stringsStart);
        out.putInt(stylesStart);
        for (int off : offsets) {
            out.putInt(off);
        }
        for (int sOff : styleOffsets) {
            out.putInt(sOff);
        }
        out.put(strBytes);
        if (rawStyles.length > 0) {
            out.put(rawStyles);
        }
        return out.array();
    }

    private static void writeLen8(ByteArrayOutputStream out, int len) {
        if (len >= 0x80) {
            out.write(((len >> 8) & 0x7F) | 0x80);
            out.write(len & 0xFF);
        } else {
            out.write(len);
        }
    }

    private static void writeLen16(ByteArrayOutputStream out, int len) {
        if (len >= 0x8000) {
            int hi = ((len >> 16) & 0x7FFF) | 0x8000;
            out.write(hi & 0xFF);
            out.write((hi >> 8) & 0xFF);
            out.write(len & 0xFF);
            out.write((len >> 8) & 0xFF);
        } else {
            out.write(len & 0xFF);
            out.write((len >> 8) & 0xFF);
        }
    }
}
