package com.sparrowwallet.sparrow.io.bbqr;

import com.sparrowwallet.drongo.Utils;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

public class BBQREncodingTest {
    @Test
    public void testHex() {
        byte[] data = new byte[1000];
        Random random = new Random();
        random.nextBytes(data);

        String deflated = BBQREncoding.HEX.encode(data);
        byte[] inflated = BBQREncoding.HEX.decode(deflated);

        Assertions.assertArrayEquals(data, inflated);
    }

    @Test
    public void testBase32() {
        byte[] data = new byte[1000];
        Random random = new Random();
        random.nextBytes(data);

        String deflated = BBQREncoding.BASE32.encode(data);
        byte[] inflated = BBQREncoding.BASE32.decode(deflated);

        Assertions.assertArrayEquals(data, inflated);
    }


    @Test
    public void testZlib() {
        byte[] data = new byte[1000];
        Random random = new Random();
        random.nextBytes(data);

        String deflated = BBQREncoding.ZLIB.encode(data);
        byte[] inflated = BBQREncoding.ZLIB.decode(deflated);

        Assertions.assertArrayEquals(data, inflated);
    }

    @Test
    public void testZlibDeflateInflate() {
        Random random = new Random(1);
        for(int length = 0; length < 100000; length = length < 50 ? length + 1 : length * 5 / 4) {
            byte[] data = new byte[length];
            for(int i = 0; i < length; i++) {
                data[i] = (byte)(i >= 2000 && i % 3000 < 1500 ? data[i - 2000] : 'a' + random.nextInt(8));
            }

            Assertions.assertArrayEquals(data, BBQREncoding.ZLIB.inflate(BBQREncoding.ZLIB.deflate(data)), "Length " + length);
        }
    }

    @Test
    public void testZlibInflateSpecifiedWindow() {
        //Written by zlib at level 9 with a wbits value of -10
        byte[] deflated = Utils.hexToBytes("6dd2bb5144410c45419f285e08cc4f23e5b0692cb538e03c83f0294c6ada3dd6ed921e9f5fcfebfdfafeb8eed7f3ba9f3ff7dbe32fb533f5338d33cd" +
                "33ad33c599f699f24c85a99a8ffd0d80064103a1c1d080685034301a1c1d8eae3bc0d1e1e87074383a1c1d8e0e478763c031e0187a2838061c038e01" +
                "c78063c031e098704c38261c138e09c78463c231e198704c38161c0b8e05c78263c1b1e058702c38161c0b8e8023e00838028e8023e00838028e8023" +
                "e0d8706c38361c1b8e0dc78663c3b1e1d8706c38128e8423e14838128e8423e14838128e84a3e028380a8e82a3e028380a8e82a3e0a8ff8e5f");

        Assertions.assertArrayEquals(getText(), BBQREncoding.ZLIB.inflate(deflated));
    }

    @Test
    public void testZlibInflateLargerWindow() throws IOException {
        Assertions.assertArrayEquals(getText(), BBQREncoding.ZLIB.inflate(deflateLargerWindow(getText())));

        byte[] data = new byte[40000];
        new Random(1).nextBytes(data);
        System.arraycopy(data, 0, data, 32000, 1000);
        Assertions.assertArrayEquals(data, BBQREncoding.ZLIB.inflate(deflateLargerWindow(data)));
    }

    @Test
    public void testZlibInflateIncomplete() {
        byte[] deflated = BBQREncoding.ZLIB.deflate(getText());
        for(int length = 0; length < deflated.length; length++) {
            byte[] incomplete = Arrays.copyOf(deflated, length);
            Assertions.assertThrows(BBQREncodingException.class, () -> BBQREncoding.ZLIB.inflate(incomplete));
        }
    }

    @Test
    public void testZlibInflateMaximumSize() throws IOException {
        int maximumSize = 64 * 1024 * 1024;
        Assertions.assertEquals(maximumSize, BBQREncoding.ZLIB.inflate(deflateLargerWindow(new byte[maximumSize])).length);
        Assertions.assertThrows(BBQREncodingException.class, () -> BBQREncoding.ZLIB.inflate(deflateLargerWindow(new byte[maximumSize + 1])));
    }

    private static byte[] getText() {
        StringBuilder builder = new StringBuilder();
        for(int i = 0; i < 100; i++) {
            builder.append("Line ").append(i).append(" of the text\n");
        }

        return builder.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] deflateLargerWindow(byte[] data) throws IOException {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try(DeflaterOutputStream zOut = new DeflaterOutputStream(out, deflater)) {
            zOut.write(data);
        } finally {
            deflater.end();
        }

        return out.toByteArray();
    }
}
