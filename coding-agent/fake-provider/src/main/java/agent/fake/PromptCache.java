package agent.fake;

import static agent.fake.ApiRequest.hash;

import agent.fake.ApiRequest.Message;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Works like the prompt cache of the real API, but counts about four characters as one token.
 *
 * <p>The request is one long row of blocks: tools, system prompt, messages. Each block gets a hash of <b>everything up
 * to and including it</b>. A cache mark stores the hash at its place. The next request looks for a stored hash at its
 * own marks and a few blocks before them. So one changed character early in the row makes everything after it new.
 */
final class PromptCache {

    /** Shorter prompts are never stored. The real API does not report that either. */
    static final int MIN_TOKENS = 512;
    private static final int MAX_MARKS = 4;
    /** How far a mark looks back for something stored. */
    private static final int LOOK_BACK = 20;
    private static final int CHARS_PER_TOKEN = 4;

    /** @param input tokens that neither came from the cache nor were stored */
    record Tokens(long input, long cacheRead, long write5m, long write1h) {
        long total() {
            return input + cacheRead + write5m + write1h;
        }
    }

    /** What the cache does for one request. Nothing is stored before {@link #store}. */
    record Plan(Tokens tokens, Map<String, Duration> entries, Instant start) {}

    private record Entry(Duration lifetime, Instant end) {}

    /** @param position several tool calls or results in a row share one */
    private record Place(String hash, long tokens, int position) {}

    private record Mark(int place, Duration lifetime) {}

    private final Duration shortLife;
    private final Clock clock;
    private final Map<String, Entry> entries = new HashMap<>();

    /** @param shortLife how long a normal entry lives after its last use. Five minutes in the real API. */
    PromptCache(Duration shortLife, Clock clock) {
        this.shortLife = shortLife;
        this.clock = clock;
    }

    synchronized Plan plan(ApiRequest request, String apiKey) {
        List<Place> places = new ArrayList<>();
        List<Mark> marks = new ArrayList<>();
        readRow(request, apiKey, places, marks);

        Instant now = clock.instant();
        Map<String, Duration> toStore = new HashMap<>();
        long read = 0;
        long stored = 0;
        long storedLong = 0;
        for (Mark mark : marks) {
            Place end = places.get(mark.place());
            Duration lifetime = mark.lifetime();
            for (int i = mark.place(); i >= 0 && end.position() - places.get(i).position() < LOOK_BACK; i--) {
                Entry entry = entries.get(places.get(i).hash());
                if (entry == null || !entry.end().isAfter(now)) continue;
                read = Math.max(read, places.get(i).tokens());
                toStore.put(places.get(i).hash(), entry.lifetime()); // using an entry starts its time again
                if (i == mark.place()) lifetime = entry.lifetime();
                break;
            }
            if (end.tokens() < MIN_TOKENS) continue;
            toStore.put(end.hash(), lifetime);
            stored = end.tokens();
            if (mark.lifetime().compareTo(shortLife) > 0) storedLong = end.tokens();
        }
        long total = places.isEmpty() ? 0 : places.getLast().tokens();
        long write1h = Math.max(0, storedLong - read);
        long write5m = Math.max(0, stored - Math.max(read, storedLong));
        return new Plan(new Tokens(total - read - write1h - write5m, read, write5m, write1h), toStore, now);
    }

    /** Call it when the answer starts. A request that fails stores nothing. */
    synchronized void store(Plan plan) {
        Instant now = clock.instant();
        entries.values().removeIf(entry -> !entry.end().isAfter(now));
        plan.entries().forEach((hash, life) -> entries.put(hash, new Entry(life, plan.start().plus(life))));
    }

    private void readRow(ApiRequest request, String apiKey, List<Place> places, List<Mark> marks) {
        // Another account or another model never shares anything.
        var row = new Row(places, marks, hash(apiKey + "\n" + request.model()));
        for (JsonNode tool : request.tools()) row.add("tools", tool);
        for (JsonNode block : request.system()) row.add("system", block);
        // These settings only matter to the messages. Tools and system prompt stay stored if they change.
        row.mix(request.body().path("thinking") + "\n" + request.body().at("/output_config/effort")
                + "\n" + request.body().path("tool_choice"));
        int lastPossible = -1;
        for (int m = 0; m < request.messages().size(); m++) {
            Message message = request.messages().get(m);
            for (JsonNode block : message.content()) {
                row.add(m + " " + message.role(), block);
                if (!ApiRequest.isThinking(block)) lastPossible = places.size() - 1;
            }
        }
        if (marks.size() > MAX_MARKS) throw tooMany(marks.size());
        JsonNode automatic = request.body().path("cache_control");
        int place = lastPossible;
        if (automatic.isObject() && place >= 0 && marks.stream().noneMatch(mark -> mark.place() == place)) {
            if (marks.size() == MAX_MARKS) throw tooMany(MAX_MARKS + 1);
            marks.add(new Mark(place, lifetime(automatic)));
        }
        for (int i = 1; i < marks.size(); i++) {
            if (marks.get(i).lifetime().compareTo(marks.get(i - 1).lifetime()) > 0) {
                throw ApiError.invalid("cache_control: a ttl='1h' block must not come after a ttl='5m' block");
            }
        }
    }

    private static ApiError tooMany(int found) {
        return ApiError.invalid("A maximum of 4 blocks with cache_control may be provided. Found " + found + ".");
    }

    private Duration lifetime(JsonNode mark) {
        return mark.path("ttl").asText().equals("1h") ? Duration.ofHours(1) : shortLife;
    }

    /** Builds the row of blocks from left to right. */
    private final class Row {
        private final List<Place> places;
        private final List<Mark> marks;
        private String hash;
        private long chars;
        private int position;
        private String lastKind = "";

        Row(List<Place> places, List<Mark> marks, String start) {
            this.places = places;
            this.marks = marks;
            this.hash = start;
        }

        void mix(String text) {
            hash = hash(hash + "\n" + text);
        }

        void add(String owner, JsonNode block) {
            String text = ApiRequest.plain(block);
            mix(owner + "\n" + text);
            chars += ApiRequest.isThinking(block) ? withoutSignature(block) : text.length();
            String type = block.path("type").asText();
            String kind = type.equals("tool_use") || type.equals("tool_result") ? owner + type : "";
            if (kind.isEmpty() || !kind.equals(lastKind)) position++;
            lastKind = kind;
            places.add(new Place(hash, Math.ceilDiv(chars, CHARS_PER_TOKEN), position));
            if (block.path("cache_control").isObject()) {
                marks.add(new Mark(places.size() - 1, lifetime(block.path("cache_control"))));
            }
        }

        private static int withoutSignature(JsonNode block) {
            ObjectNode copy = block.deepCopy();
            copy.remove("signature");
            return copy.toString().length();
        }
    }
}
