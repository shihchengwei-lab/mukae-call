package dev.pixelprobe.mobile;

/** The app process accepts at most one durable report for the current call. */
final class PickupResultStore {
    enum Save { STORED, SAME, STALE, REJECTED, UNCERTAIN }

    interface Disk {
        boolean begin(String run);
        boolean write(String report);
    }

    private final Disk disk;
    private String run;
    private String report;
    private boolean uncertain;

    PickupResultStore(Disk disk, String savedRun, String savedReport) {
        this.disk = disk;
        run = savedRun;
        report = savedReport;
    }

    synchronized boolean begin(String nextRun) {
        run = nextRun;
        report = null;
        uncertain = !disk.begin(nextRun);
        return !uncertain;
    }

    synchronized Save save(String attempt, String text) {
        if (!attempt.equals(run)) return Save.STALE;
        if (uncertain) return Save.UNCERTAIN;
        if (text == null || text.isBlank()) return Save.REJECTED;
        if (report != null) return report.equals(text) ? Save.SAME : Save.REJECTED;
        if (!disk.write(text)) {
            uncertain = true;
            return Save.UNCERTAIN;
        }
        report = text;
        return Save.STORED;
    }

    synchronized String report() {
        if (uncertain) return PickupConversation.PendingReason.SAVE_UNCERTAIN.report();
        return report == null ? "" : report;
    }

    synchronized void writeStatus(Runnable write) {
        // SharedPreferences may already expose failed writes in memory. A status edit could flush them.
        if (!uncertain) write.run();
    }
}
