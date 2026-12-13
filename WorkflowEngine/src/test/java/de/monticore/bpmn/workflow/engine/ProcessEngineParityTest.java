/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.interpreter.BPMNInterpreter;
import de.monticore.bpmn.interpreter.BPMNInterpreterBuilder;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Applies {@link EngineParity} to every model that is at hand: the examples of the engine, the
 * models of the tests of the interpreter with their corpus, the models that the tests of the
 * existing engine use, and a few models of this package that aim at timers.
 *
 * <p>Every model gets {@link #RUNS} runs with a fixed seed, so a failure can be repeated. A model
 * that both engines refuse to deploy counts as compared: the refusal has been compared. After the
 * models of a group, one more test checks that the group as a whole reached what it is there for,
 * so that a comparison that compares nothing does not go unnoticed.
 */
public class ProcessEngineParityTest extends AbstractProcessEngineTest {
  
  /** The runs per model. */
  protected static final int RUNS = 100;
  
  /** The calls of a run after the start, at most. */
  protected static final int MAX_CALLS = 30;
  
  protected static final Path EXAMPLES = Path.of("examples");
  
  /** The test resources of the language module, where its symbol files are looked up. */
  protected static final Path LANGUAGE_RESOURCES = Path.of("../WorkflowDSL/src/test/resources");
  
  protected static final Path INTERPRETER_MODELS = LANGUAGE_RESOURCES.resolve(
      "de/monticore/bpmn/workflow/interpreter");
  
  /** The tests of the existing engine; most of their models are written into the test methods. */
  protected static final Path ENGINE_TESTS = Path.of("src/test/java/de/monticore/bpmn/engine");
  
  /** The models of this package. */
  protected static final Path OWN_MODELS = Path.of(
      "src/test/resources/de/monticore/bpmn/workflow/engine/parity");
  
  /** The types that the tests of the language give every model without an import. */
  protected static final String DEFAULT_TYPES = "de.monticore.bpmn._types.ocl.DefaultTypes";
  
  /** A text block of a Java source: three quotation marks, a line break, the text, three more. */
  protected static final Pattern TEXT_BLOCK = Pattern.compile((char) 34 + "{3}[ \\t]*\\R(.*?)"
      + (char) 34 + "{3}", Pattern.DOTALL);
  
  protected static final Pattern PROCESS_NAME = Pattern.compile("process\\s+(\\w+)");
  
  /* ======================================================================
   * The groups of models
   * ====================================================================== */
  
  @TestFactory
  public Stream<DynamicTest> testTheExamplesRunAlikeInBothEngines() {
    final Map<String, String> models = modelsIn(EXAMPLES);
    assertEquals(8, models.size(), models.keySet().toString());
    return compare("examples", models, () -> settings().symbolPath(EXAMPLES), (total, perModel) -> {
      assertEquals(8 * RUNS, total.runs);
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      // no model of this group has a timer that another timer of the same call disarms or arms
      // again; the models for timers have
      assertEquals(0, total.staleTimers, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      assertTrue(total.valueKinds.getOrDefault("JSON", 0) > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsOfTheInterpreterTestsRunAlikeInBothEngines() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS);
    assertTrue(models.size() >= 59, models.keySet().toString());
    return compare("interpreter", models, this::languageSettings, (total, perModel) -> {
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("TERMINATED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.logKind("ACTIVITY_CANCELLED") > 0, total.toString());
      assertTrue(total.logKind("STEP_FAILED") > 0, total.toString());
      assertTrue(total.maxIterations > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      // no model of this group has a timer that another timer of the same call disarms or arms
      // again; the models for timers have
      assertEquals(0, total.staleTimers, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheCorpusOfTheInterpreterTestsRunsAlikeInBothEngines() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS.resolve("corpus"));
    assertTrue(models.size() >= 90, models.keySet().toString());
    return compare("corpus", models, this::languageSettings, (total, perModel) -> {
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("TERMINATED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.status("ACTIVE") > 0, total.toString());
      assertTrue(total.logKind("ACTIVITY_CANCELLED") > 0, total.toString());
      assertTrue(total.logKind("EVENT_OCCURRED") > 0, total.toString());
      assertTrue(total.logKind("INSTANCE_FAILED") > 0, total.toString());
      assertTrue(total.logKind("STEP_FAILED") > 0, total.toString());
      assertTrue(total.maxIterations > 1, total.toString());
      assertTrue(total.maxTokens > 1, total.toString());
      assertTrue(total.maxRunning > 1, total.toString());
      assertTrue(total.maxWaiting > 1, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      // no timer of the corpus fails; the models of the engine tests and of this package do that
      assertTrue(total.restarts > 0, total.toString());
      // no model of this group has a timer that another timer of the same call disarms or arms
      // again; the models for timers have
      assertEquals(0, total.staleTimers, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      assertTrue(total.failedStarts > 0, total.toString());
      assertTrue(total.secondVersions > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsThatTheLanguageRejectsAreRejectedAlikeByBothEngines() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS.resolve("corpusrejected"));
    models.putAll(modelsIn(INTERPRETER_MODELS.resolve("failing")));
    assertTrue(models.size() >= 6, models.keySet().toString());
    return compare("rejected", models, this::languageSettings, (total, perModel) -> {
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsOfTheEngineTestsRunAlikeInBothEngines() {
    final Map<String, String> models = modelsOfTheEngineTests();
    assertTrue(models.size() >= 25, models.keySet().toString());
    return compare("engine tests", models, () -> settings().symbolPath(EXAMPLES), (total,
        perModel) -> {
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("TERMINATED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.timersFailed > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      // no model of this group has a timer that another timer of the same call disarms or arms
      // again; the models for timers have
      assertEquals(0, total.staleTimers, total.toString());
      assertTrue(total.valueKinds.getOrDefault("JSON", 0) > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsForTimersRunAlikeInBothEngines() {
    final Map<String, String> models = modelsIn(OWN_MODELS);
    assertFalse(models.isEmpty());
    return compare("timers", models, () -> settings().symbolPath(EXAMPLES), (total, perModel) -> {
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.tiesExecuted > 0, total.toString());
      assertTrue(total.maxTimersDueAtOnce > 1, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      // one call arms the timers of these two models, so the reference holds them in the order of
      // the rule of the candidate, and nothing had to be put into another order. The timers of
      // 'TimersDueTogether' are executed and compared to the end of their call. Those of
      // 'TimerRace' are not: every call in which they are due ends the run at the timer that the
      // interrupting one disarmed, see below, so they count as ties of such calls only
      assertTrue(perModel.get("TimersDueTogether").tiesExecuted > 0, total.toString());
      assertEquals(0, perModel.get("TimersDueTogether").tiesInStaleCalls, total.toString());
      assertEquals(0, perModel.get("TimersDueTogether").tiesReordered, total.toString());
      assertTrue(perModel.get("TimerRace").tiesInStaleCalls > 0, total.toString());
      assertEquals(0, perModel.get("TimerRace").tiesExecuted, total.toString());
      assertEquals(0, perModel.get("TimerRace").tiesReordered, total.toString());
      // timers that different calls armed and that are executed and compared to the end
      assertTrue(perModel.get("TimersOnADate").tiesExecuted > 0, total.toString());
      // the other known difference: a timer that an earlier timer of the same call disarmed, on
      // which the reference fails, or armed again, which the reference lets occur at once; the
      // candidate executes neither, and the run ends there
      assertTrue(perModel.get("TimerRace").staleTimersFailed > 0, total.toString());
      assertEquals(0, perModel.get("TimerRace").staleTimersExecuted, total.toString());
      assertTrue(perModel.get("TimerGatewayRace").staleTimersFailed > 0, total.toString());
      assertTrue(perModel.get("TimerLoopBehindGateway").staleTimersExecuted > 0, total.toString());
      assertTrue(perModel.get("TimerRestartsItsTask").staleTimersExecuted > 0, total.toString());
      assertEquals(total.staleTimers, total.staleTimersFailed + total.staleTimersExecuted, total
          .toString());
      assertEquals(total.staleTimers, perModel.get("TimerRace").staleTimers + perModel.get(
          "TimerGatewayRace").staleTimers + perModel.get("TimerLoopBehindGateway").staleTimers
          + perModel.get("TimerRestartsItsTask").staleTimers, "the models with a timer that"
              + " another one disarms or arms again are known: " + total);
      // a timer that fails for another reason is kept with one retry less by both engines; no
      // model of this group has one, the models of the engine tests do
      assertEquals(0, total.timersFailed, total.toString());
      // the known difference: timers that different calls armed, or whose job was stored again.
      // The jobs of 'TimerGatewayRace' are not stored again anymore before a run of it ends: the
      // reference stores a job again after it failed on a timer that another one disarmed, and
      // such a call ends the run, see below
      assertTrue(perModel.get("TimersOnADate").tiesReordered > 0, total.toString());
      assertEquals(0, perModel.get("TimerGatewayRace").tiesReordered, total.toString());
      assertTrue(perModel.get("TimersRepeating").maxTimersDueAtOnce > 1, total.toString());
      // cron expressions, a time of day that has passed, a repeating timer with a start
      assertTrue(perModel.get("TimersByCalendar").timersExecuted > 0, total.toString());
      assertTrue(perModel.get("TimersByCalendar").restarts > 0, total.toString());
    });
  }
  
  /* ======================================================================
   * What the comparison notices at a timer that the candidate leaves out
   * ====================================================================== */
  
  /**
   * A candidate with a defect: when the time-out of 'TimerRestartsItsTask' starts the task again,
   * the reminder is armed again with a due time that is a second late. The candidate leaves out
   * the old deadline of the reminder, as it should, and the run ends there, so no later call shows
   * the wrong due time. The comparison has to notice it at that timer.
   */
  @Test
  public void testTheComparisonNoticesATimerThatIsArmedAgainWithAnotherDueTime() {
    final String source = modelsIn(OWN_MODELS).get("TimerRestartsItsTask");
    final EngineParity comparison = new EngineParity("TimerRestartsItsTask", source, settings()
        .runs(20).symbolPath(EXAMPLES)) {
      
      @Override
      protected ProcessEngine newCandidate(final ProcessModelLoader loader) {
        return new Candidate(loader) {
          
          @Override
          protected void putDeadline(final BPMNInstance instance, final BPMNDeadline deadline) {
            final boolean again = executingTimers && instance.getDeadlines().stream().anyMatch(
                other -> other.getEvent().equals(deadline.getEvent()));
            super.putDeadline(instance, again ? new BPMNDeadline(deadline.getEvent(), deadline
                .getDueAt().plusSeconds(1), deadline.getOccurrence(), deadline.getRetries(),
                deadline.getFailure()) : deadline);
          }
          
        };
      }
      
    };
    final AssertionError noticed = assertThrows(AssertionError.class, comparison::run);
    assertTrue(noticed.getMessage().contains("the candidate left out the timer of 'Reminder', which"
        + " an earlier timer of the call armed again: the timer of the event as the reference held"
        + " it after the job before"), noticed.getMessage());
  }
  
  /**
   * A candidate with another defect: executing the timer of 'Bravo' in 'TimersDueTogether' gives
   * the timer of 'Alpha', which is due as well, a new due time, although nothing arms that event
   * again. The candidate then leaves out the deadline of 'Alpha' that was due, and the reference
   * lets the event occur, which is right there. Seen from the log alone, that is the picture of
   * a timer that was armed again; the comparison has to notice that the reference did not arm it
   * again.
   */
  @Test
  public void testTheComparisonNoticesATimerThatGetsANewDueTimeWithoutBeingArmedAgain() {
    final String source = modelsIn(OWN_MODELS).get("TimersDueTogether");
    final EngineParity comparison = new EngineParity("TimersDueTogether", source, settings().runs(
        20).symbolPath(EXAMPLES)) {
      
      @Override
      protected ProcessEngine newCandidate(final ProcessModelLoader loader) {
        return new Candidate(loader) {
          
          @Override
          protected boolean removeDeadline(final BPMNInstance instance, final String event) {
            if (executingTimers && event.equals("Bravo")) {
              instance.getDeadlines().replaceAll(deadline -> deadline.getEvent().equals("Alpha")
                  ? new BPMNDeadline("Alpha", deadline.getDueAt().plusHours(1), deadline
                      .getOccurrence(), deadline.getRetries(), deadline.getFailure()) : deadline);
            }
            return super.removeDeadline(instance, event);
          }
          
        };
      }
      
    };
    final AssertionError noticed = assertThrows(AssertionError.class, comparison::run);
    assertTrue(noticed.getMessage().contains("the candidate left out the timer of 'Alpha', which an"
        + " earlier timer of the call armed again: the timer of the event as the reference held it"
        + " after the job before"), noticed.getMessage());
  }
  
  /* ======================================================================
   * What the comparison keeps away from both engines
   * ====================================================================== */
  
  /**
   * Pins the defect of the front end that {@link EngineParity#orderFlows} works around. The
   * exclusive split {@code Route} of the model has the flows {@code [big] { [urgent] BigUrgent;
   * [_] BigNormal; }} and {@code [_] Small}. The front end collects the targets of the block by
   * the hash codes of their AST nodes, so the flows of {@code Route} come in changing orders from
   * the same text, and with the order changes which branch an instance takes when both conditions
   * hold. With the loaders of the comparison the order is the one of the text, always.
   *
   * <p>If this test fails because the plain loader gives one order only, the front end has been
   * corrected and the two loaders of the comparison can go.
   */
  @Test
  public void testTheFrontEndOrdersTheFlowsBehindAFlowBlockByChance() {
    final String source = modelsIn(INTERPRETER_MODELS.resolve("corpus")).get("K06NestedConditions");
    final Set<List<String>> plain = new LinkedHashSet<>();
    final Set<List<String>> ordered = new LinkedHashSet<>();
    final Set<List<String>> orderedForCandidate = new LinkedHashSet<>();
    for (int i = 0; i < 64; i++) {
      final de.monticore.bpmn.engine.ProcessModelLoader plainLoader =
          new de.monticore.bpmn.engine.ProcessModelLoader().withSymbolPath(LANGUAGE_RESOURCES)
              .withDefaultImport(DEFAULT_TYPES);
      plain.add(targetsOf("Route", plainLoader.load(source).orElseThrow()));
      final de.monticore.bpmn.engine.ProcessModelLoader referenceLoader =
          new EngineParity.TextOrderReferenceLoader().withSymbolPath(LANGUAGE_RESOURCES)
              .withDefaultImport(DEFAULT_TYPES);
      ordered.add(targetsOf("Route", referenceLoader.load(source).orElseThrow()));
      final ProcessModelLoader candidateLoader = new EngineParity.TextOrderLoader().withSymbolPath(
          LANGUAGE_RESOURCES).withDefaultImport(DEFAULT_TYPES);
      orderedForCandidate.add(targetsOf("Route", candidateLoader.load(source).orElseThrow()));
    }
    assertTrue(Log.getFindings().stream().noneMatch(finding -> finding.isError()), Log.getFindings()
        .toString());
    System.out.println("[engine-parity] flows of 'Route' in K06NestedConditions over 64 parses:"
        + " plain loader " + plain + ", loaders of the comparison " + ordered);
    assertTrue(plain.size() > 1, "the plain loader gave one order only: " + plain);
    assertEquals(Set.of(List.of("BigUrgent", "BigNormal", "Small")), ordered);
    assertEquals(ordered, orderedForCandidate);
  }
  
  /** @return the names of the targets of the outgoing flows of a node, in their order */
  protected List<String> targetsOf(final String node, final ASTWorkflowCompilationUnit ast) {
    final BPMNInterpreter structure = BPMNInterpreterBuilder.buildDefault(ast.getWFProcess());
    final ASTFlowElement element = structure.getNodes().stream().filter(candidate -> candidate
        .getName().equals(node)).findFirst().orElseThrow();
    return element.getOutgoingsList().stream().map(flow -> flow.getTarget().getName()).collect(
        Collectors.toList());
  }
  
  /* ======================================================================
   * Running a group
   * ====================================================================== */
  
  protected EngineParity.Settings settings() {
    return new EngineParity.Settings().runs(RUNS).maxCalls(MAX_CALLS).seed(20261204);
  }
  
  /** The models of the language tests are loaded as those tests load them. */
  protected EngineParity.Settings languageSettings() {
    return settings().symbolPath(LANGUAGE_RESOURCES).defaultImport(DEFAULT_TYPES);
  }
  
  /**
   * @param group the name of the group, for the statistics
   * @param models the sources of the models by their names
   * @param settings how the runs of every model are shaped
   * @param check what the group as a whole has to have covered
   * @return one test per model and a last one for the group
   */
  protected Stream<DynamicTest> compare(final String group, final Map<String, String> models,
      final Supplier<EngineParity.Settings> settings,
      final BiConsumer<EngineParity.Coverage, Map<String, EngineParity.Coverage>> check) {
    final EngineParity.Coverage total = new EngineParity.Coverage();
    final List<String> rejected = new ArrayList<>();
    final Map<String, EngineParity.Coverage> perModel = new LinkedHashMap<>();
    final List<DynamicTest> tests = new ArrayList<>();
    models.forEach((name, source) -> tests.add(DynamicTest.dynamicTest(name, () -> {
      setUp(); // the models share the global state of MontiCore
      final EngineParity.Coverage coverage = new EngineParity(name, source, settings.get()).run();
      if (coverage.rejected) {
        rejected.add(name);
      }
      else {
        assertEquals(RUNS, coverage.runs, name);
      }
      total.add(coverage);
      perModel.put(name, coverage);
    })));
    tests.add(DynamicTest.dynamicTest("what the group '" + group + "' covered", () -> {
      System.out.println("[engine-parity] group '" + group + "': models=" + models.size()
          + ", rejected at deployment=" + rejected + ", " + total);
      check.accept(total, perModel);
    }));
    return tests.stream();
  }
  
  /* ======================================================================
   * Finding the models
   * ====================================================================== */
  
  /**
   * @return the sources of the models in a folder by their file names, in the order of the names
   */
  protected static Map<String, String> modelsIn(final Path folder) {
    final Map<String, String> models = new LinkedHashMap<>();
    try (
        Stream<Path> files = Files.list(folder)
    ) {
      for (Path file : files.filter(file -> file.getFileName().toString().endsWith(".wfm")).sorted()
          .collect(Collectors.toList())) {
        final String name = file.getFileName().toString();
        models.put(name.substring(0, name.length() - ".wfm".length()), Files.readString(file));
      }
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return models;
  }
  
  /**
   * The tests of the existing engine write their models into the test classes as text blocks.
   * They are read from the sources of those classes, so the models that are compared are the ones
   * those tests use, whatever they are changed to.
   *
   * @return the sources of the models by the test class and the process, in the order of the
   * classes
   */
  protected static Map<String, String> modelsOfTheEngineTests() {
    final Map<String, String> models = new LinkedHashMap<>();
    final List<Path> classes;
    try (
        Stream<Path> files = Files.list(ENGINE_TESTS)
    ) {
      classes = files.filter(file -> file.getFileName().toString().endsWith(".java")).sorted()
          .collect(Collectors.toList());
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    for (Path file : classes) {
      final String className = file.getFileName().toString().replace(".java", "");
      final String java;
      try {
        java = Files.readString(file);
      }
      catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      final Matcher block = TEXT_BLOCK.matcher(java);
      while (block.find()) {
        // what the compiler makes of a text block: the common indentation and the escapes are gone
        final String source = block.group(1).stripIndent().translateEscapes();
        final Matcher process = PROCESS_NAME.matcher(source);
        if (process.find()) {
          String name = className + "." + process.group(1);
          for (int i = 2; models.containsKey(name); i++) {
            name = className + "." + process.group(1) + i;
          }
          models.put(name, source);
        }
      }
    }
    // two models that those tests derive from a text
    final String reminding = models.get("TimerJobTest.Reminding");
    assertTrue(reminding != null && reminding.contains("after PT1H"), "the model of the timer that"
        + " reminds");
    models.put("TimerJobTest.Reminding (2 times every PT1H)", reminding.replace("after PT1H",
        "2 times every PT1H"));
    models.put("ExamplesTest.Unimported", "process Unimported {\n  data order : Order;\n"
        + "  start event Begin;\n  task Work;\n  split xor Expensive;\n  task Approve;\n"
        + "  merge xor Join;\n  end event End;\n\n  Begin -> Work -> Expensive;\n"
        + "  Expensive -> [order.totalCost > 100] Approve -> Join;\n  Expensive -> [_] Join;\n"
        + "  Join -> End;\n}\n");
    return models;
  }
  
}
