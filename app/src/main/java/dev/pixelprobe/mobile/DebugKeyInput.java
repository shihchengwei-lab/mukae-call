package dev.pixelprobe.mobile;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Optional one-use setup for a local debug build. Nothing is written to a credential file. */
final class DebugKeyInput {
    private DebugKeyInput() {}

    static File pendingPipe(Context context) {
        if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) return null;
        File pipe = new File(context.getFilesDir(), "pixel-key.pipe");
        try {
            return OsConstants.S_ISFIFO(Os.lstat(pipe.getAbsolutePath()).st_mode) ? pipe : null;
        } catch (Exception absent) {
            return null;
        }
    }

    static String receive(File pipe) throws Exception {
        String path = pipe.getAbsolutePath();
        byte[] buffer = new byte[512];
        FileDescriptor stream = Os.open(path, OsConstants.O_RDWR | OsConstants.O_NONBLOCK | OsConstants.O_NOFOLLOW, 0);
        try {
            if (!OsConstants.S_ISFIFO(Os.fstat(stream).st_mode)) throw new IOException("Expected a private pipe");
            StructPollfd event = new StructPollfd();
            event.fd = stream;
            event.events = (short) OsConstants.POLLIN;
            long deadline = SystemClock.elapsedRealtime() + 30000;
            ByteArrayOutputStream key = new ByteArrayOutputStream(180);
            while (key.size() <= 300) {
                long remaining = deadline - SystemClock.elapsedRealtime();
                if (remaining <= 0 || Os.poll(new StructPollfd[]{event}, (int) remaining) == 0) break;
                int count = Os.read(stream, buffer, 0, buffer.length);
                for (int i = 0; i < count; i++) {
                    if (buffer[i] == '\n') {
                        String result = key.toString(StandardCharsets.US_ASCII.name()).trim();
                        if (PickupForm.validKey(result)) return result;
                        throw new IOException("Invalid key");
                    }
                    if (key.size() >= 300) throw new IOException("Invalid key length");
                    key.write(buffer[i]);
                }
            }
            throw new IOException("One-use key setup did not finish");
        } finally {
            Arrays.fill(buffer, (byte) 0);
            try { Os.close(stream); }
            finally { java.nio.file.Files.deleteIfExists(pipe.toPath()); }
        }
    }
}
