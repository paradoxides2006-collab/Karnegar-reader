package ir.karnegar.qr;

import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.GZIPInputStream;

/** Android API 26+. Pass raw text from the QR scanner, one frame at a time. */
public final class KarnegarQrReader {
    private static final int LIMIT = 8 * 1024 * 1024;
    private String hash,tag;
    public synchronized boolean backup(){return tag!=null && tag.startsWith("KGB2");}
    public synchronized boolean encrypted(){return backup() && tag.endsWith("E");}
    public synchronized String fileName(){return backup()?"Karnegar_Backup_"+hash.substring(0,12)+".json":"Karnegar_Diagnostics.json";}
    private byte[][] chunks;
    private int received;

    public synchronized int received() { return received; }
    public synchronized int total() { return chunks == null ? 0 : chunks.length; }
    public synchronized boolean complete() { return total() > 0 && received == total(); }
    public synchronized void reset() { hash = tag = null; chunks = null; received = 0; }

    /** Returns true if the frame was new. Duplicate scans are harmless. */
    public synchronized boolean accept(String raw) {
        if (raw == null || raw.length() > 1100) throw new IllegalArgumentException("Invalid size");
        String[] p = raw.trim().split(":", -1);
        if (p.length != 5 || !p[0].matches("KGD1|KGB2[BG][EP]") || !p[1].matches("[0-9a-f]{64}")
            || !p[2].matches("[1-9][0-9]{0,3}") || !p[3].matches("[1-9][0-9]{0,3}")
            || !p[4].matches("[A-Za-z0-9_-]{1,960}"))
            throw new IllegalArgumentException("Invalid QR frame");
        int index = Integer.parseInt(p[2]) - 1, count = Integer.parseInt(p[3]);
        if (count > 4096 || index >= count) throw new IllegalArgumentException("Invalid frame number");
        byte[] bytes = Base64.getUrlDecoder().decode(p[4]);
        if (index < count - 1 && bytes.length != 720) throw new IllegalArgumentException("Incomplete frame");
        if (chunks == null) { chunks = new byte[count][]; hash = p[1]; tag=p[0]; }
        if (!tag.equals(p[0]) || !hash.equals(p[1]) || count != chunks.length)
            throw new IllegalArgumentException("Different transfer. Finish or reset first.");
        if (chunks[index] != null) {
            if (!Arrays.equals(chunks[index],bytes)) throw new IllegalArgumentException("Conflicting frame");
            return false;
        }
        chunks[index] = bytes;
        received++;
        return true;
    }

    public synchronized int[] missing() {
        int[] result = new int[total() - received];
        for (int i=0, j=0; i<total(); i++) if (chunks[i] == null) result[j++] = i+1;
        return result;
    }

    /** Call on a worker thread. Only verified bytes are returned to the caller. */
    public synchronized byte[] finish() throws IOException { return finish(null); }
    public synchronized byte[] finish(char[] password) throws IOException {
        if (!complete()) throw new IOException("Missing frames");
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        for (byte[] part : chunks) packed.write(part);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] payload=packed.toByteArray();
        if(encrypted()){
            if(password==null||payload.length<45)throw new IOException("Password required");
            javax.crypto.spec.PBEKeySpec spec=new javax.crypto.spec.PBEKeySpec(password,Arrays.copyOf(payload,16),600000,256);
            try{
                byte[] key=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
                javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
                    new javax.crypto.spec.GCMParameterSpec(128,payload,16,12));
                Arrays.fill(key,(byte)0);
                cipher.updateAAD((tag+":"+hash).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                payload=cipher.doFinal(payload,28,payload.length-28);
            }catch(java.security.GeneralSecurityException ex){throw new IOException("Password or data invalid",ex);}
            finally{spec.clearPassword();}
        }
        ByteArrayInputStream source=new ByteArrayInputStream(payload);
        try (InputStream in = tag.startsWith("KGB2B") ? new org.brotli.dec.BrotliInputStream(source) : new GZIPInputStream(source)) {
            byte[] buf = new byte[8192];
            for (int n; (n=in.read(buf)) != -1;) {
                if (out.size()+n > LIMIT) throw new IOException("Report too large");
                out.write(buf,0,n);
            }
        }
        byte[] file = out.toByteArray();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(file);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(Integer.toHexString((b & 255) + 256).substring(1));
            if (!hash.equals(hex.toString())) throw new IOException("SHA-256 mismatch");
        } catch (NoSuchAlgorithmException e) { throw new IOException(e); }
        return file;
    }
}
