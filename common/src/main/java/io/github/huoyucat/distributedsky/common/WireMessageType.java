package io.github.huoyucat.distributedsky.common;

public enum WireMessageType {
    HELLO,
    HELLO_ACK,
    HEARTBEAT,
    LEASE_GRANT,
    LEASE_RENEW,
    SNAPSHOT,
    TICK_REQUEST,
    TICK_RESULT,
    FRAME_ACK,
    PLAYER_TRANSFER_REQUEST,
    PLAYER_TRANSFER_ACK,
    PAUSE,
    ERROR
}
