package agent.permission;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceTest {

    @TempDir Path temp;
    private Workspace workspace;
    private Path outside;

    @BeforeEach
    void setUp() throws IOException {
        Path root = Files.createDirectories(temp.resolve("project"));
        Files.writeString(root.resolve("a.txt"), "a");
        outside = Files.createDirectories(temp.resolve("project-other")); // starts with the same letters
        Files.writeString(outside.resolve("b.txt"), "b");
        workspace = new Workspace(root);
    }

    @Test
    void allowsPathsInside() throws Exception {
        assertEquals(workspace.root().resolve("a.txt"), workspace.resolve("sub/../a.txt"));
        assertEquals(workspace.root().resolve("a.txt"), workspace.resolve(workspace.root() + "/a.txt"));
        assertEquals("new/file.txt", workspace.display(workspace.resolve("new/file.txt")));
        assertEquals(".", workspace.display(workspace.resolve(".")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"..", "../project-other/b.txt", "sub/../../project-other/b.txt", "/etc/passwd",
            "//server/share/x", "C:/Windows/win.ini", "bad\0name"})
    void refusesPathsOutside(String path) {
        assertThrows(AccessRefusedException.class, () -> workspace.resolve(path));
    }

    @Test
    void refusesALinkThatLeadsOutside() throws Exception {
        linkFolder(workspace.root().resolve("link"), outside);
        assertTrue(Files.exists(workspace.root().resolve("link/b.txt")), "the link itself must work");
        assertThrows(AccessRefusedException.class, () -> workspace.resolve("link/b.txt"));
        assertThrows(AccessRefusedException.class, () -> workspace.resolve("link/new.txt"));
    }

    @Test
    void aFileHasOnlyOneName() throws Exception {
        linkFolder(workspace.root().resolve("link"), Files.createDirectories(workspace.root().resolve("real")));
        assertEquals("real/new.txt", workspace.display(workspace.resolve("link/new.txt")));
        if (File.separatorChar == '\\') {
            assertEquals("real/new.txt", workspace.display(workspace.resolve("REAL/new.txt")));
            assertThrows(AccessRefusedException.class, () -> workspace.resolve(".vscode./tasks.json"));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {".env", ".ENV", "config/.env.production", "server.pem", "id_rsa", ".aws/config",
            ".ssh/known_hosts", "credentials.json", "app.jks", "prod.env"})
    void refusesFilesWithSecrets(String path) {
        assertThrows(AccessRefusedException.class, () -> workspace.resolveReadable(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {".env.example", "id_rsa.pub", "Environment.java", "KeyStoreConfig.java", "keys.md"})
    void allowsFilesThatOnlySoundLikeIt(String path) {
        assertDoesNotThrow(() -> workspace.resolveReadable(path));
    }

    @Test
    void aHarmlessNameCannotHideASecretFile() throws Exception {
        Path secrets = Files.createDirectories(workspace.root().resolve(".ssh"));
        Files.writeString(secrets.resolve("config"), "x");
        linkFolder(workspace.root().resolve("notes"), secrets);
        assertThrows(AccessRefusedException.class, () -> workspace.resolveReadable("notes/config"));
        if (File.separatorChar == '\\') { // Windows ignores a dot at the end of a name
            Files.writeString(workspace.root().resolve(".env"), "x");
            assertThrows(AccessRefusedException.class, () -> workspace.resolveReadable(".env."));
        }
    }

    /** Windows needs special rights for symbolic links, but not for junctions, which are just as dangerous. */
    private static void linkFolder(Path link, Path target) throws Exception {
        if (File.separatorChar == '\\') {
            var process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString())
                    .redirectErrorStream(true).start();
            process.getInputStream().readAllBytes();
            assumeTrue(process.waitFor() == 0, "cannot create a junction here");
        } else {
            Files.createSymbolicLink(link, target);
        }
    }
}
