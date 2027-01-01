package com.cikuya.toolbox;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Updates the fixed 128-char UTF-16LE package name inside RES_TABLE_PACKAGE
 * chunks of resources.arsc without altering chunk offsets or resource IDs.
 */
final class ArscPatcher {
    private static final int RES_TABLE_TYPE = 0x0002;
    private static final int RES_TABLE_PACKAGE_TYPE = 0x0200;
    private static final int PACKAGE_NAME_OFFSET = 12;
    private static final int PACKAGE_NAME_BYTES = 256; // char16_t name[128]

    private ArscPatcher() {
    }

    static byte[] patchPackageName(byte[] arsc, String oldPkg, String newPkg) {
        if (arsc == null || arsc.length < 12 || oldPkg == null || newPkg == null) {
            return arsc;
        }
        if (newPkg.length() >= 128) {
            return arsc;
        }
        byte[] out = Arrays.copyOf(arsc, arsc.length);
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        int rootType = buf.getShort(0) & 0xFFFF;
        int rootHeader = buf.getShort(2) & 0xFFFF;
        int rootSize = buf.getInt(4);
        if (rootType != RES_TABLE_TYPE || rootHeader < 12 || rootSize < rootHeader || rootSize > out.length) {
            return out;
        }

        int pos = rootHeader;
        while (pos >= 0 && rootSize - pos >= 8) {
            int type = buf.getShort(pos) & 0xFFFF;
            int headerSize = buf.getShort(pos + 2) & 0xFFFF;
            int chunkSize = buf.getInt(pos + 4);
            if (chunkSize < 8 || headerSize < 8 || chunkSize < headerSize || chunkSize > rootSize - pos) {
                break;
            }
            if (type == RES_TABLE_PACKAGE_TYPE
                    && headerSize >= PACKAGE_NAME_OFFSET + PACKAGE_NAME_BYTES
                    && chunkSize >= PACKAGE_NAME_OFFSET + PACKAGE_NAME_BYTES) {
                String cur = readUtf16Z(out, pos + PACKAGE_NAME_OFFSET, PACKAGE_NAME_BYTES);
                if (oldPkg.equals(cur)) {
                    Arrays.fill(out, pos + PACKAGE_NAME_OFFSET, pos + PACKAGE_NAME_OFFSET + PACKAGE_NAME_BYTES, (byte) 0);
                    byte[] nb = newPkg.getBytes(StandardCharsets.UTF_16LE);
                    int copyLen = Math.min(nb.length, PACKAGE_NAME_BYTES - 2);
                    System.arraycopy(nb, 0, out, pos + PACKAGE_NAME_OFFSET, copyLen);
                }
            }
            pos += chunkSize;
        }
        return out;
    }

    private static String readUtf16Z(byte[] data, int off, int maxBytes) {
        int end = off;
        while (end + 1 < off + maxBytes) {
            if (data[end] == 0 && data[end + 1] == 0) break;
            end += 2;
        }
        return new String(data, off, end - off, StandardCharsets.UTF_16LE);
    }
}
