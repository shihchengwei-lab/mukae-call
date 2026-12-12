package dev.pixelprobe.mobile;

import dev.pixelprobe.mobile.IKeysPressed;

interface ILiveResult {
    void deliver(String result);

    /** Asks the phone to press keys in the connected call. The answer comes back through done. */
    oneway void pressKeys(String keys, IKeysPressed done);
}
