class Greeting {
    static String forUser(UserStore store, int id) {
        return store.findById(id).map(user -> "Hello " + user.name()).orElse("Hello stranger");
    }
}
