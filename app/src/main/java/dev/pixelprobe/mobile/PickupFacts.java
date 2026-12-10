package dev.pixelprobe.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Locale;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import static dev.pixelprobe.mobile.PickupConversation.*;

/** Applies only supported, stated changes. An invalid payload leaves the candidate unchanged. */
final class PickupFacts {
    private static final Assessment UNCLEAR = Unclear.INSTANCE;
    private static final Place EMPTY = new Place("", null, null, "", "");
    private static final Pattern FLOOR_CORRECTION = Pattern.compile("^(?:はい)?(?:でも|いいえ|訂正ですが|すみません)?"
            + "(?:集合場所は)?(地下)?([1-9][0-9]?)階(?:です|になります)?$");
    private static final Pattern ARRIVAL_CORRECTION = Pattern.compile("^(?:はい)?(?:でも|いいえ|訂正ですが|すみません)?"
            + "(?:送迎車は)?([0-9]{1,3})分後(?:に)?(?:到着します|着きます|です)?$");

    // Match quantities on the original turn, before an excerpt can lose a sign,
    // a digit, a time of day, or the words distinguishing a delay from an interval.
    private static final String NUM = "[0-9〇零一二三四五六七八九十百千]+";
    private static final String SP = "[\\p{Zs}\\t]*";
    private static final String INTERVAL = "(?:おき|置き|ごと|毎|間隔|に(?:1|一)(?:本|便))";
    private static final String APPROX = "(?:くらい|ぐらい|程|ほど)";
    private static final Pattern QUANTITY = Pattern.compile(
            "(?:(?:地下|B|第|午前|午後)" + SP + ")?" + NUM + SP
            + "(?:時(?:" + SP + "(?:" + NUM + "分|半))?|:" + NUM
            + "|分(?:間)?(?:" + SP + "(?:後|で|" + APPROX + "))?(?:" + SP + "の?" + INTERVAL + ")?"
            + "|(?:旅客)?たーみなる|階)"
            + "|(?:ちか)?(?:じゅう|じゅっ|じっ|いっ|いち|に|さん|よん|ご|ろっ|ろく|なな|はっ|はち|きゅう)+(?:かい|がい)");

