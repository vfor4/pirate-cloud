/** Small helpers for texts. */
class Text {
    static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max - 3) + "...";
    }

    static String capitalize(String text) {
        return text.isEmpty() ? "" : text.substring(0, 1).toUpperCase() + text.substring(1);
    }

    static int countWords(String text) {
        return text.isBlank() ? 0 : text.strip().split("\\s+").length;
    }

    static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
