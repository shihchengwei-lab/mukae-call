package dev.pixelprobe.mobile;

import android.app.Activity;
import android.widget.*;
import org.json.JSONObject;
import java.util.ArrayList;

public final class PickupFormRequestTest {
    static <T> T field(PickupForm form, String name, Class<T> type) throws Exception {
        var member = PickupForm.class.getDeclaredField(name);
        member.setAccessible(true);
        return type.cast(member.get(form));
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static String simulate(PickupForm.Ready sim, String expectedPhone) {
        var events = new java.util.ArrayDeque<Runnable>();
        var reports = new ArrayList<String>();
        class SimPhone implements PickupCallFlow.Port {
            final PickupCallFlow flow = new PickupCallFlow("arrival", this);
            public void dial(String run, String phone) {
                check(phone.equals(expectedPhone), "Wrong destination");
                ArrivalSimulation.simulateDial(flow, run, (ms, event) -> events.add(event));
            }
            public void startAgent(String run) {
                reports.add(ArrivalSimulation.report(sim.stay().route()));
                flow.ended(run);
            }
            public void status(String status) {}
            public void stopAgent(String run) {}
            public void result(String report) {}
        }
        var call = new SimPhone();
        call.flow.start(sim.stay().route().phone());
        events.remove().run();
        check(reports.isEmpty(), "Spoke while ringing");
        events.remove().run();
        check(call.flow.state() == PickupCallFlow.State.ENDED && reports.size() == 1
                && reports.get(0).contains(sim.stay().route().stop()) && reports.get(0).contains("未告知等候時間"),
                "Arrival call failed without ETA");
        return reports.get(0);
    }

    public static void main(String[] args) throws Exception {
        var activity = new Activity();
        check(ArrivalRoutes.load(activity).size() == 1, "Fictional route shipped in public assets");

        var spoken = new ArrayList<String>();
        var requests = new ArrayList<PickupForm.Ready>();
        var form = new PickupForm(activity, new LinearLayout(), new LinearLayout(), new LinearLayout(), () -> {}, (name, task) -> task.run(),
                new PickupForm.OpeningAudio() {
            public byte[] opening(OpenAiApi api, String key, JSONObject trip, String line) throws Exception {
                check(trip.getString("booking_number").equals("M-0702"), "Wrong reservation for verification");
                spoken.add(line);
                return new byte[320];
            }
            public byte[] notice(OpenAiApi api, String key) { return new byte[320]; }
        });
        var guest = field(form, "bookingName", EditText.class);
        var number = field(form, "bookingNumber", EditText.class);
        var people = field(form, "partySize", Spinner.class);
        var bags = field(form, "luggage", Spinner.class);
        field(form, "add", Button.class).performClick();
        field(form, "example", Button.class).performClick();
        guest.setText("山田テスト");
        number.setText("M-0701");
        people.setSelection(2);
        check(!form.canStart(), "Unselected bags became zero");
        bags.setSelection(1);
        number.setText("   ");
        check(!form.canStart(), "Missing reservation allowed");
        number.setText("M-0701");
        guest.setText("");
        check(!form.canStart(), "Missing guest allowed");
        guest.setText("山田テスト");
        field(form, "save", Button.class).performClick();
        form.prepareArrival(requests::add);
        var sim = requests.get(0);
        String text = field(form, "status", TextView.class).getText().toString();
        for (byte[] invalid : new byte[][] {null, {}, {0}, new byte[ConsentAudio.MAX_BYTES + 2]}) {
            try {
                new PickupForm.Live(sim.stay(), "sk-" + "x".repeat(20), new byte[2], invalid);
                throw new AssertionError("Incomplete notice allowed");
            } catch (IllegalArgumentException expected) {}
        }
        try {
            new PickupForm.Live(sim.stay(), "sk-" + "x".repeat(20), null, new byte[2]);
            throw new AssertionError("Missing opening allowed");
        } catch (IllegalArgumentException expected) {}
        check(sim.simulated() && sim.stay().route().phone().equals("+81555622111") && spoken.isEmpty(), "Simulation reached speech service");
        check(text.contains("富士山山中湖（ホテルマウント富士入口）") && text.contains("到着しました")
                && text.contains("山田テスト") && text.contains("0、7、0、1") && text.contains("2名")
                && text.contains("荷物はありません"), "Incorrect arrival notice");
        var emptyPlace = new PickupConversation.Place("", "", null, null, "", "");
        for (PickupConversation.Timing timing : new PickupConversation.Timing[]{
                PickupConversation.UnspecifiedTime.UNKNOWN, new PickupConversation.ArrivalDelay(8)}) {
            var dialogue = new PickupConversation(sim.stay().number(), sim.stay().route().place());
            var reply = new PickupConversation.Arrangement(emptyPlace, PickupConversation.Kind.PICKUP, timing, "", "");
            var speech = dialogue.advance(new PickupConversation.Details(reply));
            check(speech instanceof PickupConversation.Readback readback && readback.line().contains(sim.stay().route().stop())
                    && !readback.line().contains("いつ") && dialogue.result().startsWith("待確認"),
                    "Asked for an ETA or confirmed before acknowledgment");
            int version = dialogue.readbackVersion();
            dialogue.readbackPlayed(version);
            dialogue.pressTwo(version);
            check(dialogue.result().contains(timing instanceof PickupConversation.ArrivalDelay
                    ? "8 分鐘後抵達" : "未告知等候時間"), "Incorrect optional ETA");
        }
        var booking = form.booking();
        var contact = new PickupContact(booking);
        String confirmed = "已確認在原站牌接送";
        contact.savedReport(confirmed);
        var original = sim.stay().route();
        var moved = new ArrivalRoute(original.id(), original.hotel(), original.phone(), "另一個站牌");
        check(contact.matches(booking) && !contact.matches(new PickupContact.Booking(
                new Stay(moved, sim.stay().guest(), sim.stay().number(), sim.stay().people(), sim.stay().bags()), true))
                && !contact.matches(new PickupContact.Booking(sim.stay(), false)), "Stale booking or mode matched");
        check(!contact.missingDisconnect() && contact.requestHangup() && contact.missingDisconnect(), "Bad hangup transitions");
        check(contact.message().contains(confirmed) && contact.message().contains("請查看電話畫面")
                && !contact.requestHangup(), "Timeout hid the pickup or retried hangup");
        check(contact.disconnected() && contact.message().equals(confirmed) && !contact.missingDisconnect(),
                "Late disconnect failed to clear only the phone warning");
        var simCall = new PickupContact(new PickupContact.Booking(sim.stay(), false));
        simCall.progress("等候接聽");
        var wrongForm = new PickupContact.Booking(new Stay(moved, "Another", "R-1", 1, 0), true);
        for (PickupContact.Booking formAfterRecreation : new PickupContact.Booking[]{wrongForm, null}) {
            var screen = PickupContact.Home.resolve(simCall, formAfterRecreation);
            check(screen instanceof PickupContact.Home.OnCall live && live.contact() == simCall
                    && screen.booking().stay().equals(sim.stay()) && !screen.booking().simulated(),
                    "Recreated form replaced active SIM call");
        }
        simCall.savedReport(confirmed);
        simCall.requestHangup();
        simCall.missingDisconnect();
        var resumed = (PickupContact.Home.OnCall) PickupContact.Home.resolve(simCall, wrongForm);
        check(resumed.contact().message().contains(confirmed) && resumed.contact().message().contains("請查看電話畫面"),
                "Recreation hid a live SIM hangup warning");
        check(PickupContact.Home.resolve(null, wrongForm) instanceof PickupContact.Home.Idle idle
                && idle.booking().equals(wrongForm), "Idle screen failed to return to the form");
        String firstReport = simulate(sim, "+81555622111");
        var disk = activity.getSharedPreferences("live_result", Activity.MODE_PRIVATE);
        var archive = new CallReports(disk);
        check(archive.begin("A", sim.stay().route(), true)
                && archive.save("A", firstReport) == PickupResultStore.Save.STORED, "First call not saved");
        var routes = field(form, "routePicker", Spinner.class);
        field(form, "add", Button.class).performClick();
        field(form, "hotel", EditText.class).setText("架空旅館");
        field(form, "phone", EditText.class).setText("+81100000001");
        field(form, "stop", EditText.class).setText("架空湖東口");
        check(!form.canStart() && guest.getText().length()==0 && number.getText().length()==0
                && bags.getSelectedItemPosition()==0 && people.getSelectedItemPosition()==0
                && field(form, "status", TextView.class).getText().length()==0, "Previous stay leaked");
        guest.setText("架空花子");
        number.setText("Z-9902");
        people.setSelection(4);
        bags.setSelection(4);
        field(form, "save", Button.class).performClick();
        check(form.route().equals(sim.stay().route()) && !form.managedRoute().equals(form.route()), "Creating B changed home A");
        routes.setSelection(1);
        form.prepareArrival(requests::add);
        var other = requests.get(1).stay();
        String otherText = field(form, "status", TextView.class).getText().toString();
        check(other.route().phone().equals("+81100000001") && otherText.contains("架空湖東口")
                && otherText.contains("架空花子") && otherText.contains("9、9、0、2") && otherText.contains("4名")
                && otherText.contains("3個") && !otherText.contains(sim.stay().guest())
                && !otherText.contains(sim.stay().route().stop()), "Wrong second arrival notice");
        String scopeA = CallReports.scope(sim.stay().route(), true);
        String scopeB = CallReports.scope(other.route(), true);
        String secondReport = simulate(requests.get(1), "+81100000001");
        check(archive.begin("B", other.route(), true) && archive.report(scopeB).isEmpty()
                && archive.save("A", "late") == PickupResultStore.Save.STALE
                && archive.save("B", secondReport) == PickupResultStore.Save.STORED
                && secondReport.contains("架空湖東口") && !secondReport.contains(sim.stay().route().stop()),
                "Reports crossed calls");
        routes.setSelection(0);
        var restored = new CallReports(disk);
        check(form.route().equals(sim.stay().route()) && form.canStart()
                && restored.report(scopeA).equals(firstReport) && restored.report(scopeB).equals(secondReport)
                && restored.report(CallReports.scope(other.route(), false)).isEmpty(), "Reports lost on switching or restart");
        field(form, "simulation", CheckBox.class).setChecked(false);
        field(form, "key", EditText.class).setText("sk-000000000000000000000000");
        var reopened = new PickupForm(activity, new LinearLayout(), new LinearLayout(), new LinearLayout(), () -> {});
        check(!reopened.simulated() && !field(reopened,"simulation",CheckBox.class).isChecked()
                && reopened.apiKey().isEmpty() && !reopened.canStart(), "Reopening lost SIM mode or reused the secret");
        reopened.prepareArrival(ignored -> { throw new AssertionError("Missing key started a call"); });
        var manager = field(form, "managerPicker", Spinner.class);
        manager.setSelection(0);
        field(form, "edit", Button.class).performClick();
        guest.setText("見本花子");
        number.setText("M-0702");
        people.setSelection(3);
        bags.setSelection(3);
        field(form, "save", Button.class).performClick();
        form.prepareArrival(requests::add);
        form.prepareArrival(requests::add);
        activity.ui.remove(0).run();
        check(requests.size()==3 && !requests.get(2).simulated() && spoken.size()==1
                && spoken.get(0).contains("見本花子") && spoken.get(0).contains("3名")
                && spoken.get(0).contains("荷物は2個"), "Edited data or duplicate submit");
        manager.setSelection(1);
        check(form.managedRoute().equals(other.route()) && form.route().equals(sim.stay().route()), "Settings selection changed home");
        check(!form.deleteManaged(sim.stay().route().id()), "Accepted stale delete target");
        archive.begin("B-live", other.route(), false);
        archive.save("B-live", secondReport);
        check(form.deleteManaged(other.route().id()), "Delete B failed");
        var after = new CallReports(disk);
        check(new StayBook(disk).entries().size()==1 && form.route().equals(sim.stay().route()) &&
                after.history(scopeB).isEmpty() && after.history(CallReports.scope(other.route(),false)).isEmpty()
                && after.report(scopeA).equals(firstReport), "Deleting B affected A or left history");
        check(disk.getAll().keySet().stream().noneMatch(k -> k.endsWith("/B") || k.endsWith("/B-live")),
                "Deleted call payload survived in storage");
        // Recreate the old release's disk state: the booking was deleted, its calls survived.
        for (boolean mode : new boolean[]{true, false}) {
            String id = "orphan-" + mode;
            archive.begin(id, other.route(), mode);
            archive.save(id, secondReport);
        }
        disk.edit().putString("status_scope", scopeB).putString("call_status", "old").commit();
        StayBook.open(activity);
        check(new CallReports(disk).history(scopeA).contains(firstReport)
                && disk.getAll().keySet().stream().noneMatch(k -> k.contains("orphan-") || k.endsWith(other.route().id()))
                && disk.getString("active_run", null) == null && disk.getString("call_status", null) == null,
                "Upgrade cleanup lost a saved report or kept a deleted stay");
        var migrated = new java.util.HashMap<>(disk.getAll());
        StayBook.open(activity);
        check(migrated.equals(disk.getAll()), "Repeated upgrade modified surviving data");
        check(form.deleteManaged(sim.stay().route().id()) && form.route()==null && !form.canStart(), "Last stay was not deleted");
        System.out.println("Hotel Mt. Fuji arrival form passed.");
    }
}