    private static String widthNormalized(String text) {
        return java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC);
    }

    private static String evidenceSpelling(String text) {
        String normalized = widthNormalized(text);
        var out = new StringBuilder(normalized.length());
        for (char ch : normalized.toCharArray())
            out.append(ch >= 'ァ' && ch <= 'ヶ' ? (char)(ch - 0x60) : ch);
        return out.toString();
    }

    private static boolean wholeQuantities(String reply, String quote) {
        String source = evidenceSpelling(reply);
        String excerpt = evidenceSpelling(quote);
        var tokens = QUANTITY.matcher(source);
        for (int start = source.indexOf(excerpt); start >= 0; start = source.indexOf(excerpt, start + 1)) {
            int end = start + excerpt.length();
            tokens.reset();
            boolean contained = false;
            while (tokens.find()) {
                if (tokens.start() >= end || tokens.end() <= start) continue;
                if (tokens.start() < start || tokens.end() > end) return false;
                contained = true;
            }
            if (!contained) return false;
        }
        return source.contains(excerpt);
    }

    /** Unsealed captions may only propose a change for a fresh, keyed readback. */
    static Assessment localCorrection(ReplyWindow.Reply reply) {
        if (!reply.turn().askingForAgreement()) return UNCLEAR;
        var current = reply.turn().arrangement();
        String words = JapaneseSpeech.normalize(reply.transcript());
        if (words.equals("ご本人からかけ直してください") || words.equals("ご本人に代わってください"))
            return Handoff.HUMAN_REQUESTED;
        if (words.equals("AIとはお話しできません") || words.equals("AIには対応できません"))
            return Handoff.AI_DECLINED;
        var exit = Pattern.compile("^(東口|西口|南口|北口)ではなく(東口|西口|南口|北口)です$").matcher(words);
        if (exit.matches() && exit.group(1).equals(current.place().exitJa())
                && !exit.group(1).equals(exit.group(2))) {
            return new Correction(new Arrangement(place(current.place(), "exit", exit.group(2)),
                    current.kind(), current.timing(), current.japaneseAction(), current.chineseAction()));
        }
        var floor = FLOOR_CORRECTION.matcher(words);
        var arrival = ARRIVAL_CORRECTION.matcher(words);
        if (floor.matches()) {
            int number = Integer.parseInt(floor.group(2)) * (floor.group(1) == null ? 1 : -1);
            var place = current.place();
            if (!directNumber(reply.transcript(), number, "floor") || Integer.valueOf(number).equals(place.floor())) return UNCLEAR;
            return new Correction(new Arrangement(new Place(place.siteJa(), place.terminal(),
                    number, place.landmarkJa(), place.exitJa()), current.kind(),
                    current.timing(), current.japaneseAction(), current.chineseAction()));
        }
        if (current.kind() == Kind.PICKUP && arrival.matches()) {
            var timing = new ArrivalDelay(Integer.parseInt(arrival.group(1)));
            if (statedMinutes(reply.transcript(), timing.minutes(), false) && !timing.equals(current.timing()))
                return new Correction(new Arrangement(current.place(), current.kind(), timing,
                        current.japaneseAction(), current.chineseAction()));
        }
        return UNCLEAR;
    }

    static Assessment assess(JSONObject payload, ReplyWindow.Reply observed, UnaryOperator<String> traditional) {
        var turn = observed.turn();
        var stage = turn.stage();
        var prior = turn.arrangement();
        String reply = observed.transcript();
        try {
            String type = payload.getString("reply").toLowerCase(Locale.ROOT);
            var changes = payload.getJSONArray("changes");
            if ("unclear".equals(type)) return UNCLEAR;
            if (stage == Stage.CLOSED || stage == Stage.READBACK) return UNCLEAR;
            Assessment communication = switch (type) {
                case "repeat_booking_number" -> Repair.REPEAT_BOOKING_NUMBER;
                case "repeat_pickup_question" -> Repair.REPEAT_PICKUP_QUESTION;
                case "ask_hotel_to_repeat" -> Repair.ASK_HOTEL_TO_REPEAT;
                case "ai_declined" -> Handoff.AI_DECLINED;
                case "human_requested" -> Handoff.HUMAN_REQUESTED;
                default -> null;
            };
            if (communication != null) {
                String evidence = string(payload, "reply_evidence");
                return changes.length() == 0 && !evidence.isEmpty() && reply.contains(evidence)
                        ? communication : UNCLEAR;
            }
            if (!type.equals(stage == Stage.CONFIRMATION ? "correction" : "details")
                    || changes.length() == 0 || changes.length() > 8) return UNCLEAR;

            Place place = prior == null ? EMPTY : prior.place();
            Kind kind = prior == null ? Kind.UNKNOWN : prior.kind();
            Timing timing = prior == null ? UnspecifiedTime.UNKNOWN : prior.timing();
            String actionJa = prior == null ? "" : prior.japaneseAction();
            String actionZh = prior == null ? "" : prior.chineseAction();
            var seen = new HashSet<String>();
            for (int i = 0; i < changes.length(); i++) {
                var change = changes.getJSONObject(i);
                String field = change.getString("field");
                String evidence = change.getString("evidence").strip();
                if (!seen.add(field) || evidence.isEmpty() || !reply.contains(evidence)) return UNCLEAR;
                boolean clear = "clear".equals(change.getString("op"));
                if (!clear && !"set".equals(change.getString("op"))) return UNCLEAR;
                String value = string(change, "value");
                Integer number = change.isNull("number") ? null : change.getInt("number");
                String ja = string(change, "ja");
                String zh = traditional.apply(string(change, "zh"));
                switch (field) {
                    case "kind" -> kind = clear ? Kind.UNKNOWN : Kind.valueOf(upper(value));
                    case "site", "exit", "landmark" -> {
                        if (!clear && (ja.isEmpty() || !evidence.contains(ja))) return UNCLEAR;
                        place = place(place, field, clear ? "" : ja);
                    }
                    case "floor", "terminal" -> {
                        if (!clear) {
                            if (!wholeQuantities(reply, evidence) || number == null || (field.equals("floor")
                                    && turn.question().purpose() == QuestionPurpose.REPETITION_COUNT)) return UNCLEAR;
                            if (!directNumber(evidence, number, field)) {
                                if (!observed.complete() || !field.equals("floor") || !spokenFloor(evidence, number))
                                    return UNCLEAR;
                                if (turn.question().purpose() != QuestionPurpose.FLOOR)
                                    return turn.askingForAgreement() ? Repair.CLARIFY_FLOOR : UNCLEAR;
                            }
                        }
                        Integer newNumber = clear ? null : number;
                        place = new Place(place.siteJa(),
                                field.equals("terminal") ? newNumber : place.terminal(),
                                field.equals("floor") ? newNumber : place.floor(),
                                place.landmarkJa(), place.exitJa());
                    }
                    case "timing" -> timing = clear ? UnspecifiedTime.UNKNOWN
                            : statedTiming(TimingKind.valueOf(upper(value)), number, ja, evidence, reply);
                    case "action" -> {
                        if (!clear && (ja.isEmpty() || zh.isEmpty())) return UNCLEAR;
                        actionJa = clear ? "" : ja;
                        actionZh = clear ? "" : zh;
                    }
                    default -> { return UNCLEAR; }
                }
            }
            if (prior != null && kind != prior.kind() && prior.kind() != Kind.UNKNOWN) {
                if (!seen.contains("timing")) timing = UnspecifiedTime.UNKNOWN;
                if (!seen.contains("action")) { actionJa = ""; actionZh = ""; }
            }
            var arrangement = new Arrangement(place, kind, timing, actionJa, actionZh);
            return stage == Stage.CONFIRMATION ? new Correction(arrangement) : new Details(arrangement);
        } catch (JSONException | IllegalArgumentException malformed) {
            return UNCLEAR;
        }
    }

    private static Place place(Place p, String field, String ja) {
        return switch (field) {
            case "site" -> new Place(ja, p.terminal(), p.floor(), p.landmarkJa(), p.exitJa());
            case "exit" -> new Place(p.siteJa(), p.terminal(), p.floor(), p.landmarkJa(), ja);
            default -> new Place(p.siteJa(), p.terminal(), p.floor(), ja, p.exitJa());
        };
    }

    private static boolean directNumber(String evidence, int number, String field) {
        String unit = switch (field) {
            case "floor" -> "階";
            case "terminal" -> "(?:旅客)?ターミナル";
            default -> "分";
        };
        String sign = number < 0 ? "(?:地下|B)" : field.equals("floor") ? "(?<!地下)(?<!B)" : "";
        Pattern stated = Pattern.compile(sign + "(?<![0-9])" + Math.abs((long) number) + unit);
        // Require explicit evidence for the kind of number, not merely the same digit elsewhere.
        return stated.matcher(JapaneseSpeech.normalizeNumbers(widthNormalized(evidence))).find();
    }

    private static final String[] DIGITS = {"", "いち", "に", "さん", "よん", "ご", "ろく", "なな", "はち", "きゅう"};

    /** Verify a quoted phonetic quantity without changing the model's original text or its question. */
    private static boolean spokenFloor(String evidence, int number) {
        if (number < -99 || number == 0 || number > 99) return false;
        String kana = JapaneseSpeech.normalize(evidence).chars()
                .collect(StringBuilder::new, (out, ch) -> out.append((char)(ch >= 'ァ' && ch <= 'ヶ' ? ch - 0x60 : ch)),
                         StringBuilder::append).toString();
        int magnitude = Math.abs(number);
        int tens = magnitude / 10;
        int ones = magnitude % 10;
        String prefix = number < 0 ? "ちか" : "";
        if (tens > 0) prefix += (tens == 1 ? "" : DIGITS[tens]) + (ones == 0 ? "" : "じゅう");
        String unit = switch (ones) {
            case 0 -> "じゅっかい";
            case 1 -> "いっかい";
            case 3 -> "さんがい";
            case 6 -> "ろっかい";
            case 8 -> "はっかい";
            default -> DIGITS[ones] + "かい";
        };
        return kana.equals(prefix + unit)
                || (ones == 0 && kana.equals(prefix + "じっかい"))
                || (ones == 3 && kana.equals(prefix + "さんかい"));
    }

    private static String string(JSONObject object, String name) throws JSONException {
        return object.isNull(name) ? "" : object.getString(name).strip();
    }

    private static Timing statedTiming(TimingKind kind, Integer number, String time, String evidence, String reply) {
        if (kind != TimingKind.OTHER && kind != TimingKind.UNKNOWN && !wholeQuantities(reply, evidence))
            throw new IllegalArgumentException("Incomplete time evidence");
        return switch (kind) {
            case ARRIVAL_DELAY, INTERVAL -> {
                boolean interval = kind == TimingKind.INTERVAL;
                if (number == null || number < 0 || !statedMinutes(evidence, number, interval))
                    throw new IllegalArgumentException("No evidence for pickup minutes");
                yield interval ? new Interval(number) : new ArrivalDelay(number);
            }
            case CLOCK -> {
                if (!statedClock(evidence, time)) throw new IllegalArgumentException("No evidence for pickup clock time");
                yield new ClockTime(time);
            }
            case OTHER -> UnspecifiedTime.OTHER;
            case UNKNOWN -> UnspecifiedTime.UNKNOWN;
        };
    }

    private static boolean statedMinutes(String evidence, int number, boolean isInterval) {
        String normalized = JapaneseSpeech.normalizeNumbers(widthNormalized(evidence));
        String interval = "分(?:間)?(?:" + APPROX + "の?)?" + INTERVAL;
        if (isInterval) {
            return Pattern.compile("(?<![0-9])" + number + interval)
                    .matcher(normalized).find();
        }
        if (Pattern.compile("(?<![0-9])" + number + interval).matcher(normalized).find()) return false;
        return Pattern.compile("(?<![0-9])" + number + "分(?:後|で|くらい|ぐらい|程|ほど)")
                .matcher(normalized).find();
    }

    private static boolean statedClock(String evidence, String clock) {
        if (!clock.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]")) return false;
        String literal = java.text.Normalizer.normalize(evidence, java.text.Normalizer.Form.NFKC);
        int hour = Integer.parseInt(clock.substring(0, 2));
        int minute = Integer.parseInt(clock.substring(3));
        var japanese = Pattern.compile("(?<![0-9])(午前|午後)?([0-9]{1,2})(?:時(?:([0-9]{1,2})分|(半))?|:([0-9]{2})(?![0-9]))")
                .matcher(JapaneseSpeech.normalizeNumbers(literal));
        while (japanese.find()) {
            int statedHour = Integer.parseInt(japanese.group(2));
            if ("午後".equals(japanese.group(1))) statedHour = statedHour % 12 + 12;
            else if ("午前".equals(japanese.group(1))) statedHour %= 12;
            int statedMinute = japanese.group(5) != null ? Integer.parseInt(japanese.group(5))
                    : japanese.group(3) != null ? Integer.parseInt(japanese.group(3))
                    : japanese.group(4) != null ? 30 : 0;
            if (statedHour == hour && statedMinute == minute) return true;
        }
        return false;
    }

    private static String upper(String value) {
        return value.toUpperCase(Locale.ROOT);
    }
}
