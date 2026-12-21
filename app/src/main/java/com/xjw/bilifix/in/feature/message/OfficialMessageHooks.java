package com.xjw.bilifix.in.feature.message;

import com.xjw.bilifix.in.core.HookApi;
import com.xjw.bilifix.in.core.MossHookHub;
import com.xjw.bilifix.in.core.ProtoWire;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicInteger;

import io.github.libxposed.api.XposedInterface;

/** Requests the domestic list so official chat links and local history use the same talker ID. */
public final class OfficialMessageHooks {
    private static final String SESSIONS = "bilibili.app.im.v1.im/";
    private static final String GATEWAY = "bilibili.im.gateway.interface.v1.ImGatewayApi/";
    private static final String LEGACY = "bilibili.im.interface.v1.ImInterface/";
    private static final String DEVICE_HEADER = "x-bili-device-bin";

    private final HookApi module;
    private final ClassLoader classLoader;
    private final MossHookHub mossHub;

    public OfficialMessageHooks(HookApi module, ClassLoader classLoader, MossHookHub mossHub) {
        this.module = module;
        this.classLoader = classLoader;
        this.mossHub = mossHub;
    }

    public void install() throws Throwable {
        Class<?> device = module.load(classLoader, "com.bapis.bilibili.metadata.device.Device");
        Class<?> builder = module.load(classLoader, "com.bapis.bilibili.metadata.device.Device$b");
        Method parse = module.publicMethod(device, "parseFrom", byte[].class);
        Method toBuilder = module.publicMethod(device, "toBuilder");
        Method setMobiApp = module.publicMethod(builder, "setMobiApp", String.class);
        Method build = module.publicMethod(builder, "build");
        Method toBytes = module.publicMethod(device, "toByteArray");

        // Keep the white client's build for the private-chat schema. Detail RPCs reject
        // the domestic device identity, but accept the talker IDs returned by this list.
        mossHub.addOutgoingHeaderRewriter(module::isOfficialMessageFixEnabled,
                OfficialMessageHooks::isSessionList, (source, headers) -> {
                    byte[] bytes = headers.binary(DEVICE_HEADER);
                    if (bytes == null) {
                        return;
                    }
                    Object original = module.invoke(parse, null, bytes);
                    Object copy = module.invoke(toBuilder, original);
                    module.invoke(setMobiApp, copy, "android");
                    Object updated = module.invoke(build, copy);
                    headers.binary(DEVICE_HEADER, (byte[]) module.invoke(toBytes, updated));
                    if (module.isVerboseLoggingEnabled()) {
                        module.debug("Official message list: " + source + " mobi_app=android");
                    }
                });
        module.installGroup("legacy IM session lists", this::installLegacyLists);
    }

    private static boolean isSessionList(String value) {
        if (!value.contains(".im.")) {
            return false;
        }
        int scheme = value.indexOf("://");
        String rpc = scheme < 0 ? value : value.substring(value.indexOf('/', scheme + 3) + 1);
        return switch (rpc) {
            case SESSIONS + "SessionMain", SESSIONS + "SessionListUpdate",
                    GATEWAY + "GetSessions", GATEWAY + "NewSessions" -> true;
            default -> false;
        };
    }

    // The old list UI can still select ImInterface instead of ImGatewayApi. Both return
    // RspSessions, but only the gateway accepts the domestic list identity.
    private void installLegacyLists() throws Throwable {
        String pkg = "com.bapis.bilibili.im.gateway.interfaces.v1.";
        Class<?> gateway = module.load(classLoader, pkg + "t");
        Method getDescriptor = module.declaredMethod(gateway, "getGetSessionsMethod");
        Method updateDescriptor = module.declaredMethod(gateway, "getNewSessionsMethod");
        Method parseGet = module.declaredMethod(module.load(classLoader, pkg + "ReqGetSessions"),
                "parseFrom", byte[].class);
        Method parseUpdates = module.declaredMethod(module.load(classLoader, pkg + "ReqNewSessions"),
                "parseFrom", byte[].class);
        Method toBytes = module.publicMethod(
                module.load(classLoader, "com.google.protobuf.GeneratedMessageLite"), "toByteArray");

        mossHub.addUnaryCallScope(new MossHookHub.UnaryCallScope() {
            private final AtomicInteger failures = new AtomicInteger();

            @Override
            public boolean matches(String name) {
                return module.isOfficialMessageFixEnabled()
                        && (name.equals(LEGACY + "GetSessions")
                                || name.equals(LEGACY + "NewSessions"));
            }

            @Override
            public Object around(String name, XposedInterface.Chain chain, Object[] args,
                    MossHookHub.Next next) throws Throwable {
                Object[] routed = args == null ? chain.getArgs().toArray() : args.clone();
                try {
                    boolean incremental = name.equals(LEGACY + "NewSessions");
                    byte[] request = (byte[]) module.invoke(toBytes, routed[1]);
                    routed[0] = module.invoke(incremental ? updateDescriptor : getDescriptor, null);
                    routed[1] = module.invoke(incremental ? parseUpdates : parseGet, null,
                            gatewayRequest(request, incremental));
                } catch (Throwable error) {
                    if (HookApi.shouldSample(failures.incrementAndGet(), 3, 50)) {
                        module.warn("Legacy IM list kept: " + error.getClass().getSimpleName());
                    }
                    return next.proceed(args);
                }
                return next.proceed(routed);
            }
        });
    }

    private static byte[] gatewayRequest(byte[] request, boolean incremental) {
        ProtoWire.Reader reader = new ProtoWire.Reader(request);
        ByteArrayOutputStream output = new ByteArrayOutputStream(request.length);
        int sidsField = incremental ? 5 : 10;
        while (reader.hasRemaining()) {
            int tag = reader.readTag();
            int field = tag >>> 3;
            int type = tag & 7;
            // NewSessions: sids 5 -> 6. GetSessions: sids 10 -> 11, ai_uid 11 -> 12.
            if (field == sidsField || (!incremental && field == 11)) {
                field++;
            }
            if (type == ProtoWire.VARINT) {
                ProtoWire.writeTag(output, field, type);
                ProtoWire.writeVarint(output, reader.readVarint());
            } else if (type == ProtoWire.LENGTH_DELIMITED) {
                ProtoWire.writeBytesField(output, field, reader.readBytes());
            } else {
                throw new IllegalArgumentException("Unexpected IM list field type " + type);
            }
        }
        return output.toByteArray();
    }
}
