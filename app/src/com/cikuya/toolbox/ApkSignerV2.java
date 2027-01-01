package com.cikuya.toolbox;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Pure-Java per-device RSA-2048 X.509 v3 certificate generator and
 * APK Signature Scheme v2 (0x7109871a) signer. Zero external dependencies.
 */
final class ApkSignerV2 {
    private static final String KEY_FILE = "cloner_rsa2048.pk8";
    private static final String CERT_FILE = "cloner_cert.der";

    private static final long APK_SIG_BLOCK_MAGIC_LO = 0x20676953204b5041L; // "APK Sig "
    private static final long APK_SIG_BLOCK_MAGIC_HI = 0x3234206b636f6c42L; // "Block 42"
    private static final int APK_SIG_SCHEME_V2_ID = 0x7109871a;
    private static final int SIG_ALG_RSA_PKCS1_V1_5_SHA256 = 0x0103;
    private static final int CHUNK_SIZE = 1024 * 1024; // 1 MiB
    private static final int EOCD_SIGNATURE = 0x06054b50;

    static final class SigningIdentity {
        final PrivateKey privateKey;
        final byte[] certDer;

        SigningIdentity(PrivateKey privateKey, byte[] certDer) {
            this.privateKey = privateKey;
            this.certDer = certDer;
        }
    }

    private ApkSignerV2() {
    }

    static SigningIdentity loadOrCreateIdentity(Context context) throws Exception {
        File keyFile = new File(context.getFilesDir(), KEY_FILE);
        File certFile = new File(context.getFilesDir(), CERT_FILE);
        if (keyFile.exists() && certFile.exists()) {
            try {
                byte[] pkcs8 = readAllBytes(keyFile);
                byte[] cert = readAllBytes(certFile);
                PrivateKey key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
                if (cert.length > 0) {
                    return new SigningIdentity(key, cert);
                }
            } catch (Throwable ignored) {
                // Regenerate cleanly if corrupted
            }
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048, new SecureRandom());
        KeyPair kp = kpg.generateKeyPair();

        byte[] tag = new byte[4];
        new SecureRandom().nextBytes(tag);
        String cn = "Toolbox Clone " + toHex(tag);
        byte[] certDer = buildSelfSignedCert(kp, cn);

        writeAllBytes(keyFile, kp.getPrivate().getEncoded());
        writeAllBytes(certFile, certDer);
        return new SigningIdentity(kp.getPrivate(), certDer);
    }

