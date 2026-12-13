/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreterBuilder;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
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
 * Applies {@link EngineRuns} to every model that is at hand: the examples of the engine, the
 * models of the tests of the interpreter with their corpus, the models that the tests of this
 * package write into their classes, and a few models of this package that aim at timers.
 *
 * <p>Every model gets {@link #RUNS} runs with a fixed seed, so a failure can be repeated. A model
 * that both engines refuse to deploy counts as checked: the refusal has been compared. After the
 * models of a group, one more test checks that the group as a whole reached what it is there for,
 * so that runs that compare nothing do not go unnoticed.
 */
public class ProcessEngineRandomRunsTest extends AbstractProcessEngineTest {
  
  /** The runs per model. */
  protected static final int RUNS = 100;
  
  /** The calls of a run after the start, at most. */
  protected static final int MAX_CALLS = 30;
  
  protected static final Path EXAMPLES = Path.of("examples");
  
  /** The test resources of the language module, where its symbol files are looked up. */
  protected static final Path LANGUAGE_RESOURCES = Path.of("../WorkflowDSL/src/test/resources");
  
  protected static final Path INTERPRETER_MODELS = LANGUAGE_RESOURCES.resolve(
      "de/monticore/bpmn/workflow/interpreter");
  
  /** The tests of this package; most of their models are written into the test classes. */
  protected static final Path ENGINE_TESTS = Path.of(
      "src/test/java/de/monticore/bpmn/workflow/engine");
  
  /** The models of this package, which aim at timers. */
  protected static final Path TIMER_MODELS = Path.of(
      "src/test/resources/de/monticore/bpmn/workflow/engine/timers");
  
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
  public Stream<DynamicTest> testTheExamples() {
    final Map<String, String> models = modelsIn(EXAMPLES);
    assertEquals(8, models.size(), models.keySet().toString());
    return explore("examples", models, () -> settings().symbolPath(EXAMPLES), (total, perModel) -> {
      assertEquals(8 * RUNS, total.runs);
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      assertTrue(total.valueKind("OBJECT") > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsOfTheInterpreterTests() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS);
    assertTrue(models.size() >= 63, models.keySet().toString());
    return explore("interpreter", models, this::languageSettings, (total, perModel) -> {
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("TERMINATED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.logKind("ACTIVITY_CANCELLED") > 0, total.toString());
      assertTrue(total.logKind("STEP_FAILED") > 0, total.toString());
      assertTrue(total.maxIterations > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheCorpusOfTheInterpreterTests() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS.resolve("corpus"));
    assertTrue(models.size() >= 90, models.keySet().toString());
    return explore("corpus", models, this::languageSettings, (total, perModel) -> {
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
      assertTrue(total.restarts > 0, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      assertTrue(total.failedStarts > 0, total.toString());
      assertTrue(total.secondVersions > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsThatTheLanguageRejects() {
    final Map<String, String> models = modelsIn(INTERPRETER_MODELS.resolve("corpusrejected"));
    models.putAll(modelsIn(INTERPRETER_MODELS.resolve("failing")));
    assertTrue(models.size() >= 6, models.keySet().toString());
    return explore("rejected", models, this::languageSettings, (total, perModel) -> {
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsOfTheEngineTests() {
    final Map<String, String> models = modelsOfTheEngineTests();
    assertTrue(models.size() >= 40, models.keySet().toString());
    return explore("engine tests", models, () -> settings().symbolPath(EXAMPLES), (total,
        perModel) -> {
      assertTrue(total.status("COMPLETED") > 0, total.toString());
      assertTrue(total.status("TERMINATED") > 0, total.toString());
      assertTrue(total.status("FAILED") > 0, total.toString());
      assertTrue(total.timersExecuted > 0, total.toString());
      // a timer that cannot be executed is kept with one retry less
      assertTrue(total.timersFailed > 0, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      assertTrue(total.valueKind("OBJECT") > 0, total.toString());
    });
  }
  
  @TestFactory
  public Stream<DynamicTest> testTheModelsForTimers() {
    final Map<String, String> models = modelsIn(TIMER_MODELS);
    assertEquals(8, models.size(), models.keySet().toString());
    return explore("timers", models, () -> settings().symbolPath(EXAMPLES), (total, perModel) -> {
      assertTrue(total.timersExecuted > 0, total.toString());
      assertTrue(total.maxTimersDueAtOnce > 1, total.toString());
      assertTrue(total.restarts > 0, total.toString());
      assertTrue(total.shuffledRuns > 0, total.toString());
      // timers that are due at the same point in time: their order is not given by the due dates
      assertTrue(perModel.get("TimersDueTogether").tiedTimers > 0, total.toString());
      assertTrue(perModel.get("TimerRace").tiedTimers > 0, total.toString());
      assertTrue(perModel.get("TimersOnADate").tiedTimers > 0, total.toString());
      assertTrue(perModel.get("TimersRepeating").maxTimersDueAtOnce > 1, total.toString());
      // a timer that an earlier timer of the same call disarmed or armed again is left out; the
      // models that have such timers are known
      assertTrue(perModel.get("TimerRace").staleTimers > 0, total.toString());
      assertTrue(perModel.get("TimerGatewayRace").staleTimers > 0, total.toString());
      assertTrue(perModel.get("TimerLoopBehindGateway").staleTimers > 0, total.toString());
      assertTrue(perModel.get("TimerRestartsItsTask").staleTimers > 0, total.toString());
      assertEquals(total.staleTimers, perModel.get("TimerRace").staleTimers + perModel.get(
          "TimerGatewayRace").staleTimers + perModel.get("TimerLoopBehindGateway").staleTimers
          + perModel.get("TimerRestartsItsTask").staleTimers, total.toString());
      // no timer of this group fails; the models of the engine tests have such timers
      assertEquals(0, total.timersFailed, total.toString());
      // cron expressions, a time of day that has passed, a repeating timer with a start
      assertTrue(perModel.get("TimersByCalendar").timersExecuted > 0, total.toString());
      assertTrue(perModel.get("TimersByCalendar").restarts > 0, total.toString());
    });
  }
  
  /* ======================================================================
   * What the runs notice
   * ====================================================================== */
  
  /**
   * An engine with a defect: it executes the timers that are due in the order in which its store
   * returns them. Over a store in memory that is always the same order, so the defect shows only
   * over a store that returns its rows in another order. The runs have to notice it.
   */
  @Test
  public void testTheRunsNoticeAnEngineThatReliesOnTheOrderOfItsRows() {
    final String source = modelsIn(TIMER_MODELS).get("TimersDueTogether");
    final EngineRuns runs = new EngineRuns("TimersDueTogether", source, settings().runs(30)
        .symbolPath(EXAMPLES)) {
      
      @Override
      protected ProcessEngine newEngine(final ProcessModelLoader loader, final BPMNStateStore store,
          final boolean replacement) {
        return new Observed(loader, store) {
          
          @Override
          protected List<DueDeadline> dueDeadlines(final LocalDateTime now) {
            final List<DueDeadline> due = new ArrayList<>();
            for (BPMNInstance instance : getStore().findInstances()) {
              for (BPMNDeadline deadline : instance.getDeadlines()) {
                if (deadline.isDue(now)) {
                  due.add(new DueDeadline(instance, deadline, () -> 0));
                }
              }
            }
            return due;
          }
          
        };
      }
      
    };
    final AssertionError noticed = assertThrows(AssertionError.class, runs::run);
    assertTrue(noticed.getMessage().contains("the instances differ in"), noticed.getMessage());
  }
  
  /**
   * An engine with a defect that shows only after a restart: an engine that replaces another one
   * arms every timer a second late. The runs have to notice it.
   */
  @Test
  public void testTheRunsNoticeAnEngineThatDiffersAfterItHasBeenReplaced() {
    final String source = modelsIn(TIMER_MODELS).get("TimerRestartsItsTask");
    final EngineRuns runs = new EngineRuns("TimerRestartsItsTask", source, settings().runs(30)
        .symbolPath(EXAMPLES)) {
      
      @Override
      protected ProcessEngine newEngine(final ProcessModelLoader loader, final BPMNStateStore store,
          final boolean replacement) {
        return new Observed(loader, store) {
          
          @Override
          protected void putDeadline(final BPMNInstance instance, final BPMNDeadline deadline) {
            super.putDeadline(instance, replacement ? new BPMNDeadline(deadline.getEvent(), deadline
                .getDueAt().plusSeconds(1), deadline.getOccurrence(), deadline.getRetries(),
                deadline.getFailure()) : deadline);
          }
          
        };
      }
      
    };
    final AssertionError noticed = assertThrows(AssertionError.class, runs::run);
    assertTrue(noticed.getMessage().contains("the instances differ in"), noticed.getMessage());
    assertTrue(noticed.getMessage().contains("timer "), noticed.getMessage());
  }
  
  /* ======================================================================
   * What the runs keep away from both engines
   * ====================================================================== */
  
  /**
   * Pins the defect of the front end that {@link EngineRuns#orderFlows} works around. The
   * exclusive split {@code Route} of the model has the flows {@code [big] { [urgent] BigUrgent;
   * [_] BigNormal; }} and {@code [_] Small}. The front end collects the targets of the block by
   * the hash codes of their AST nodes, so the flows of {@code Route} come in changing orders from
   * the same text, and with the order changes which branch an instance takes when both conditions
   * hold. With the loader of the runs the order is the one of the text, always.
   *
   * <p>If this test fails because the plain loader gives one order only, the front end has been
   * corrected and the loader of the runs can go.
   */
  @Test
  public void testTheFrontEndOrdersTheFlowsBehindAFlowBlockByChance() {
    final String source = modelsIn(INTERPRETER_MODELS.resolve("corpus")).get("K06NestedConditions");
    final Set<List<String>> plain = new LinkedHashSet<>();
    final Set<List<String>> ordered = new LinkedHashSet<>();
    for (int i = 0; i < 64; i++) {
      final ProcessModelLoader plainLoader = new ProcessModelLoader().withSymbolPath(
          LANGUAGE_RESOURCES).withDefaultImport(DEFAULT_TYPES);
      plain.add(targetsOf("Route", plainLoader.load(source).orElseThrow()));
      final ProcessModelLoader orderedLoader = new EngineRuns.TextOrderLoader().withSymbolPath(
          LANGUAGE_RESOURCES).withDefaultImport(DEFAULT_TYPES);
      ordered.add(targetsOf("Route", orderedLoader.load(source).orElseThrow()));
    }
    assertTrue(Log.getFindings().stream().noneMatch(finding -> finding.isError()), Log.getFindings()
        .toString());
    System.out.println("[engine-runs] flows of 'Route' in K06NestedConditions over 64 parses:"
        + " plain loader " + plain + ", loader of the runs " + ordered);
    assertTrue(plain.size() > 1, "the plain loader gave one order only: " + plain);
    assertEquals(Set.of(List.of("BigUrgent", "BigNormal", "Small")), ordered);
  }
  
  /** @return the names of the targets of the outgoing flows of a node, in their order */
  protected List<String> targetsOf(final String node, final ASTWorkflowCompilationUnit ast) {
    final ASTFlowElement element = ProcessInterpreterBuilder.buildDefault(ast.getWFProcess())
        .getNodes().stream().filter(candidate -> candidate.getName().equals(node)).findFirst()
        .orElseThrow();
    return element.getOutgoingsList().stream().map(flow -> flow.getTarget().getName()).collect(
        Collectors.toList());
  }
  
  /* ======================================================================
   * Running a group
   * ====================================================================== */
  
  protected EngineRuns.Settings settings() {
    return new EngineRuns.Settings().runs(RUNS).maxCalls(MAX_CALLS).seed(20261204);
  }
  
  /** The models of the language tests are loaded as those tests load them. */
  protected EngineRuns.Settings languageSettings() {
    return settings().symbolPath(LANGUAGE_RESOURCES).defaultImport(DEFAULT_TYPES);
  }
  
  /**
   * @param group the name of the group, for the statistics
   * @param models the sources of the models by their names
   * @param settings how the runs of every model are shaped
   * @param check what the group as a whole has to have covered
   * @return one test per model and a last one for the group
   */
  protected Stream<DynamicTest> explore(final String group, final Map<String, String> models,
      final Supplier<EngineRuns.Settings> settings,
      final BiConsumer<EngineRuns.Coverage, Map<String, EngineRuns.Coverage>> check) {
    final EngineRuns.Coverage total = new EngineRuns.Coverage();
    final List<String> rejected = new ArrayList<>();
    final Map<String, EngineRuns.Coverage> perModel = new LinkedHashMap<>();
    final List<DynamicTest> tests = new ArrayList<>();
    models.forEach((name, source) -> tests.add(DynamicTest.dynamicTest(name, () -> {
      setUp(); // the models share the global state of MontiCore
      final EngineRuns.Coverage coverage = new EngineRuns(name, source, settings.get()).run();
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
      System.out.println("[engine-runs] group '" + group + "': models=" + models.size()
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
   * The tests of this package write most of their models into the test classes as text blocks.
   * They are read from the sources of those classes, so the models of the runs are the ones those
   * tests use, whatever they are changed to.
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
    // a model that one of those tests derives from a text
    final String reminding = models.get("ProcessEngineTimerJobTest.Reminding");
    assertTrue(reminding != null && reminding.contains("after PT1H"), "the model of the timer that"
        + " reminds");
    models.put("ProcessEngineTimerJobTest.Reminding (2 times every PT1H)", reminding.replace(
        "after PT1H", "2 times every PT1H"));
    // a model that uses a class of a class diagram without importing it
    models.put("Unimported", "process Unimported {\n  data order : Order;\n"
        + "  start event Begin;\n  task Work;\n  split xor Expensive;\n  task Approve;\n"
        + "  merge xor Join;\n  end event End;\n\n  Begin -> Work -> Expensive;\n"
        + "  Expensive -> [order.totalCost > 100] Approve -> Join;\n  Expensive -> [_] Join;\n"
        + "  Join -> End;\n}\n");
    return models;
  }
  
}
