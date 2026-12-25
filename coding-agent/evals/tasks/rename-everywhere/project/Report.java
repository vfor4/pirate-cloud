import java.util.ArrayList;
import java.util.List;

class Report {
    /** The names of all ids that exist, in the given order. */
    static List<String> names(UserStore store, List<Integer> ids) {
        List<String> names = new ArrayList<>();
        for (int id : ids) {
            User user = store.get(id);
            if (user != null) names.add(user.name());
        }
        return names;
    }
}
