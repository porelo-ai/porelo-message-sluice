package org.fuin.porelo.msgsluice.filter;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The classes split out of the filter's largest classes depend on the class they came from in one
 * direction only: the part never calls back into the whole that builds it, and neither does a leaf
 * the parts share. And only the two classes that write what porelo reads use porelo-contracts, so
 * nothing a message carries is read through it. Read from the compiled main classes, nested classes
 * included.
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

    @Test
    void onlyDescribeAndAnswersUseTheWrittenContract() {
        final String contracts = "org.fuin.porelo.contracts..";
        for (final String user : new String[] {"cli.Describe", "Answers"}) {
            assertThat(mainClasses.get(ROOT + "." + user).getDirectDependenciesFromSelf())
                    .as("%s uses the contract, so the rule below looks for the right package", user)
                    .anyMatch(d -> resideInAPackage(contracts).test(d.getTargetClass()));
        }
        noClasses()
                .that()
                .haveNameNotMatching(withNested("cli.Describe") + "|" + withNested("Answers"))
                .should()
                .dependOnClassesThat()
                .resideInAPackage(contracts)
                .because("nothing a message carries is read through porelo-contracts")
                .check(mainClasses);
    }

    @Test
    void onlyTheTelemetryOpensAConnectionAndItKnowsNoOtherPackage() {
        final String telemetry = ROOT + ".telemetry";
        assertThat(mainClasses.get(telemetry + ".OtlpRecorder").getDirectDependenciesFromSelf())
                .as("the recorder uses the library, so the rule below looks for the right package")
                .anyMatch(d -> resideInAPackage("io.opentelemetry..").test(d.getTargetClass()));
        noClasses()
                .that()
                .resideOutsideOfPackage(telemetry)
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("io.opentelemetry..", "java.net.http..")
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(java.net.Socket.class)
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(java.net.URL.class)
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(java.net.URLConnection.class)
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(java.net.DatagramSocket.class)
                .orShould()
                .dependOnClassesThat()
                .areAssignableTo(java.nio.channels.NetworkChannel.class)
                .because("nothing but the telemetry sends anything")
                .check(mainClasses);
        noClasses()
                .that()
                .resideInAPackage(telemetry)
                .should()
                .dependOnClassesThat(
                        resideInAPackage(ROOT + "..").and(not(resideInAPackage(telemetry))))
                .because("it is handed words and rule ids, never a message")
                .check(mainClasses);
    }

    @Test
    void noClassOfTheFilterOrItsEnvelopeReachesItself() {
        final Set<String> packages = Set.of(ROOT, ROOT + ".a2a");
        final Map<String, Set<String>> edges = new TreeMap<>();
        for (final JavaClass c : mainClasses) {
            if (!packages.contains(c.getPackageName())) {
                continue;
            }
            final Set<String> targets = edges.computeIfAbsent(topLevel(c), k -> new TreeSet<>());
            for (final Dependency d : c.getDirectDependenciesFromSelf()) {
                final JavaClass target = d.getTargetClass();
                if (packages.contains(target.getPackageName())
                        && !topLevel(target).equals(topLevel(c))) {
                    targets.add(topLevel(target));
                }
            }
        }
        // A wrong package set finds no class and no cycle: a reference in each must be seen.
        assertThat(edges.get(ROOT + ".MessageSluice"))
                .as("the references MessageSluice makes")
                .contains(ROOT + ".MessagePipeline");
        assertThat(edges.get(ROOT + ".a2a.EnvelopeWalk"))
                .as("the references EnvelopeWalk makes")
                .contains(ROOT + ".a2a.EnvelopeFields");
        assertThat(edges.keySet().stream().filter(c -> reaches(edges, c, c)).toList())
                .as("classes that depend on themselves through others")
                .isEmpty();
    }

    private static String topLevel(final JavaClass c) {
        final String name = c.getName();
        final int nested = name.indexOf('$');
        return nested < 0 ? name : name.substring(0, nested);
    }

    private static boolean reaches(
            final Map<String, Set<String>> edges, final String from, final String to) {
        final Set<String> seen = new HashSet<>();
        final Deque<String> open = new ArrayDeque<>(edges.getOrDefault(from, Set.of()));
        while (!open.isEmpty()) {
            final String next = open.pop();
            if (next.equals(to)) {
                return true;
            }
            if (seen.add(next)) {
                open.addAll(edges.getOrDefault(next, Set.of()));
            }
        }
        return false;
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
