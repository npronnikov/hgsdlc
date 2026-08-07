package ru.hgd.sdlc.domain.shared.util;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.function.Predicate;

class LogicalPathUtilTest {

    @Test
    void matchesBraceAlternatives() {
        Assertions.assertTrue(LogicalPathUtil.matchesGlob("{src,test}/*.java", "src/App.java"));
    }

    @Test
    void matchesCharacterClasses() {
        Assertions.assertTrue(LogicalPathUtil.matchesGlob("file[0-9].txt", "file7.txt"));
        Assertions.assertTrue(LogicalPathUtil.matchesGlob("file[!0-9].txt", "filex.txt"));
        Assertions.assertFalse(LogicalPathUtil.matchesGlob("file[!0-9].txt", "file7.txt"));
    }

    @Test
    void matchesEscapedMetacharacters() {
        Assertions.assertTrue(LogicalPathUtil.matchesGlob("literal\\*.txt", "literal*.txt"));
    }

    @Test
    void compiledGlobCanBeReusedAcrossPaths() {
        Predicate<String> matcher = LogicalPathUtil.compileGlob("src/**/*.java");

        Assertions.assertTrue(matcher.test("src/App.java"));
        Assertions.assertTrue(matcher.test("src/main/App.java"));
        Assertions.assertFalse(matcher.test("test/App.java"));
    }
}
