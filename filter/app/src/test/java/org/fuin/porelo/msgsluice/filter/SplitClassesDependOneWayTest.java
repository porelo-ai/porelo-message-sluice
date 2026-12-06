package org.fuin.porelo.msgsluice.filter;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The classes split out of the filter's largest classes depend on the class they came from in one
 * direction only: the part never calls back into the whole that builds it, and neither does a leaf
 * the parts share. Read from the compiled main classes, nested classes included.
 *
 * <p>What the compiled classes cannot show is not caught: a Javadoc link, and a use of a constant
 * String or number, which the compiler copies into the class that uses it.
 */
class SplitClassesDependOneWayTest {

    private static final String ROOT = "org.fuin.porelo.msgsluice.filter";

    private static JavaClasses mainClasses;

    @BeforeAll
    static void importMainClasses() {
        mainClasses =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages(ROOT);
        // A wrong root imports nothing, and every rule below would pass on an empty set.
        assertThat(mainClasses.contain(MessageSluice.class))
                .as("the filter's main classes were imported")
                .isTrue();
    }

    @Test
    void thePipelineNeverCallsBackIntoMessageSluice() {
        partsNeverDependOn(
                        "MessageSluice",
                        "MessagePipeline",
                        "MessageNames",
                        "FilterVersion",
                        "FileResult",
                        "Outcome")
                .check(mainClasses);
    }

    @Test
    void theDetectorFactoryNeverCallsBackIntoSettings() {
        partsNeverDependOn("Settings", "DetectorFactory", "DetectorValues").check(mainClasses);
    }

    @Test
    void theEnvelopeWalkNeverCallsBackIntoEnvelopeCheck() {
        partsNeverDependOn(
                        "a2a.EnvelopeCheck",
                        "a2a.EnvelopeWalk",
                        "a2a.EnvelopeFields",
                        "a2a.EnvelopeRules")
                .check(mainClasses);
    }

    @Test
    void theReviewWalkNeverCallsBackIntoReviewProfileCheck() {
        partsNeverDependOn(
                        "a2a.ReviewProfileCheck",
                        "a2a.WalkContext",
                        "a2a.RunRules",
                        "a2a.ResultRules",
                        "a2a.FixRules",
                        "a2a.ProvenanceRules",
                        "a2a.ReviewProfileLimits",
                        "a2a.ReviewProfileText")
                .check(mainClasses);
    }

    private static ArchRule partsNeverDependOn(final String whole, final String... parts) {
        // A misspelled name would match nothing, and the rule would pass on it.
        assertThat(mainClasses.contain(ROOT + "." + whole))
                .as("the whole %s is among the main classes", whole)
                .isTrue();
        final String[] patterns = new String[parts.length];
        for (int i = 0; i < parts.length; i++) {
            assertThat(mainClasses.contain(ROOT + "." + parts[i]))
                    .as("the part %s is among the main classes", parts[i])
                    .isTrue();
            patterns[i] = withNested(parts[i]);
        }
        return noClasses()
                .that()
                .haveNameMatching(String.join("|", patterns))
                .should()
                .dependOnClassesThat()
                .haveNameMatching(withNested(whole))
                .because(whole + " builds its parts, so a part calling back makes a cycle");
    }

    private static String withNested(final String simpleName) {
        return "\\Q" + ROOT + "." + simpleName + "\\E(\\$.*)?";
    }
}
