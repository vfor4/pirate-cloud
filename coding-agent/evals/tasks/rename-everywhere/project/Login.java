class Login {
    static boolean allowed(UserStore store, int id) {
        User user = store.get(id);
        if (user == null) throw new IllegalArgumentException("No user " + id);
        return !user.locked();
    }
}
