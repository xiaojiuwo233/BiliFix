package com.xjw.bilifix.in.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Minimal protobuf wire reader and writer for messages the host has no class for. */
public final class ProtoWire {
    public static final int VARINT = 0;
    public static final int LENGTH_DELIMITED = 2;

    private ProtoWire() {
    }

    /** The nested message, string or bytes at a path of field numbers, or null. */
    public static byte[] bytesAt(byte[] message, int... path) {
        byte[] current = message;
        for (int field : path) {
            byte[] found = null;
            Reader reader = new Reader(current);
            while (reader.hasRemaining()) {
                int tag = reader.readTag();
                if (tag == (field << 3 | LENGTH_DELIMITED)) {
                    found = reader.readBytes();
                } else {
                    reader.skipField(tag & 7);
                }
            }
            current = found;
        }
        return current;
    }

    /** The string at a path of field numbers; empty when absent, as in proto3. */
    public static String stringAt(byte[] message, int... path) {
        byte[] value = bytesAt(message, path);
        return value == null ? "" : new String(value, StandardCharsets.UTF_8);
    }

    /** A varint field; 0 when absent, as in proto3. */
    public static long varint(byte[] message, int field) {
        long value = 0;
        Reader reader = new Reader(message);
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            if (tag == (field << 3 | VARINT)) {
                value = reader.readVarint();
            } else {
                reader.skipField(tag & 7);
            }
        }
        return value;
    }

    /** Writes a varint field; zero is omitted, as proto3 does. */
    public static void writeVarintField(ByteArrayOutputStream output, int field, long value) {
        if (value != 0) {
            writeTag(output, field, VARINT);
            writeVarint(output, value);
        }
    }

    /** Writes a string field; empty strings are omitted, as proto3 does. */
    public static void writeStringField(ByteArrayOutputStream output, int field, String value) {
        if (value != null && !value.isEmpty()) {
            writeBytesField(output, field, value.getBytes(StandardCharsets.UTF_8));
        }
    }

    public static void writeBytesField(ByteArrayOutputStream output, int field, byte[] value) {
        writeTag(output, field, LENGTH_DELIMITED);
        writeBytes(output, value);
    }

    public static void writeTag(ByteArrayOutputStream output, int field, int wireType) {
        writeVarint(output, ((long) field << 3) | wireType);
    }

    public static void writeBytes(ByteArrayOutputStream output, byte[] bytes) {
        writeVarint(output, bytes.length);
        output.write(bytes, 0, bytes.length);
    }

    public static void writeVarint(ByteArrayOutputStream output, long value) {
        long remaining = value;
        while ((remaining & ~0x7fL) != 0) {
            output.write(((int) remaining & 0x7f) | 0x80);
            remaining >>>= 7;
        }
        output.write((int) remaining);
    }

    /**
     * Copies {@code message} with some scalar fields replaced, or added when it lacks them.
     * Takes pairs of field number and value, a String or an Integer.
     */
    public static byte[] withFields(byte[] message, Object... fieldsAndValues) {
        Reader reader = new Reader(message);
        ByteArrayOutputStream output = new ByteArrayOutputStream(message.length + 32);
        boolean[] written = new boolean[fieldsAndValues.length];
        while (reader.hasRemaining()) {
            int start = reader.position;
            int tag = reader.readTag();
            reader.skipField(tag & 7);
            int index = 0;
            while (index < fieldsAndValues.length && !fieldsAndValues[index].equals(tag >>> 3)) {
                index += 2;
            }
            if (index >= fieldsAndValues.length) {
                output.write(message, start, reader.position - start);
            } else if (!written[index]) {
                written[index] = true;
                writeField(output, tag >>> 3, fieldsAndValues[index + 1]);
            }
        }
        for (int index = 0; index < fieldsAndValues.length; index += 2) {
            if (!written[index]) {
                writeField(output, (Integer) fieldsAndValues[index], fieldsAndValues[index + 1]);
            }
        }
        return output.toByteArray();
    }

    private static void writeField(ByteArrayOutputStream output, int field, Object value) {
        if (value instanceof String) {
            writeStringField(output, field, (String) value);
        } else {
            writeVarintField(output, field, (Integer) value);
        }
    }

    public static final class Reader {
        private final byte[] bytes;
        private int position;

        public Reader(byte[] bytes) {
            this.bytes = bytes == null ? new byte[0] : bytes;
        }

        public boolean hasRemaining() {
            return position < bytes.length;
        }

        public int readTag() {
            return hasRemaining() ? checkedInt(readVarint()) : 0;
        }

        public long readVarint() {
            long value = 0;
            for (int shift = 0; shift < 64; shift += 7) {
                require(1);
                int current = bytes[position++] & 0xff;
                value |= (long) (current & 0x7f) << shift;
                if ((current & 0x80) == 0) {
                    return value;
                }
            }
            throw new IllegalArgumentException("malformed protobuf varint");
        }

        public byte[] readBytes() {
            int length = checkedInt(readVarint());
            require(length);
            byte[] result = new byte[length];
            System.arraycopy(bytes, position, result, 0, length);
            position += length;
            return result;
        }

        public String readString() {
            return new String(readBytes(), StandardCharsets.UTF_8);
        }

        public void skipField(int wireType) {
            switch (wireType) {
                case 0:
                    readVarint();
                    return;
                case 1:
                    skip(8);
                    return;
                case 2:
                    skip(checkedInt(readVarint()));
                    return;
                case 5:
                    skip(4);
                    return;
                default:
                    throw new IllegalArgumentException(
                            "unsupported protobuf wire type: " + wireType);
            }
        }

        private void skip(int count) {
            require(count);
            position += count;
        }

        private void require(int count) {
            if (count < 0 || position + count > bytes.length) {
                throw new IllegalArgumentException(
                        "truncated protobuf: position=" + position
                                + " count=" + count + " size=" + bytes.length);
            }
        }

        static int checkedInt(long value) {
            if (value < 0 || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("protobuf length out of range: " + value);
            }
            return (int) value;
        }
    }
}
