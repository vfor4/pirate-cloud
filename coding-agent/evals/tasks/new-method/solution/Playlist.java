import java.util.ArrayList;
import java.util.List;

/** Songs in playing order. One of them is the current song. */
class Playlist {
    private final List<String> songs = new ArrayList<>();
    private int current;

    void add(String song) {
        songs.add(song);
    }

    List<String> songs() {
        return List.copyOf(songs);
    }

    String current() {
        return songs.isEmpty() ? null : songs.get(current);
    }

    void next() {
        if (!songs.isEmpty()) current = (current + 1) % songs.size();
    }

    void move(int from, int to) {
        java.util.Objects.checkIndex(from, songs.size());
        java.util.Objects.checkIndex(to, songs.size());
        songs.add(to, songs.remove(from));
        if (current == from) current = to;
        else if (from < current && to >= current) current--;
        else if (from > current && to <= current) current++;
    }
}
