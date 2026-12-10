package dev.pixelprobe.mobile;

import android.content.SharedPreferences;

/** Private call reports. Only the active attempt can write; the form reads by route and mode. */
final class CallReports {
    private final SharedPreferences disk;
    private String scope;
    private PickupResultStore current;

    CallReports(SharedPreferences disk) {
        this.disk = disk;
        scope = disk.getString("active_scope", "");
        String run = disk.getString("active_run", "");
        current = slot(run, scope, "");
    }

    static String scope(ArrivalRoute route, boolean simulated) {
        return (simulated ? "simulation/" : "sim-call/") + route.id();
    }

    synchronized boolean begin(String run, ArrivalRoute route, boolean simulated) {
        scope = scope(route, simulated);
        current = slot(run, scope, route.hotel());
        return current.begin(run);
    }

    private PickupResultStore slot(String run, String routeScope, String hotel) {
        return new PickupResultStore(new PickupResultStore.Disk() {
            public boolean begin(String id) {
                return disk.edit().putString("active_scope", routeScope).putString("active_run", id)
                        .putString("latest/" + routeScope, id).putString("scope/" + id, routeScope)
                        .putString("previous/" + id, disk.getString("latest/" + routeScope, ""))
                        .putString("time/" + id, Long.toString(System.currentTimeMillis()))
                        .putString("hotel/" + id, hotel).putString("call_status", "").commit();
            }
            public boolean write(String report) {
                return disk.edit().putString("report/" + run, report).putString("place_format/" + run, "1").commit();
            }
        }, run, disk.getString("report/" + run, null));
    }

    synchronized PickupResultStore.Save save(String run, String text) { return current.save(run, text); }
    String currentReport() { return current.report(); }
    boolean selected(String selectedScope) { return scope.equals(selectedScope); }

    String report(String selectedScope) {
        if (selected(selectedScope)) return current.report();
        String run = disk.getString("latest/" + selectedScope, "");
        return disk.getString("report/" + run, "");
    }

    String hotel(String selectedScope) {
        return disk.getString("hotel/" + disk.getString("latest/" + selectedScope, ""), "");
    }

    String latest(String routeScope) { return disk.getString("latest/" + routeScope, ""); }

    private String entry(String run, String label, String mode, String text) {
        String stamp = disk.getString("time/" + run, "");
        String when = stamp.isEmpty() ? "時間未記錄" : new java.text.SimpleDateFormat(
                "yyyy/MM/dd HH:mm:ss", java.util.Locale.TAIWAN).format(new java.util.Date(Long.parseLong(stamp)));
        if ("實撥".equals(mode) && !text.isBlank() && disk.getString("place_format/" + run, "").isEmpty())
            label += "（舊版回報，集合指示請另行確認）";
        return label + " · " + mode + " · " + when + "\n" + disk.getString("hotel/" + run, "")
                + "\n" + (text.isBlank() ? "尚未取得回報。" : text);
    }

    String history(String routeScope) {
        var lines = new java.util.ArrayList<String>();
        var seen = new java.util.HashSet<String>();
        String run = latest(routeScope);
        String mode = routeScope.startsWith("simulation/") ? "模擬" : "實撥";
        while (!run.isEmpty() && seen.add(run) && routeScope.equals(disk.getString("scope/" + run, ""))) {
            String title = lines.isEmpty() ? "最近一次"
                    : lines.size() == 1 ? "上一次" : "較早紀錄";
            String text = lines.isEmpty() ? report(routeScope) : disk.getString("report/" + run, "");
            lines.add(entry(run, title, mode, text));
            run = disk.getString("previous/" + run, "");
        }
        // Older releases only indexed the latest call; do not invent times or order.
        for (var item : disk.getAll().entrySet()) {
            if (item.getKey().startsWith("scope/") && routeScope.equals(item.getValue())) {
                String old = item.getKey().substring(6);
                if (seen.add(old)) lines.add(entry(old, "舊版紀錄", mode, disk.getString("report/" + old, "")));
            }
        }
        return String.join("\n\n", lines);
    }

    static void removeStay(SharedPreferences disk, SharedPreferences.Editor changes, ArrivalRoute route) {
        removeScope(disk, changes, scope(route, true));
        removeScope(disk, changes, scope(route, false));
    }

    static boolean cleanDeletedStays(SharedPreferences disk, java.util.Set<String> savedIds) {
        var removed = new java.util.HashSet<String>();
        for (var field : disk.getAll().entrySet()) {
            String key = field.getKey();
            String owner;
            if (key.startsWith("latest/")) owner = key.substring(7);
            else if ((key.startsWith("scope/") || key.equals("active_scope") || key.equals("status_scope"))
                    && field.getValue() instanceof String value) owner = value;
            else continue;
            if ((owner.startsWith("simulation/") || owner.startsWith("sim-call/"))
                    && !savedIds.contains(owner.substring(owner.indexOf('/') + 1))) removed.add(owner);
        }
        if (removed.isEmpty()) return true;
        var changes = disk.edit();
        for (String owner : removed) removeScope(disk, changes, owner);
        return changes.commit();
    }

    private static void removeScope(SharedPreferences disk, SharedPreferences.Editor changes, String scope) {
        changes.remove("latest/" + scope);
        for (var field : disk.getAll().entrySet()) {
            if (!field.getKey().startsWith("scope/") || !scope.equals(field.getValue())) continue;
            String run = field.getKey().substring(6);
            for (String prefix : new String[]{"scope/", "previous/", "report/", "time/", "hotel/", "place_format/"})
                changes.remove(prefix + run);
        }
        if (scope.equals(disk.getString("active_scope", ""))) changes.remove("active_scope").remove("active_run");
        if (scope.equals(disk.getString("status_scope", ""))) changes.remove("status_scope").remove("call_status");
    }
}
