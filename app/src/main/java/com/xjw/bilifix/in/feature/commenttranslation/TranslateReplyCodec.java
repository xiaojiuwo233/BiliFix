package com.xjw.bilifix.in.feature.commenttranslation;

import com.xjw.bilifix.in.core.ProtoWire;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Wire codec for the three messages used by TranslateReply. */
final class TranslateReplyCodec {
    private TranslateReplyCodec() {
    }

    static byte[] encodeRequest(long type, long oid, long rpid) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(32);
        ProtoWire.writeTag(output, 1, ProtoWire.VARINT);
        ProtoWire.writeVarint(output, type);
        ProtoWire.writeTag(output, 2, ProtoWire.VARINT);
        ProtoWire.writeVarint(output, oid);
        ByteArrayOutputStream packedRpids = new ByteArrayOutputStream(10);
        ProtoWire.writeVarint(packedRpids, rpid);
        ProtoWire.writeTag(output, 3, ProtoWire.LENGTH_DELIMITED);
        ProtoWire.writeBytes(output, packedRpids.toByteArray());
        return output.toByteArray();
    }

    static TranslationPayload decodeResponse(byte[] response, long expectedRpid) {
        ProtoWire.Reader root = new ProtoWire.Reader(response);
        List<Long> keys = new ArrayList<>();
        while (root.hasRemaining()) {
            int tag = root.readTag();
            if (tag == 0) {
                break;
            }
            if ((tag >>> 3) == 1 && (tag & 7) == 2) {
                byte[] entryBytes = root.readBytes();
                MapEntry entry = decodeEntry(entryBytes);
                if (entry != null) {
                    keys.add(entry.rpid);
                    if (entry.rpid == expectedRpid && entry.message != null) {
                        return new TranslationPayload(entry.message, keys, response.length);
                    }
                }
            } else {
                root.skipField(tag & 7);
            }
        }
        return new TranslationPayload(null, keys, response.length);
    }

    private static MapEntry decodeEntry(byte[] bytes) {
        ProtoWire.Reader entry = new ProtoWire.Reader(bytes);
        long rpid = 0;
        String message = null;
        while (entry.hasRemaining()) {
            int tag = entry.readTag();
            if (tag == 0) {
                break;
            }
            int field = tag >>> 3;
            int wireType = tag & 7;
            if (field == 1 && wireType == 0) {
                rpid = entry.readVarint();
            } else if (field == 2 && wireType == 2) {
                message = decodeReplyInfo(entry.readBytes());
            } else {
                entry.skipField(wireType);
            }
        }
        return new MapEntry(rpid, message);
    }

    private static String decodeReplyInfo(byte[] bytes) {
        ProtoWire.Reader reply = new ProtoWire.Reader(bytes);
        while (reply.hasRemaining()) {
            int tag = reply.readTag();
            if (tag == 0) {
                break;
            }
            int field = tag >>> 3;
            int wireType = tag & 7;
            if (field == 17 && wireType == 2) {
                String message = decodeContent(reply.readBytes());
                if (message != null && !message.trim().isEmpty()) {
                    return message;
                }
            } else {
                reply.skipField(wireType);
            }
        }
        return null;
    }

    private static String decodeContent(byte[] bytes) {
        ProtoWire.Reader content = new ProtoWire.Reader(bytes);
        while (content.hasRemaining()) {
            int tag = content.readTag();
            if (tag == 0) {
                break;
            }
            if ((tag >>> 3) == 1 && (tag & 7) == 2) {
                return new String(content.readBytes(), StandardCharsets.UTF_8);
            }
            content.skipField(tag & 7);
        }
        return null;
    }

    static final class TranslationPayload {
        final String message;
        final List<Long> responseRpids;
        final int responseBytes;

        TranslationPayload(String message, List<Long> responseRpids, int responseBytes) {
            this.message = message;
            this.responseRpids = Collections.unmodifiableList(new ArrayList<>(responseRpids));
            this.responseBytes = responseBytes;
        }
    }

    private static final class MapEntry {
        final long rpid;
        final String message;

        MapEntry(long rpid, String message) {
            this.rpid = rpid;
            this.message = message;
        }
    }
}
