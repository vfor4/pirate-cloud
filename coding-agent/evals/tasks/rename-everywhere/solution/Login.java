class Login {
    static boolean allowed(UserStore store, int id) {
        User user = store.findById(id).orElseThrow(() -> new IllegalArgumentException("No user " + id));
        return !user.locked();
    }
}
