package com.lightreader.core.sync;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** The same authenticated, ordered stream is used over TCP and Bluetooth. */
final class NearbyChannel {
    private static final int MAGIC = 0x4C525331; // LRS1
    private static final int CHUNK = 64 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private final DataInputStream input;
    private final DataOutputStream output;
    private final SecretKeySpec outgoing, incoming;
    private long sent, received;

    static String newCode() {
        StringBuilder code = new StringBuilder();
        for (int i = 0; i < 16; i++) code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return code.toString();
    }

    NearbyChannel(InputStream input, OutputStream output, String code, boolean host) throws Exception {
        this.input = new DataInputStream(new BufferedInputStream(input));
        this.output = new DataOutputStream(new BufferedOutputStream(output));
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        this.output.writeInt(MAGIC);
        this.output.write(nonce);
        this.output.flush();
        if (this.input.readInt() != MAGIC) throw new IOException("对方应用版本不支持此次附近同步");
        byte[] other = new byte[32];
        this.input.readFully(other);
        byte[] hostNonce = host ? nonce : other;
        byte[] guestNonce = host ? other : nonce;
        outgoing = derive(code, hostNonce, guestNonce, (byte)(host ? 1 : 2));
        incoming = derive(code, hostNonce, guestNonce, (byte)(host ? 2 : 1));
        if (host) {
            verify();
            send(new byte[]{1});
        } else {
            send(new byte[]{1});
            verify();
        }
    }

    private void verify() throws Exception {
        byte[] proof = receive(1);
        if (proof.length != 1 || proof[0] != 1) throw new IOException("配对认证失败");
    }

    private static SecretKeySpec derive(String code, byte[] host, byte[] guest, byte direction) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(code.getBytes(StandardCharsets.US_ASCII), "HmacSHA256"));
        mac.update("LightReaderNearby/v1".getBytes(StandardCharsets.US_ASCII));
        mac.update(host);
        mac.update(guest);
        return new SecretKeySpec(mac.doFinal(new byte[]{direction}), "AES");
    }

    private static byte[] crypt(int mode, SecretKeySpec key, long sequence, byte[] bytes, int count) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        byte[] iv = ByteBuffer.allocate(12).putInt(0).putLong(sequence).array();
        cipher.init(mode, key, new GCMParameterSpec(128, iv));
        return cipher.doFinal(bytes, 0, count);
    }

    private void writeFrame(byte[] bytes, int size) throws Exception {
        byte[] frame = crypt(Cipher.ENCRYPT_MODE, outgoing, sent++, bytes, size);
        output.writeInt(frame.length);
        output.write(frame);
    }

    private byte[] readFrame(int expected) throws Exception {
        int size = input.readInt();
        if (size != expected + 16) throw new IOException("附近同步传输格式不正确");
        byte[] frame = new byte[size];
        input.readFully(frame);
        return crypt(Cipher.DECRYPT_MODE, incoming, received++, frame, size);
    }

    void send(byte[] bytes) throws Exception {
        send(new ByteArrayInputStream(bytes), bytes.length);
    }

    void send(InputStream source, int size) throws Exception {
        writeFrame(ByteBuffer.allocate(4).putInt(size).array(), 4);
        DataInputStream data = new DataInputStream(source);
        byte[] buffer = new byte[Math.min(size, CHUNK)];
        for (int left = size; left > 0;) {
            int count = Math.min(left, CHUNK);
            data.readFully(buffer, 0, count);
            writeFrame(buffer, count);
            left -= count;
        }
        output.flush();
    }

    byte[] receive(int maximum) throws Exception {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        receive(result, maximum);
        return result.toByteArray();
    }

    private void receive(OutputStream target, int maximum) throws Exception {
        int size = readSize();
        if (size > maximum) throw new IOException("附近同步的数据超过大小上限");
        receiveBody(target, size);
    }

    void receiveExact(OutputStream target, int expected) throws Exception {
        int size = readSize();
        if (size != expected) throw new IOException("收到的文件大小与书架清单不一致");
        receiveBody(target, size);
    }

    private int readSize() throws Exception {
        int size = ByteBuffer.wrap(readFrame(4)).getInt();
        if (size < 0) throw new IOException("附近同步的消息长度无效");
        return size;
    }

    private void receiveBody(OutputStream target, int size) throws Exception {
        for (int left = size; left > 0;) {
            int count = Math.min(left, CHUNK);
            target.write(readFrame(count));
            left -= count;
        }
    }
}
