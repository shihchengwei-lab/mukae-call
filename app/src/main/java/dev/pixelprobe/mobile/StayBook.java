package dev.pixelprobe.mobile;

import android.content.SharedPreferences;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only saved stays can be selected for an arrival call. */
final class StayBook {
    private final SharedPreferences disk;
    /** Every saved stay, in the order saved. Only the complete ones can be called. */
    private final List<SavedStay> stays = new ArrayList<>();
    static StayBook open(android.content.Context context) throws JSONException {
        var disk = context.getSharedPreferences("live_result", android.content.Context.MODE_PRIVATE);
        var old = context.getSharedPreferences("private_stays", android.content.Context.MODE_PRIVATE);
        String previous = old.getString("stays", null);
        if (previous != null) {
            if (disk.getString("stays", null) == null && !disk.edit().putString("stays", previous)
                    .putString("selected", old.getString("selected", "")).commit())
                throw new JSONException("Could not migrate stays");
            if (!old.edit().remove("stays").remove("selected").commit()) throw new JSONException("Could not finish migration");
        }
        var book = new StayBook(disk);
        if (disk.getString("stays", null) != null) {
            var ids = new java.util.HashSet<String>();
            for (SavedStay stay : book.stays) ids.add(stay.route().id());
            if (!CallReports.cleanDeletedStays(disk, ids)) throw new JSONException("Could not clean deleted stay reports");
        }
        return book;
    }

    StayBook(SharedPreferences disk) throws JSONException {
        this.disk = disk;
        var saved = new JSONArray(disk.getString("stays", "[]"));
        for (int i = 0; i < saved.length(); i++) {
            var row = saved.getJSONObject(i);
            var route = new ArrivalRoute(row.getString("id"), row.getString("hotel"), row.getString("phone"), row.getString("stop"));
            // Stays saved before the Latin spelling was asked for load without one, to be edited.
            GuestRomaji romaji = row.has("romaji") ? GuestRomaji.parse(row.getString("romaji")) : null;
            String guest = row.getString("guest"), number = row.getString("number");
            int people = row.getInt("people"), bags = row.getInt("bags");
            stays.add(romaji == null ? new StayWithoutRomaji(route, guest, number, people, bags)
                    : new Stay(route, guest, romaji, number, people, bags));
        }
    }
    /** The stays that can be called. */
    List<Stay> entries() {
        var complete = new ArrayList<Stay>();
        for (SavedStay stay : stays) if (stay instanceof Stay ready) complete.add(ready);
        return complete;
    }
    /** Every saved stay, for editing and deleting. */
    List<SavedStay> all() { return new ArrayList<>(stays); }
    int missingRomaji() { return stays.size() - entries().size(); }
    int selected() {
        String id = selectedId();
        var complete = entries();
        for (int i=0; i<complete.size(); i++) if (complete.get(i).route().id().equals(id)) return i;
        return 0;
    }
    /** The selected stay's id when it can be called, otherwise empty. */
    private String selectedId() {
        String id = disk.getString("selected", "");
        for (Stay stay : entries()) if (stay.route().id().equals(id)) return id;
        return "";
    }
    void select(Stay stay) { disk.edit().putString("selected", stay.route().id()).apply(); }

    boolean save(Stay stay) throws JSONException {
        var next = new ArrayList<SavedStay>(stays);
        int index = 0;
        while (index < next.size() && !next.get(index).route().id().equals(stay.route().id())) index++;
        if (index == next.size()) next.add(stay); else next.set(index, stay);
        String selection = selectedId();
        return persist(next, selection.isEmpty() ? stay.route().id() : selection, disk.edit());
    }
    boolean delete(SavedStay stay) throws JSONException {
        var next = new ArrayList<SavedStay>(stays);
        if (!next.remove(stay)) return false;
        String selectedId = selectedId();
        if (selectedId.isEmpty() || selectedId.equals(stay.route().id())) {
            selectedId = "";
            for (SavedStay left : next) if (left instanceof Stay) { selectedId = left.route().id(); break; }
        }
        var changes = disk.edit();
        CallReports.removeStay(disk, changes, stay.route());
        return persist(next, selectedId, changes);
    }

    private boolean persist(List<SavedStay> next, String selection, SharedPreferences.Editor changes) throws JSONException {
        var rows = new JSONArray();
        for (SavedStay item : next) {
            var r = item.route();
            var row = new JSONObject().put("id", r.id()).put("hotel", r.hotel()).put("phone", r.phone())
                    .put("stop", r.stop()).put("guest", item.guest()).put("number", item.number())
                    .put("people", item.people()).put("bags", item.bags());
            if (item instanceof Stay ready) row.put("romaji", ready.romaji().text());
            rows.put(row);
        }
        if (!changes.putString("stays", rows.toString()).putString("selected", selection).commit()) return false;
        stays.clear();
        stays.addAll(next);
        return true;
    }
}
