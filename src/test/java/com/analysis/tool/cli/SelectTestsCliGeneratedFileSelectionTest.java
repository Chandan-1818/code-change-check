package com.analysis.tool.cli;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression for the live-demo defect where a generated test file was copied
 * into the isolated checkout ("included: 1") even though no generated test was
 * selected ("confirmed by Maven: 0 / 0"). Maven compiles every test source in
 * the checkout, so an unselected generated class could break the build for a
 * reason outside the selection. Only the files whose class holds a selected
 * generated test may be copied.
 *
 * <p>{@link SelectTestsCli#selectedGeneratedFiles} is package-private so this
 * rule is tested without launching Maven; the end-to-end path is covered by
 * {@code SelectTestsCliGeneratedExecuteTest}.
 */
class SelectTestsCliGeneratedFileSelectionTest {

    @Test
    void copiesOnlyTheFileWhoseClassHoldsASelectedGeneratedTest() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("CalculatorGeneratedTest.java", "calculator-source");
        files.put("HelperGeneratedTest.java", "helper-source");

        Map<String, String> included = SelectTestsCli.selectedGeneratedFiles(
                files, Set.of("rts.generated.CalculatorGeneratedTest#gen_add_01"));

        assertEquals(Set.of("CalculatorGeneratedTest.java"), included.keySet());
        assertEquals("calculator-source", included.get("CalculatorGeneratedTest.java"));
    }

    @Test
    void copiesNothingWhenNoGeneratedTestIsSelected() {
        Map<String, String> files = Map.of("CalculatorGeneratedTest.java", "calculator-source");

        assertTrue(SelectTestsCli.selectedGeneratedFiles(files, Set.<String>of()).isEmpty(),
                "no selected generated test means no file may be copied");
        assertTrue(SelectTestsCli.selectedGeneratedFiles(
                        files, Set.of("SomeOtherTest#x")).isEmpty(),
                "a selected test from another class must not copy this file");
    }

    @Test
    void copiesNothingWhenThereAreNoGeneratedFiles() {
        assertTrue(SelectTestsCli.selectedGeneratedFiles(
                        Map.<String, String>of(), Set.of("XGeneratedTest#y")).isEmpty());
    }
}
