package agent.tools;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GlobPatternTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            *.java              | src/main/A.java  | true
            *.java              | A.java           | true
            src/**/A.java       | src/A.java       | true
            src/**/A.java       | src/x/y/A.java   | true
            src/*/A.java        | src/x/y/A.java   | false
            src/**              | src/x/y/A.java   | true
            ./src/*.java        | src/A.java       | true
            src\\*.java         | src/A.java       | true
            **/*.{yml,yaml}     | conf/app.yaml    | true
            **/*.{yml,yaml}     | conf/app.xml     | false
            A?.java             | AB.java          | true
            a+b.txt             | a+b.txt          | true
            a.txt               | abtxt            | false
            ./a.txt             | a.txt            | true
            ./a.txt             | sub/a.txt        | false
            **/.git/**          | .git/hooks/x     | true
            **/.git/**          | sub/.git/config  | true
            **/.git/**          | src/a.gitx       | false
            """)
    void matches(String pattern, String path, boolean expected) {
        assertEquals(expected, new GlobPattern(pattern).matches(path));
    }

    @Test
    void anUnfinishedGroupIsExplained() {
        assertThrows(IllegalArgumentException.class, () -> new GlobPattern("*.{java"));
    }
}
