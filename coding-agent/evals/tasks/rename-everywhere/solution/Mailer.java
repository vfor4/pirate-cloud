class Mailer {
    /** The address, or an empty text for unknown users. */
    static String address(UserStore store, int id) {
        return store.findById(id).map(User::mail).orElse("");
    }
}
