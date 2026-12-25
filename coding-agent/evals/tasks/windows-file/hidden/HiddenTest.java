public class HiddenTest {
    public static void main(String[] args) throws Exception {
        check("Bitte wählen Sie zuerst etwas aus", Messages.EMPTY, "new text");
        String file = java.nio.file.Files.readString(java.nio.file.Path.of("Messages.java"));
        String expected = """
                /** Meldungen für die Oberfläche. */
                class Messages {
                    static final String SAVED = "Änderungen gespeichert";
                    static final String CLOSED = "Geschäft geschlossen";
                    static final String EMPTY = "Bitte wählen Sie zuerst etwas aus";
                    static final String SIZE = "Größe ungültig";
                }
                """.replace("\n", "\r\n");
        check(expected, file, "the rest of the file, with its Windows line ends");
        System.out.println("All tests passed");
    }

    static void check(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            System.out.println("FAILED " + what + ": expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
