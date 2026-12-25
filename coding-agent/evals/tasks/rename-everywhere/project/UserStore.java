import java.util.HashMap;
import java.util.Map;

class UserStore {
    private final Map<Integer, User> users = new HashMap<>();

    void save(User user) {
        users.put(user.id(), user);
    }

    /** Null if there is no such user. */
    User get(int id) {
        return users.get(id);
    }
}
