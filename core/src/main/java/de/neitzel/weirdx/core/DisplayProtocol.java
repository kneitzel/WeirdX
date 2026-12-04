package de.neitzel.weirdx.core;

/** Big-endian parent/helper pipe protocol and the admission limits of one pilot display. */
public final class DisplayProtocol {
    /** WX plus protocol version 2. Sent with the cookie and echoed when ready. */
    public static final int VERSION = 0x57580002;

    /** Same frame format with one native stage per managed X window. */
    public static final int ROOTLESS_VERSION = 0x57580003;

    /** Channel slots numbered from one, each owning a disjoint XID range. */
    public static final int CLIENTS = 8;

    /** Maximum simultaneous unverified setup streams. */
    public static final int SETUPS = 2;

    /** Advertised X11 maximum request size in four-byte units. */
    public static final int REQUEST_UNITS = 16384;

    /** Largest padded frame accepted in either direction. */
    public static final int FRAME_BYTES = REQUEST_UNITS * 4;

    /** Maximum duration of an incomplete setup or frame, or a stalled reply. */
    public static final int TIMEOUT_SECONDS = 5;

    /** Types precede the channel number and signed four-byte payload length. */
    public static final int OPEN = 1, REQUEST = 2, CLOSE = 3, EVENTS = 4;

    /** A negative reply length signals rejection of this particular channel. */
    public static final int REJECTED = -1;

    private DisplayProtocol() {}
}
