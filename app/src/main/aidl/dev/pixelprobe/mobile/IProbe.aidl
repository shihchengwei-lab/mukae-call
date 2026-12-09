package dev.pixelprobe.mobile;

import dev.pixelprobe.mobile.ILiveResult;

interface IProbe {
    void destroy() = 16777114;
    boolean start(String mode, boolean consent, IBinder owner) = 1;
    void stop() = 2;
    String snapshot() = 3;
    int liveProgress() = 7;
    boolean startLive(String apiKey, in byte[] opening, in byte[] notice, String bookingNumber, String stop, IBinder owner, ILiveResult result) = 6;
}
