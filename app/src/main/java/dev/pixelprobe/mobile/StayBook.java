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
    private final List<Stay> stays = new ArrayList<>();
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
            for (Stay stay : book.stays) ids.add(stay.route().id());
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
            stays.add(new Stay(route, row.getString("guest"), row.getString("number"), row.getInt("people"), row.getInt("bags")));
        }
    }
    List<Stay> entries() { return new ArrayList<>(stays); }
    int selected() {
        String id = disk.getString("selected", "");
        for (int i=0; i<stays.size(); i++) if (stays.get(i).route().id().equals(id)) return i;
        return 0;
    }
    void select(Stay stay) { disk.edit().putString("selected", stay.route().id()).apply(); }

    boolean save(Stay stay) throws JSONException {
        var next = new ArrayList<>(stays);
        int index = 0;
        while (index < next.size() && !next.get(index).route().id().equals(stay.route().id())) index++;
        if (index == next.size()) next.add(stay); else next.set(index, stay);
        return persist(next, stays.isEmpty() ? stay.route().id() : stays.get(selected()).route().id(), disk.edit());
    }
    boolean delete(Stay stay) throws JSONException {
        var next = new ArrayList<>(stays);
        if (!next.remove(stay)) return false;
        String selectedId = stays.get(selected()).route().id();
        if (selectedId.equals(stay.route().id())) selectedId = next.isEmpty() ? "" : next.get(0).route().id();
        var changes = disk.edit();
        CallReports.removeStay(disk, changes, stay.route());
        return persist(next, selectedId, changes);
    }

    private boolean persist(List<Stay> next, String selection, SharedPreferences.Editor changes) throws JSONException {
        var rows = new JSONArray();
        for (Stay item : next) {
            var r = item.route();
            rows.put(new JSONObject().put("id", r.id()).put("hotel", r.hotel()).put("phone", r.phone())
                    .put("stop", r.stop()).put("guest", item.guest()).put("number", item.number())
                    .put("people", item.people()).put("bags", item.bags()));
        }
        if (!changes.putString("stays", rows.toString()).putString("selected", selection).commit()) return false;
        stays.clear();
        stays.addAll(next);
        return true;
    }
}
