package dev.pixelprobe.mobile;

import android.content.Context;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;

final class ArrivalRoutes {
    static List<ArrivalRoute> load(Context context) throws java.io.IOException, JSONException {
        try (var in = new BufferedReader(new InputStreamReader(
                context.getAssets().open("arrival-routes.json"), StandardCharsets.UTF_8))) {
            var rows = new JSONArray(in.lines().collect(java.util.stream.Collectors.joining("\n")));
            List<ArrivalRoute> routes = new ArrayList<>();
            var ids = new HashSet<String>();
            for (int i = 0; i < rows.length(); i++) {
                var row = rows.getJSONObject(i);
                var route = new ArrivalRoute(row.getString("id"), row.getString("hotel"),
                        row.getString("phone"), row.getString("stop"));
                if (!ids.add(route.id())) throw new JSONException("Duplicate route ID");
                routes.add(route);
            }
            if (routes.isEmpty()) throw new JSONException("Missing arrival routes");
            return java.util.Collections.unmodifiableList(routes);
        }
    }
}
