package com.sparrowwallet.sparrow.io.bbqr;

import com.google.common.io.BaseEncoding;
import com.jcraft.jzlib.Deflater;
import com.jcraft.jzlib.DeflaterOutputStream;
import com.jcraft.jzlib.JZlib;
import com.sparrowwallet.drongo.Utils;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

public enum BBQREncoding {
    HEX("H") {
        @Override
        public String encode(byte[] data) throws BBQREncodingException {
            return Utils.bytesToHex(data).toUpperCase(Locale.ROOT);
        }

        @Override
        public byte[] decode(String part) throws BBQREncodingException {
            return Utils.hexToBytes(part);
        }

        @Override
        public int getPartModulo() {
            return 2;
        }
    }, BASE32("2") {
        @Override
        public String encode(byte[] data) throws BBQREncodingException {
            return BaseEncoding.base32().encode(data).replaceAll("=+$", "");
        }

        @Override
        public byte[] decode(String part) throws BBQREncodingException {
            return BaseEncoding.base32().decode(part);
        }

        @Override
        public int getPartModulo() {
            return 8;
        }
    }, ZLIB("Z") {
        @Override
        public String encode(byte[] data) throws BBQREncodingException {
            return BASE32.encode(data);
        }

        @Override
        public byte[] deflate(byte[] data) throws BBQREncodingException {
            try {
                Deflater deflater = new Deflater(JZlib.Z_BEST_COMPRESSION, 10, true);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                DeflaterOutputStream zOut = new DeflaterOutputStream(out, deflater);
                zOut.write(data);
                zOut.close();

                return out.toByteArray();
            } catch(Exception e) {
                throw new BBQREncodingException("Error deflating with zlib", e);
            }
        }

        @Override
        public byte[] decode(String part) throws BBQREncodingException {
            return BASE32.decode(part);
        }

        @Override
        public byte[] inflate(byte[] data) throws BBQREncodingException {
            //The JDK reads any window size, but can only compress with the largest, so jzlib is used to write the 1024 byte window BBQr specifies
            Inflater inflater = new Inflater(true);
            try(InflaterInputStream zIn = new InflaterInputStream(new ByteArrayInputStream(data), inflater)) {
                byte[] decoded = zIn.readNBytes(MAX_INFLATED_SIZE + 1);

                if(decoded.length > MAX_INFLATED_SIZE) {
                    throw new BBQREncodingException("Decompressed data exceeds " + (MAX_INFLATED_SIZE / (1024 * 1024)) + " MiB");
                }

                return decoded;
            } catch(BBQREncodingException e) {
                throw e;
            } catch(Exception e) {
                throw new BBQREncodingException("Error inflating with zlib", e);
            } finally {
                inflater.end();
            }
        }

        @Override
        public int getPartModulo() {
            return 8;
        }
    };

    private static final int MAX_INFLATED_SIZE = 64 * 1024 * 1024;

    public static BBQREncoding fromString(String code) {
        for(BBQREncoding encoding : values()) {
            if(encoding.getCode().equals(code)) {
                return encoding;
            }
        }

        throw new IllegalArgumentException("Could not find encoding for code " + code);
    }

    private final String code;

    BBQREncoding(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public byte[] deflate(byte[] data) throws BBQREncodingException {
        return data;
    }

    public byte[] inflate(byte[] data) throws BBQREncodingException {
        return data;
    }

    public abstract String encode(byte[] data) throws BBQREncodingException;

    public abstract byte[] decode(String part) throws BBQREncodingException;

    public abstract int getPartModulo();
}
