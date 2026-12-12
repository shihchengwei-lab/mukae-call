package dev.pixelprobe.mobile;

/** The phone's answer to one request to press keys. */
interface IKeysPressed {
    oneway void pressed(String outcome);
}