    static void signV2(File unsignedApk, File signedApk, SigningIdentity id) throws Exception {
        long fileLen = unsignedApk.length();
        RandomAccessFile raf = new RandomAccessFile(unsignedApk, "r");
        int eocdOffset;
        long cdOffset;
        long cdSize;
        byte[] eocdBytes;
        try {
            eocdOffset = findEocdOffset(raf, fileLen);
            if (eocdOffset < 0) {
                throw new IllegalArgumentException("EOCD not found in APK");
            }
            int eocdLen = (int) (fileLen - eocdOffset);
            eocdBytes = new byte[eocdLen];
            raf.seek(eocdOffset);
            raf.readFully(eocdBytes);

            ByteBuffer eb = ByteBuffer.wrap(eocdBytes).order(ByteOrder.LITTLE_ENDIAN);
            cdSize = eb.getInt(12) & 0xFFFFFFFFL;
            cdOffset = eb.getInt(16) & 0xFFFFFFFFL;
            if (cdOffset < 0 || cdOffset + cdSize != eocdOffset) {
                throw new IllegalArgumentException("Invalid ZIP central directory bounds");
            }
        } finally {
            raf.close();
        }

        // APK v2 digest is computed with EOCD's CD offset field set to the start of the APK Sig Block
        // (which is inserted at cdOffset, replacing nothing before CD).
        byte[] eocdForDigest = eocdBytes.clone();
        ByteBuffer.wrap(eocdForDigest).order(ByteOrder.LITTLE_ENDIAN).putInt(16, (int) cdOffset);

        byte[] digest = computeContentDigestSha256(unsignedApk, cdOffset, cdSize, eocdForDigest);

        // Build V2 signedData: [digests, certs, additionalAttributes]
        byte[] digestEntry = lenPrefixed(concat(
                u32(SIG_ALG_RSA_PKCS1_V1_5_SHA256),
                lenPrefixed(digest)
        ));
        byte[] digestsSeq = lenPrefixed(digestEntry);
        byte[] certsSeq = lenPrefixed(lenPrefixed(id.certDer));
        byte[] extraAttrs = lenPrefixed(new byte[0]);
        byte[] signedData = concat(digestsSeq, certsSeq, extraAttrs);

        // Sign signedData with RSA-PKCS1-v1.5 SHA-256
        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(id.privateKey);
        sig.update(signedData);
        byte[] sigBytes = sig.sign();

        byte[] sigEntry = lenPrefixed(concat(
                u32(SIG_ALG_RSA_PKCS1_V1_5_SHA256),
                lenPrefixed(sigBytes)
        ));
        byte[] signaturesSeq = lenPrefixed(sigEntry);
        // Public key bytes in APK v2 are X.509 SubjectPublicKeyInfo DER from the cert
        byte[] pubKeyBytes = extractSpkiFromCert(id.certDer);

        byte[] signer = lenPrefixed(concat(
                lenPrefixed(signedData),
                signaturesSeq,
                lenPrefixed(pubKeyBytes)
        ));
        byte[] signersSeq = lenPrefixed(signer);
        byte[] v2Block = buildApkSigningBlock(APK_SIG_SCHEME_V2_ID, signersSeq);

        // Patch EOCD CD offset to cdOffset + v2Block.length
        byte[] finalEocd = eocdBytes.clone();
        ByteBuffer.wrap(finalEocd).order(ByteOrder.LITTLE_ENDIAN).putInt(16, (int) (cdOffset + v2Block.length));

        // Stream output: [entries] + [APK Sig Block] + [Central Directory] + [patched EOCD]
        FileInputStream fis = null;
        FileOutputStream fos = null;
        try {
            fis = new FileInputStream(unsignedApk);
            fos = new FileOutputStream(signedApk);
            copyExact(fis, fos, cdOffset);
            fos.write(v2Block);
            copyExact(fis, fos, cdSize);
            fos.write(finalEocd);
            fos.flush();
        } finally {
            closeQuietly(fos);
            closeQuietly(fis);
        }
    }

    private static byte[] computeContentDigestSha256(File file, long cdOffset, long cdSize,
                                                     byte[] eocdForDigest) throws Exception {
        List<byte[]> chunkDigests = new ArrayList<>();
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[64 * 1024];

        FileInputStream fis = new FileInputStream(file);
        try {
            // Section 1: [0, cdOffset)
            digestRangeChunks(fis, cdOffset, md, buf, chunkDigests);
            // Section 2: [cdOffset, cdOffset + cdSize)
            digestRangeChunks(fis, cdSize, md, buf, chunkDigests);
        } finally {
            closeQuietly(fis);
        }
        // Section 3: patched EOCD
        digestByteArrayChunks(eocdForDigest, md, chunkDigests);

        // Top-level digest: 0x5a || u32(chunkCount) || chunkDigest[0] || ...
        md.reset();
        md.update((byte) 0x5a);
        md.update(u32(chunkDigests.size()));
        for (byte[] cd : chunkDigests) {
            md.update(cd);
        }
        return md.digest();
    }

    private static void digestRangeChunks(InputStream in, long length, MessageDigest md,
                                          byte[] buf, List<byte[]> outDigests) throws Exception {
        long remaining = length;
        while (remaining > 0) {
            int chunkLen = (int) Math.min(CHUNK_SIZE, remaining);
            md.reset();
            md.update((byte) 0xa5);
            md.update(u32(chunkLen));
            int left = chunkLen;
            while (left > 0) {
                int r = in.read(buf, 0, Math.min(buf.length, left));
                if (r < 0) {
                    throw new IllegalStateException("Unexpected EOF while digesting APK");
                }
                md.update(buf, 0, r);
                left -= r;
            }
            outDigests.add(md.digest());
            remaining -= chunkLen;
        }
    }

