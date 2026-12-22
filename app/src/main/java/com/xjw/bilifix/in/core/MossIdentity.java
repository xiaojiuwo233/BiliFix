package com.xjw.bilifix.in.core;

/** The Moss headers that tell the server which client is asking, and the fields inside them. */
public final class MossIdentity {
    /** {@code bilibili.metadata.Metadata} */
    public static final String METADATA = "x-bili-metadata-bin";
    public static final int METADATA_ACCESS_KEY = 1;
    public static final int METADATA_MOBI_APP = 2;
    public static final int METADATA_BUILD = 4;
    public static final int METADATA_CHANNEL = 5;

    /** {@code bilibili.metadata.device.Device} */
    public static final String DEVICE = "x-bili-device-bin";
    public static final int DEVICE_APP_ID = 1;
    public static final int DEVICE_BUILD = 2;
    public static final int DEVICE_MOBI_APP = 4;
    public static final int DEVICE_CHANNEL = 7;
    public static final int DEVICE_VERSION_NAME = 13;

    /** {@code bilibili.metadata.fawkes.FawkesReq} */
    public static final String FAWKES = "x-bili-fawkes-req-bin";
    public static final int FAWKES_APPKEY = 1;

    // The server sends Opus cards from build 9000000 on.
    private static final int MODERN_BUILD = 9060400;
    private static final String MODERN_VERSION = "6.2.6";

    /** Presents the request as a newer international client; everything else stays the host's. */
    public static void useModernVersion(MossTransportHooks.Headers headers) throws Throwable {
        headers.patch(METADATA, METADATA_BUILD, MODERN_BUILD);
        headers.patch(DEVICE, DEVICE_BUILD, MODERN_BUILD, DEVICE_VERSION_NAME, MODERN_VERSION);
    }

    private MossIdentity() {
    }
}
