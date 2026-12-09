package dev.pixelprobe.mobile;

import java.io.IOException;

/** Keeps the first finished report until the existing delivery or final fallback acknowledges it. */
final class PickupReportDelivery {
    @FunctionalInterface
    interface Sender {
        void deliver(String report) throws IOException;
    }

    private final Sender sender;
    private String original;
    private boolean delivered;

    PickupReportDelivery(Sender sender) {
        this.sender = sender;
    }

    synchronized boolean save(String report) throws IOException {
        if (delivered) return false;
        if (original == null) original = java.util.Objects.requireNonNull(report);
        sender.deliver(original);
        delivered = true;
        return true;
    }
}
