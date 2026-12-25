import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

class UserStore {
    private final Map<Integer, User> users = new HashMap<>();

    void save(User user) {
        users.put(user.id(), user);
    }

    Optional<User> findById(int id) {
        return Optional.ofNullable(users.get(id));
    }
}