    private static void digestByteArrayChunks(byte[] data, MessageDigest md, List<byte[]> outDigests) {
        int off = 0;
        while (off < data.length) {
            int chunkLen = Math.min(CHUNK_SIZE, data.length - off);
            md.reset();
            md.update((byte) 0xa5);
            md.update(u32(chunkLen));
            md.update(data, off, chunkLen);
            outDigests.add(md.digest());
            off += chunkLen;
        }
    }

    private static byte[] buildApkSigningBlock(int id, byte[] value) {
        long pairContentLen = 4L + value.length; // id(4) + value
        long pairLen = 8L + pairContentLen;      // length(8) + pairContent
        long sizeOfBlock = pairLen + 8L + 16L;   // pairs + size(8) + magic(16)
        int totalLen = (int) (8L + sizeOfBlock);

        ByteBuffer bb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN);
        bb.putLong(sizeOfBlock);
        bb.putLong(pairContentLen);
        bb.putInt(id);
        bb.put(value);
        bb.putLong(sizeOfBlock);
        bb.putLong(APK_SIG_BLOCK_MAGIC_LO);
        bb.putLong(APK_SIG_BLOCK_MAGIC_HI);
        return bb.array();
    }

    private static int findEocdOffset(RandomAccessFile raf, long fileLen) throws Exception {
        int maxSearch = (int) Math.min(fileLen, 65535 + 22);
        byte[] tail = new byte[maxSearch];
        raf.seek(fileLen - maxSearch);
        raf.readFully(tail);
        for (int i = maxSearch - 22; i >= 0; i--) {
            if ((tail[i] & 0xFF) == 0x50
                    && (tail[i + 1] & 0xFF) == 0x4b
                    && (tail[i + 2] & 0xFF) == 0x05
                    && (tail[i + 3] & 0xFF) == 0x06) {
                int commentLen = (tail[i + 20] & 0xFF) | ((tail[i + 21] & 0xFF) << 8);
                if (i + 22 + commentLen == maxSearch) {
                    return (int) (fileLen - maxSearch + i);
                }
            }
        }
        return -1;
    }

    private static byte[] extractSpkiFromCert(byte[] certDer) throws Exception {
        // Use platform CertificateFactory to get exact SubjectPublicKeyInfo DER bytes
        java.security.cert.CertificateFactory cf = java.security.cert.CertificateFactory.getInstance("X.509");
        java.security.cert.Certificate cert = cf.generateCertificate(new java.io.ByteArrayInputStream(certDer));
        return cert.getPublicKey().getEncoded();
    }

    // ---- Minimal pure-Java ASN.1 DER X.509 v3 self-signed cert builder ----

    private static byte[] buildSelfSignedCert(KeyPair kp, String commonName) throws Exception {
        byte[] version = derWrap(0xA0, derInteger(BigInteger.valueOf(2))); // v3
        byte[] serialBytes = new byte[8];
        new SecureRandom().nextBytes(serialBytes);
        serialBytes[0] &= 0x7F;
        if (serialBytes[0] == 0) serialBytes[0] = 1;
        byte[] serial = derInteger(new BigInteger(1, serialBytes));

        // sha256WithRSAEncryption: 1.2.840.113549.1.1.11
        byte[] sigAlgId = derSeq(concat(
                derOid(new byte[]{0x2A, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xF7, 0x0D, 0x01, 0x01, 0x0B}),
                new byte[]{0x05, 0x00}
        ));

        byte[] name = derSeq(concat(
                derSet(derSeq(concat(derOid(new byte[]{0x55, 0x04, 0x03}), derUtf8(commonName)))),
                derSet(derSeq(concat(derOid(new byte[]{0x55, 0x04, 0x0A}), derUtf8("Local"))))
        ));

        long now = System.currentTimeMillis() - 3600_000L; // 1h back for clock skew
        long exp = now + (25L * 365L * 24L * 3600L * 1000L);
        byte[] validity = derSeq(concat(
                derAsn1Time(new Date(now)),
                derAsn1Time(new Date(exp))
        ));

        byte[] spki = kp.getPublic().getEncoded();
        byte[] tbs = derSeq(concat(version, serial, sigAlgId, name, validity, name, spki));

        Signature sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(kp.getPrivate());
        sig.update(tbs);
        byte[] sigBytes = sig.sign();

        byte[] sigBitString = derBitString(sigBytes);
        return derSeq(concat(tbs, sigAlgId, sigBitString));
    }

    private static byte[] derSeq(byte[] content) {
        return derWrap(0x30, content);
    }

    private static byte[] derSet(byte[] content) {
        return derWrap(0x31, content);
    }

    private static byte[] derOid(byte[] oidBytes) {
        return derWrap(0x06, oidBytes);
    }

    private static byte[] derUtf8(String s) {
        return derWrap(0x0C, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] derAsn1Time(Date date) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.US);
        cal.setTime(date);
        if (cal.get(Calendar.YEAR) >= 2050) {
            SimpleDateFormat gf = new SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US);
            gf.setTimeZone(TimeZone.getTimeZone("UTC"));
            return derWrap(0x18, gf.format(date).getBytes(StandardCharsets.US_ASCII));
        }
        SimpleDateFormat uf = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        uf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return derUtcTime(uf.format(date));
    }

    private static byte[] derUtcTime(String s) {
        return derWrap(0x17, s.getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] derInteger(BigInteger v) {
        return derWrap(0x02, v.toByteArray());
    }

    private static byte[] derBitString(byte[] bytes) {
        byte[] out = new byte[bytes.length + 1];
        out[0] = 0x00; // unused bits
        System.arraycopy(bytes, 0, out, 1, bytes.length);
        return derWrap(0x03, out);
    }

    private static byte[] derWrap(int tag, byte[] content) {
        byte[] len = derLength(content.length);
        byte[] out = new byte[1 + len.length + content.length];
        out[0] = (byte) tag;
        System.arraycopy(len, 0, out, 1, len.length);
        System.arraycopy(content, 0, out, 1 + len.length, content.length);
        return out;
    }

    private static byte[] derLength(int len) {
        if (len < 128) {
            return new byte[]{(byte) len};
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int tmp = len;
        while (tmp > 0) {
            bos.write(tmp & 0xFF);
            tmp >>>= 8;
        }
        byte[] rev = bos.toByteArray();
        byte[] out = new byte[1 + rev.length];
        out[0] = (byte) (0x80 | rev.length);
        for (int i = 0; i < rev.length; i++) {
            out[1 + i] = rev[rev.length - 1 - i];
        }
        return out;
    }

    private static byte[] u32(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array();
    }

    private static byte[] lenPrefixed(byte[] data) {
        return concat(u32(data.length), data);
    }

    private static byte[] concat(byte[]... arrays) {
        int total = 0;
        for (byte[] a : arrays) total += a.length;
        byte[] out = new byte[total];
        int p = 0;
        for (byte[] a : arrays) {
            System.arraycopy(a, 0, out, p, a.length);
            p += a.length;
        }
        return out;
    }

    private static void copyExact(InputStream in, OutputStream out, long count) throws Exception {
        byte[] buf = new byte[64 * 1024];
        long left = count;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) throw new IllegalStateException("Unexpected EOF");
            out.write(buf, 0, r);
            left -= r;
        }
    }

    private static byte[] readAllBytes(File file) throws Exception {
        byte[] data = new byte[(int) file.length()];
        DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(file)));
        try {
            dis.readFully(data);
        } finally {
            closeQuietly(dis);
        }
        return data;
    }

    private static void writeAllBytes(File file, byte[] data) throws Exception {
        FileOutputStream fos = new FileOutputStream(file);
        try {
            fos.write(data);
            fos.flush();
        } finally {
            closeQuietly(fos);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
