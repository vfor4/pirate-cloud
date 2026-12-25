import java.util.List;
import java.util.Optional;

class Report {
    /** The names of all ids that exist, in the given order. */
    static List<String> names(UserStore store, List<Integer> ids) {
        return ids.stream().map(store::findById).flatMap(Optional::stream).map(User::name).toList();
    }
}
