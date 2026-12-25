class Greeting {
    static String forUser(UserStore store, int id) {
        User user = store.get(id);
        return user == null ? "Hello stranger" : "Hello " + user.name();
    }
}
