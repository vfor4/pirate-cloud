class Mailer {
    /** The address, or an empty text for unknown users. */
    static String address(UserStore store, int id) {
        if (store.get(id) == null) return "";
        return store.get(id).mail();
    }
}
