/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow.interpreter.RandomRuns.Coverage;
import de.monticore.bpmn.workflow.interpreter.RandomRuns.Settings;
import de.monticore.interpreter.util.NativeStorageSelector;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.symbols.oosymbols._symboltable.OOTypeSymbol;
import de.monticore.types.check.SymTypeExpression;
import de.monticore.types3.SymTypeRelations;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueBoolean;
import de.monticore.values.MCValueDouble;
import de.monticore.values.MCValueInt;
import de.monticore.values.MCValueObject;
import de.se_rwth.commons.logging.Log;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Executes the model corpus with the {@link ProcessInterpreter}: one model per construct of the
 * language and per order that the token game has to keep, cf. the comment at the head of each
 * model. Every model is executed in two kinds of random runs:
 *
 * <ul>
 * <li>in the runs of {@link RandomRuns}, which end with the first step that fails half way,
 * <li>in runs that go on after such a step, with a behavior attached to every node, cf.
 * {@link ObservedRuns#runOn()}.
 * </ul>
 *
 * <p>The runs themselves check what holds in every run, cf. {@link RandomRuns}. What a model is
 * there for is checked by its test, which states what the runs have to have reached: which trace a
 * step had, which messages were logged, how the runs ended. The data objects get values by their
 * type, cf. {@link #valueFor(VariableSymbol, Random)}; unless a test says otherwise, a data object
 * has no value at the start of a run now and then.
 */
public class ProcessInterpreterCorpusTest extends AbstractProcessInterpreterTest {
  
  protected static final String CORPUS = MODELS + "corpus.";
  
  /** Models that the context conditions reject although the grammar allows them. */
  protected static final String REJECTED = MODELS + "corpusrejected.";
  
  protected static final int RUNS = 300;
  
  protected static final int[] INTS = { -1, 0, 0, 1, 2, 3, 4, 7, 12, 25, 150 };
  
  protected static final double[] DOUBLES = { 0.0, 0.25, 0.75, 1.5, 99.5 };
  
  protected static final String[] TEXTS = { "", "a", "abc", "hello" };
  
  /**
   * Runs that also note the trace of every step, which {@link RandomRuns} only compares, and that
   * can go on after a failed step.
   */
  protected static class ObservedRuns extends RandomRuns {
    
    /** How often a step had this trace; kinds without their prefix, elements by their name. */
    protected final Map<String, Integer> traces = new TreeMap<>();
    
    /** The steps of {@link #runOn()} that started from what a failed step left behind. */
    protected int stepsAfterAFailedStep;
    
    /** The behaviors that have been executed in the current run of {@link #runOn()}. */
    protected final List<ASTFlowElement> executed = new ArrayList<>();
    
    protected int executedBehaviors;
    
    protected ObservedRuns(final ASTWFProcess process, final Settings settings) {
      super(process, settings);
    }
    
    @Override
    protected void record(final ProcessInterpreter owner, final ProcessFrame instance,
        final List<String> codes) {
      super.record(owner, instance, codes);
      traces.merge(owner.getTrace(instance).toString().replace("ACTIVITY_", "").replace("EVENT_",
          ""), 1, Integer::sum);
    }
    
    /**
     * Performs runs that {@link #run()} does not: a run goes on with what a step that failed half
     * way left behind, which the interpreter allows, and every node has a behavior. As in
     * {@link #run()}, every step is also taken on an instance of an interpreter that has been built
     * anew for the run: both have to log the same, be in the same state after every step and
     * execute the same behaviors in the same order. An instance that has been terminated or has
     * failed is signalled once more.
     */
    protected Coverage runOn() {
      for (ASTFlowElement node : interpreter.getNodes()) {
        interpreter.setBehavior(node, frame -> executed.add(node));
      }
      for (int run = 0; run < settings.runs; run++) {
        runOnOnce(run);
        coverage.runs++;
      }
      return coverage;
    }
    
    protected void runOnOnce(final int run) {
      // seeds that lie side by side give Random nearly the same first choices, so they are mixed
      final Random random = new Random(new SplittableRandom(settings.seed + run).nextLong());
      // the interpreter of this run only and its one instance, which takes every step as well
      final ProcessInterpreter fresh = ProcessInterpreterBuilder.buildDefault(process);
      final List<ASTFlowElement> expectedExecuted = new ArrayList<>();
      fresh.getNodes().forEach(node -> fresh.setBehavior(node, frame -> expectedExecuted.add(
          node)));
      final ProcessFrame mirror = fresh.newInstance();
      executed.clear();
      final ProcessFrame instance = interpreter.newInstance();
      Log.getFindings().clear();
      
      for (VariableSymbol variable : interpreter.getVariableSymbols()) {
        if (random.nextDouble() < settings.assignProbability) {
          assign(variable, random, fresh, mirror, instance);
        }
      }
      
      fresh.start(mirror);
      final List<String> expected = codesSince(0);
      final List<String> expectedFindings = findingsSince(0);
      final int findings = Log.getFindings().size();
      interpreter.start(instance);
      final String when = "run " + run + " after the start";
      assertEquals(expectedFindings, findingsSince(findings), when + ": what the step logged");
      assertSameState(fresh, mirror, instance, when);
      assertEquals(expectedExecuted, executed, when + ": the behaviors that have been executed");
      record(interpreter, instance, expected);
      boolean failedBefore = !expected.isEmpty();
      
      final List<ASTFlowElement> signals = signalsOf(interpreter);
      for (int step = 0; step < settings.maxSteps && !interpreter.isFinished(instance); step++) {
        final List<ASTFlowElement> enabled = new ArrayList<>(interpreter.getEnabledSignals(
            instance));
        if (enabled.isEmpty()) {
          break;
        }
        final List<ASTFlowElement> notEnabled = new ArrayList<>(signals);
        notEnabled.removeAll(enabled);
        if (random.nextDouble() < settings.changeProbability) {
          for (VariableSymbol variable : interpreter.getVariableSymbols()) {
            if (random.nextBoolean()) {
              assign(variable, random, fresh, mirror, instance);
            }
          }
        }
        final boolean wrong = !notEnabled.isEmpty() && random.nextDouble()
            < settings.wrongSignalProbability;
        final ASTFlowElement signal = wrong ? notEnabled.get(random.nextInt(notEnabled.size()))
            : enabled.get(random.nextInt(enabled.size()));
        
        final int tokensBefore = interpreter.getTokens(instance).size();
        signalBoth(fresh, mirror, instance, signal, "run " + run + " after step " + step + " ("
            + (wrong ? "not enabled: " : "") + interpreter.getQualifiedName(signal) + ")");
        assertEquals(expectedExecuted, executed, "run " + run + " after step " + step
            + ": the behaviors that have been executed");
        coverage.steps++;
        if (failedBefore) {
          stepsAfterAFailedStep++;
        }
        if (wrong) {
          coverage.wrongSignals++;
        }
        else if (interpreter.getTrace(instance).isEmpty() && tokensBefore == interpreter.getTokens(
            instance).size()) {
          // nothing moved: the step failed at once, e.g., on a livelock
          failedBefore = true;
        }
        failedBefore = failedBefore || (!wrong && !Log.getFindings().isEmpty());
      }
      
      if ((interpreter.isTerminated(instance) || interpreter.isFailed(instance)) && !signals
          .isEmpty()) {
        // an instance that has ended this way refuses every further signal
        signalBoth(fresh, mirror, instance, signals.get(random.nextInt(signals.size())), "run "
            + run + " after the end");
        coverage.steps++;
        coverage.wrongSignals++;
      }
      executedBehaviors += executed.size();
      
      if (interpreter.isTerminated(instance)) {
        coverage.terminatedRuns++;
      }
      else if (interpreter.isFailed(instance)) {
        coverage.failedRuns++;
      }
      else if (interpreter.isFinished(instance)) {
        coverage.finishedRuns++;
      }
      else if (interpreter.isDeadlocked(instance)) {
        coverage.deadlockedRuns++;
      }
      Log.getFindings().clear();
    }
    
    /**
     * Signals the element to the instance of the run and to the instance of the interpreter of
     * this run and compares them. Afterwards the log holds what the two steps logged.
     */
    protected void signalBoth(final ProcessInterpreter fresh, final ProcessFrame mirror,
        final ProcessFrame instance, final ASTFlowElement signal, final String when) {
      Log.getFindings().clear();
      signal(fresh, mirror, signal);
      final List<String> expected = codesSince(0);
      final List<String> expectedFindings = findingsSince(0);
      final int findings = Log.getFindings().size();
      signal(interpreter, instance, signal);
      assertEquals(expectedFindings, findingsSince(findings), when + ": what the step logged");
      assertSameState(fresh, mirror, instance, when);
      record(interpreter, instance, expected);
    }
    
  }
  
  /** What the runs over a model reached. */
  protected static class Reached {
    
    /** The runs that end with the first step that fails half way. */
    protected final Coverage coverage;
    
    protected final Map<String, Integer> traces;
    
    /** The runs that go on after a failed step. */
    protected final Coverage onward;
    
    protected final int stepsAfterAFailedStep;
    
    protected final int executedBehaviors;
    
    protected final List<String> limitations;
    
    protected Reached(final ObservedRuns plain, final ObservedRuns onward) {
      this.coverage = plain.coverage;
      this.traces = plain.traces;
      this.onward = onward.coverage;
      this.stepsAfterAFailedStep = onward.stepsAfterAFailedStep;
      this.executedBehaviors = onward.executedBehaviors;
      this.limitations = plain.getInterpreter().getLimitations();
    }
    
    /** @return how many steps had a trace that the pattern finds something in */
    protected int steps(final String regex) {
      final Pattern pattern = Pattern.compile(regex);
      return traces.entrySet().stream().filter(entry -> pattern.matcher(entry.getKey()).find())
          .mapToInt(Map.Entry::getValue).sum();
    }
    
    /** @return how often a message that contains the text has been logged */
    protected int logged(final String text) {
      return count(coverage, text);
    }
    
    /** @return the same for the runs that go on after a failed step */
    protected int loggedOnward(final String text) {
      return count(onward, text);
    }
    
    protected int count(final Coverage runs, final String text) {
      return runs.codes.entrySet().stream().filter(entry -> entry.getKey().contains(text)).mapToInt(
          Map.Entry::getValue).sum();
    }
    
    /** @return the codes that have been logged, without the texts of their messages */
    protected List<String> codes() {
      return coverage.codes.keySet().stream().map(message -> message.replaceFirst(
          "^(?:error|warning) (0x[0-9A-Za-z]+).*$", "$1")).distinct().sorted().toList();
    }
    
    @Override
    public String toString() {
      return coverage + "; going on after failed steps: " + onward + ", stepsAfterAFailedStep="
          + stepsAfterAFailedStep + ", executedBehaviors=" + executedBehaviors + "; limitations="
          + limitations;
    }
    
  }
  
  /** Loads a model of the corpus, which has no findings, and performs the runs on it. */
  protected Reached explore(final String model) {
    return explore(load(CORPUS + model));
  }
  
  /** Performs the runs with the default settings. */
  protected Reached explore(final ASTWFProcess process) {
    return explore(process, new Settings());
  }
  
  /**
   * Performs both kinds of runs on the same AST: the order of the flows through a flow block is not
   * the same in two loads of a model.
   */
  protected Reached explore(final ASTWFProcess process, final Settings settings) {
    settings.runs(RUNS).values(ProcessInterpreterCorpusTest::valueFor);
    final ObservedRuns plain = new ObservedRuns(process, settings);
    plain.run();
    final ObservedRuns onward = new ObservedRuns(process, settings);
    onward.runOn();
    final Reached reached = new Reached(plain, onward);
    System.out.println("[corpus] " + process.getName() + ": " + reached);
    assertEquals(RUNS, reached.coverage.runs, reached.toString());
    assertEquals(RUNS, reached.onward.runs, reached.toString());
    // a run that loses its only token when it starts takes no step at all
    assertTrue(reached.onward.steps > RUNS / 2, reached.toString());
    assertTrue(reached.executedBehaviors >= RUNS, reached.toString());
    return reached;
  }
  
  /** Checks which codes the runs logged: these and no others. */
  protected void assertCodes(final Reached reached, final String... codes) {
    assertEquals(Stream.of(codes).sorted().toList(), reached.codes(), reached.toString());
  }
  
  /**
   * Checks which kinds of trace entries the runs recorded: these and no others.
   *
   * @param kinds the kinds without the prefixes ACTIVITY_ and EVENT_
   */
  protected void assertKinds(final Reached reached, final String... kinds) {
    assertEquals(Stream.of(kinds).sorted().toList(), reached.coverage.traceKinds.keySet().stream()
        .map(kind -> kind.replaceFirst("^(ACTIVITY|EVENT)_", "")).sorted().toList(), reached
            .toString());
  }
  
  /** Checks which limitations the interpreter reports for the model: these codes and no others. */
  protected void assertLimitations(final Reached reached, final String... codes) {
    assertEquals(Stream.of(codes).sorted().toList(), reached.limitations.stream().map(
        limitation -> limitation.substring(0, 9)).distinct().sorted().toList(), reached.toString());
  }
  
  /**
   * Checks that a step of the runs recorded the entries in this order.
   *
   * @param sequence a pattern over the entries of one step, e.g., {@code COMPLETED A, STARTED B}
   */
  protected void assertStep(final Reached reached, final String sequence) {
    assertTrue(reached.steps(sequence) > 0, "no step with '" + sequence + "' in " + reached.traces
        .keySet());
  }
  
  protected int kind(final Reached reached, final String kind) {
    return reached.coverage.traceKind(kind);
  }
  
  /* ======================================================================
   * K01 to K07: sequences, gateways, conditional flows
   * ====================================================================== */
  
  /** A plain sequence; every signal other than the running task is refused. */
  @Test
  public void testK01Sequence() {
    final Reached reached = explore("K01Sequence");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.onward.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_COMPLETED"), reached.toString());
    assertKinds(reached, "STARTED", "COMPLETED", "OCCURRED");
    assertCodes(reached, "0xWFM9204", "0xWFM9205");
  }
  
  /** Every kind of task with its attributes; the interpreter treats them alike. */
  @Test
  public void testK01TaskKinds() {
    final Reached reached = explore("K01TaskKinds");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(7 * RUNS, kind(reached, "ACTIVITY_COMPLETED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205");
  }
  
  /** An exclusive split with a default flow and a back edge: a task ends and starts in one step. */
  @Test
  public void testK02ExclusiveLoop() {
    final Reached reached = explore("K02ExclusiveLoop");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertStep(reached, "COMPLETED Try, STARTED Try");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
    assertEquals(reached.logged("0xWFM9214"), reached.coverage.runsEndedByAnError, reached
        .toString());
    // the token that the failed split consumed is gone; the run goes on from there or is stuck
    assertTrue(reached.onward.deadlockedRuns > 0, reached.toString());
  }
  
  /** An exclusive split without default flow: no true condition loses the token. */
  @Test
  public void testK03ExclusiveNoDefault() {
    final Reached reached = explore("K03ExclusiveNoDefault");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertTrue(reached.logged("0xWFM9208 No outgoing flow of 'Decision'") > RUNS / 10, reached
        .toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9208", "0xWFM9214");
  }
  
  /** An exclusive split with a conditional and a plain flow: the plain one counts as enabled. */
  @Test
  public void testK03ExclusiveUnconditional() {
    final Reached reached = explore("K03ExclusiveUnconditional");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(0, reached.logged("0xWFM9208"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** Conditions behind a parallel split and behind a merge are not evaluated. */
  @Test
  public void testK04ConditionsIgnored() {
    final Reached reached = explore("K04ConditionsIgnored");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertEquals(1, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205");
  }
  
  /** Two flows between the same two tasks: the second task runs twice. */
  @Test
  public void testK04ParallelDuplicateFlow() {
    final Reached reached = explore("K04ParallelDuplicateFlow");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "COMPLETED B, STARTED B, OCCURRED Twice");
    assertEquals(1, reached.coverage.maxTokensOnOneFlow, reached.toString());
  }
  
  /** A parallel merge consumes one token per flow; a second token on a flow stays behind. */
  @Test
  public void testK04ParallelMergeSecondToken() {
    final Reached reached = explore("K04ParallelMergeSecondToken");
    assertEquals(RUNS, reached.coverage.deadlockedRuns, reached.toString());
    assertEquals(RUNS, reached.onward.deadlockedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertStep(reached, "COMPLETED Slow, STARTED After");
  }
  
  /** Tokens that wait on one flow while the event resp. the task behind it is busy. */
  @Test
  public void testK04TwoTokensOnOneFlow() {
    final Reached reached = explore("K04TwoTokensOnOneFlow");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertStep(reached, "OCCURRED Left, OCCURRED Middle, OCCURRED Right, ARMED Gate");
    assertStep(reached, "OCCURRED Gate, ARMED Gate, STARTED Work");
  }
  
  /** An inclusive merge in a loop that waits for a catching event and for a boundary exit. */
  @Test
  public void testK05InclusiveLoop() {
    final Reached reached = explore("K05InclusiveLoop");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertKinds(reached, "STARTED", "COMPLETED", "CANCELLED", "ARMED", "OCCURRED");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9214");
  }
  
  /** An inclusive merge that is reached three times over one branch. */
  @Test
  public void testK05InclusiveMergeSecondToken() {
    final Reached reached = explore("K05InclusiveMergeSecondToken");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(3, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertEquals(4, reached.coverage.maxRunningAtOnce, reached.toString());
  }
  
  /**
   * An inclusive split without default flow: every true condition is taken, none loses the token.
   */
  @Test
  public void testK05InclusiveNoDefault() {
    final Reached reached = explore("K05InclusiveNoDefault");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9208", "0xWFM9214");
  }
  
  /** Default flows without a conditional flow beside them. */
  @Test
  public void testK06DefaultWithoutCondition() {
    final Reached reached = explore("K06DefaultWithoutCondition");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(4 * RUNS, kind(reached, "ACTIVITY_COMPLETED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205");
  }
  
  /** Conditional flows that leave a catching and a throwing event. */
  @Test
  public void testK06EventConditionalFlows() {
    final Reached reached = explore("K06EventConditionalFlows");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(RUNS, kind(reached, "EVENT_ARMED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9208", "0xWFM9214");
  }
  
  /** Flows with two conditions from nested flow blocks; the order of the flows is not stable. */
  @Test
  public void testK06NestedConditions() {
    final Reached reached = explore("K06NestedConditions");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.logged("0xWFM9214") > 0, reached.toString());
    assertEquals(0, reached.logged("0xWFM9208"), reached.toString());
  }
  
  /** A conditional and a default flow leaving a task, written as a flow block. */
  @Test
  public void testK06TaskConditionalFlows() {
    final Reached reached = explore("K06TaskConditionalFlows");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
    // the default branch still starts in the step that could not evaluate the condition
    assertTrue(kind(reached, "ACTIVITY_STARTED") > kind(reached, "ACTIVITY_COMPLETED"), reached
        .toString());
  }
  
  /** Two conditional flows leaving a task without default: both, one or none is taken. */
  @Test
  public void testK06TaskConditionalNoDefault() {
    final Reached reached = explore("K06TaskConditionalNoDefault");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9208", "0xWFM9214");
  }
  
  /** A task with a plain, a conditional and a default outgoing flow. */
  @Test
  public void testK06TaskMixedFlows() {
    final Reached reached = explore("K06TaskMixedFlows");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A task with a plain and a conditional outgoing flow: a false condition is no error. */
  @Test
  public void testK06TaskPlainAndConditional() {
    final Reached reached = explore("K06TaskPlainAndConditional");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A complex split and a complex merge that waits for all its incoming flows. */
  @Test
  public void testK07ComplexGateway() {
    final Reached reached = explore("K07ComplexGateway");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertTrue(reached.coverage.deadlockedRuns > 0, reached.toString());
    assertLimitations(reached, "0xWFM9229");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** The complex merge fires after one branch; the number of activations is set on the AST. */
  @Test
  public void testK07ComplexGatewayWithOneActivation() {
    final ASTWFProcess process = load(CORPUS + "K07ComplexGateway");
    setActivationCount(process, "Sync", "1");
    final Reached reached = explore(process);
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(0, reached.coverage.deadlockedRuns, reached.toString());
    assertEquals(RUNS, reached.coverage.finishedRuns + reached.coverage.runsEndedByAnError, reached
        .toString());
  }
  
  /** A complex merge that needs no token fires until the step is stopped. */
  @Test
  public void testK07ComplexGatewayWithoutActivation() {
    final ASTWFProcess process = load(CORPUS + "K07ComplexGateway");
    setActivationCount(process, "Sync", "0");
    final Reached reached = explore(process, new Settings().maxSteps(3));
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertTrue(reached.logged("0xWFM9203") > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow > 9000, reached.toString());
    // every further step piles up tokens behind the merge
    assertTrue(reached.onward.maxTokensOnOneFlow > 19000, reached.toString());
    assertTrue(reached.stepsAfterAFailedStep > RUNS, reached.toString());
  }
  
  /* ======================================================================
   * K08 to K12: event based gateways, starts, events
   * ====================================================================== */
  
  /** An exclusive event based gateway with two events, reached again through a loop. */
  @Test
  public void testK08EventBasedEvents() {
    final Reached reached = explore("K08EventBasedEvents");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(kind(reached, "EVENT_ARMED") > 2 * RUNS, reached.toString());
    assertEquals(kind(reached, "EVENT_ARMED"), 2 * kind(reached, "EVENT_DISARMED"), reached
        .toString());
    assertKinds(reached, "STARTED", "COMPLETED", "ARMED", "DISARMED", "OCCURRED");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A multi-instance receive task behind an exclusive event based gateway. */
  @Test
  public void testK08EventBasedLoopingReceive() {
    final Reached reached = explore("K08EventBasedLoopingReceive");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(1, reached.coverage.maxIterations, reached.toString());
    assertKinds(reached, "STARTED", "REPEATED", "COMPLETED", "CANCELLED", "ARMED", "DISARMED",
        "OCCURRED");
    // the first completion disarms the event, the event cancels the task
    assertEquals(kind(reached, "ACTIVITY_REPEATED"), kind(reached, "EVENT_DISARMED"), reached
        .toString());
    assertEquals(RUNS, kind(reached, "ACTIVITY_REPEATED") + kind(reached, "ACTIVITY_CANCELLED"),
        reached.toString());
  }
  
  /**
   * The winner at an exclusive event based gateway cancels the others in the order of its flows.
   */
  @Test
  public void testK08EventBasedReceiveTask() {
    final Reached reached = explore("K08EventBasedReceiveTask");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "DISARMED TooLate, DISARMED Alarm, COMPLETED GetCall, STARTED Talk");
    assertStep(reached, "CANCELLED GetCall, DISARMED Alarm, OCCURRED TooLate, STARTED GiveUp");
    assertStep(reached, "CANCELLED GetCall, DISARMED TooLate, OCCURRED Alarm, STARTED Flee");
  }
  
  /** A parallel event based gateway without incoming flow starts on its own. */
  @Test
  public void testK09EventBasedParallelNoStart() {
    final Reached reached = explore("K09EventBasedParallelNoStart");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertKinds(reached, "STARTED", "COMPLETED");
    assertCodes(reached, "0xWFM9204");
  }
  
  /** A compensation handler without incoming flow does not start on its own. */
  @Test
  public void testK09ImplicitStartCompensation() {
    final Reached reached = explore("K09ImplicitStartCompensation");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_STARTED"), reached.toString());
    assertLimitations(reached, "0xWFM9224", "0xWFM9225");
    assertCodes(reached, "0xWFM9204", "0xWFM9207", "0xWFM9210");
  }
  
  /** Gateways and tasks without incoming flow start in model order. */
  @Test
  public void testK09ImplicitStarts() {
    final Reached reached = explore("K09ImplicitStarts");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > 0, reached.toString());
    assertEquals(4, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9207", "0xWFM9208", "0xWFM9214");
    // the rest of the level starts although the split before it lost its token
    assertTrue(reached.stepsAfterAFailedStep > RUNS, reached.toString());
    assertTrue(reached.onward.finishedRuns > RUNS / 2, reached.toString());
  }
  
  /** A start event without trigger next to one with a trigger: only the plain one occurs. */
  @Test
  public void testK10PlainAndTriggeredStart() {
    final Reached reached = explore("K10PlainAndTriggeredStart");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertKinds(reached, "STARTED", "COMPLETED", "OCCURRED");
    assertTrue(reached.logged("0xWFM9205") > 0, reached.toString());
  }
  
  /** Start events with triggers in two lanes belong to one level. */
  @Test
  public void testK10StartsInLanes() {
    final Reached reached = explore("K10StartsInLanes");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "EVENT_ARMED"), reached.toString());
    assertEquals(RUNS, kind(reached, "EVENT_DISARMED"), reached.toString());
  }
  
  /** Start events with triggers in two sub-processes: one disarms only those of its own level. */
  @Test
  public void testK10SubProcessTriggeredStarts() {
    final Reached reached = explore("K10SubProcessTriggeredStarts");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "EVENT_DISARMED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9211");
  }
  
  /** Two start events without trigger: both occur when the instance starts. */
  @Test
  public void testK10TwoPlainStarts() {
    final Reached reached = explore("K10TwoPlainStarts");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertEquals(4 * RUNS, kind(reached, "EVENT_OCCURRED"), reached.toString());
  }
  
  /** Several start events with triggers: the first that occurs disarms the others. */
  @Test
  public void testK10TwoTriggeredStarts() {
    final Reached reached = explore("K10TwoTriggeredStarts");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.steps("ARMED ByLetter, ARMED ByPhone, ARMED Monthly"), reached
        .toString());
    assertStep(reached, "DISARMED ByLetter, DISARMED Monthly, OCCURRED ByPhone");
    assertEquals(2 * RUNS, kind(reached, "EVENT_DISARMED"), reached.toString());
  }
  
  /** End events with triggers: each only occurs and consumes its token. */
  @Test
  public void testK11EndEvents() {
    final Reached reached = explore("K11EndEvents");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(5 * RUNS, kind(reached, "EVENT_OCCURRED"), reached.toString());
    assertLimitations(reached, "0xWFM9225", "0xWFM9228");
  }
  
  /** Every kind of intermediate event in one chain. */
  @Test
  public void testK11IntermediateEvents() {
    final Reached reached = explore("K11IntermediateEvents");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(6 * RUNS, kind(reached, "EVENT_ARMED"), reached.toString());
    assertEquals(13 * RUNS, kind(reached, "EVENT_OCCURRED"), reached.toString());
    assertLimitations(reached, "0xWFM9225", "0xWFM9227", "0xWFM9228");
  }
  
  /** A compensation boundary event cannot be triggered, its handler never starts. */
  @Test
  public void testK12BoundaryCompensation() {
    final Reached reached = explore("K12BoundaryCompensation");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_STARTED"), reached.toString());
    assertLimitations(reached, "0xWFM9224", "0xWFM9225");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9210");
  }
  
  /** Boundary events on a task; a non-interrupting one occurs repeatedly. */
  @Test
  public void testK12BoundaryOnTask() {
    final Reached reached = explore("K12BoundaryOnTask");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 4, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow >= 2, reached.toString());
    assertLimitations(reached, "0xWFM9227", "0xWFM9228");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207");
  }
  
  /** An interrupting boundary event whose flow leads back to its own task. */
  @Test
  public void testK12BoundaryRestartsOwner() {
    final Reached reached = explore("K12BoundaryRestartsOwner");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "CANCELLED Attempt, OCCURRED Retry, STARTED Attempt");
    assertEquals(kind(reached, "ACTIVITY_CANCELLED"), reached.steps("CANCELLED Attempt"), reached
        .toString());
  }
  
  /* ======================================================================
   * K13 to K17: sub-processes, errors, terminate
   * ====================================================================== */
  
  /** A sub-process without incoming flow beside a start event never starts. */
  @Test
  public void testK13EventSubProcess() {
    final Reached reached = explore("K13EventSubProcess");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, kind(reached, "ACTIVITY_STARTED"), reached.toString());
    assertEquals(0, kind(reached, "EVENT_ARMED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205");
  }
  
  /** A sub-process that is executed inside completes on its own. */
  @Test
  public void testK13SubProcessEmbedded() {
    final Reached reached = explore("K13SubProcessEmbedded");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2, reached.coverage.maxRunningAtOnce, reached.toString());
    assertTrue(reached.logged("0xWFM9211") > 0, reached.toString());
  }
  
  /** A sub-process without start event: every inner node without incoming flow starts. */
  @Test
  public void testK13SubProcessNoStartEvent() {
    final Reached reached = explore("K13SubProcessNoStartEvent");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(3, reached.coverage.maxRunningAtOnce, reached.toString());
    assertEquals(1, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertTrue(reached.logged("0xWFM9211") > 0, reached.toString());
  }
  
  /** A sub-process in which nothing starts: it starts and completes in the same step. */
  @Test
  public void testK13SubProcessNothingStarts() {
    final Reached reached = explore("K13SubProcessNothingStarts");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.steps("STARTED Idle, COMPLETED Idle, STARTED After"), reached
        .toString());
    assertEquals(0, reached.logged("0xWFM9211"), reached.toString());
  }
  
  /** Sub-processes without inner nodes: the environment completes them like tasks. */
  @Test
  public void testK13SubProcessOpaque() {
    final Reached reached = explore("K13SubProcessOpaque");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 4, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207");
  }
  
  /** A sub-process in a sub-process with the same task name on every level. */
  @Test
  public void testK14NestedSubProcess() {
    final Reached reached = explore("K14NestedSubProcess");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(3, reached.coverage.maxRunningAtOnce, reached.toString());
    assertTrue(reached.logged("0xWFM9211") > 0, reached.toString());
  }
  
  /** Sub-processes that ended in the same step are completed in the order they started. */
  @Test
  public void testK14SubProcessEndOrder() {
    final Reached reached = explore("K14SubProcessEndOrder");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached,
        "COMPLETED Second, STARTED AfterSecond, COMPLETED First, STARTED AfterFirst");
  }
  
  /** An error end event caught by the boundary event of its own sub-process. */
  @Test
  public void testK15ErrorCaughtFirstLevel() {
    final Reached reached = explore("K15ErrorCaughtFirstLevel");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertStep(reached,
        "OCCURRED Invalid, CANCELLED Audit, CANCELLED Validate, OCCURRED OnInvalid, STARTED Fix");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211", "0xWFM9214");
  }
  
  /** An error of the inner sub-process caught by the boundary event of the outer one. */
  @Test
  public void testK15ErrorCaughtSecondLevel() {
    final Reached reached = explore("K15ErrorCaughtSecondLevel");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertStep(reached, "OCCURRED Invalid, CANCELLED Log, CANCELLED Inner, CANCELLED Watch, "
        + "DISARMED Pause, CANCELLED Outer, OCCURRED OnInvalid, STARTED Fix");
    // triggered from outside, the boundary event cancels the inner sub-process before its content
    assertStep(reached, "CANCELLED Watch, CANCELLED Inner, CANCELLED Check, CANCELLED Log, "
        + "DISARMED Pause, CANCELLED Outer, OCCURRED OnInvalid, STARTED Fix");
  }
  
  /** An error that no boundary event catches: the instance fails. */
  @Test
  public void testK15ErrorNotCaught() {
    final Reached reached = explore("K15ErrorNotCaught");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.failedRuns > RUNS / 10, reached.toString());
    assertStep(reached, "OCCURRED Invalid, CANCELLED Validate, CANCELLED Beside, DISARMED Pause");
    assertLimitations(reached, "0xWFM9228");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9206", "0xWFM9207", "0xWFM9211",
        "0xWFM9214");
    assertEquals(reached.onward.failedRuns, reached.loggedOnward("0xWFM9206"), reached.toString());
  }
  
  /** An error end event on the level of the process: nothing can catch it. */
  @Test
  public void testK15ErrorOnProcessLevel() {
    final Reached reached = explore("K15ErrorOnProcessLevel");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertTrue(reached.coverage.failedRuns > RUNS / 4, reached.toString());
    assertStep(reached, "OCCURRED Broken, CANCELLED Beside, DISARMED Pause");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9206", "0xWFM9214");
  }
  
  /** Boundary events on a sub-process that holds tasks, a waiting timer and a resting token. */
  @Test
  public void testK16BoundaryOnSubProcess() {
    final Reached reached = explore("K16BoundaryOnSubProcess");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow >= 2, reached.toString());
    assertStep(reached,
        "CANCELLED Draft, CANCELLED Review, DISARMED Cooldown, CANCELLED Work, OCCURRED Abort");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211");
  }
  
  /** What a boundary event, a terminate and an error cancel, in the order it became active. */
  @Test
  public void testK16CancelOrder() {
    final Reached reached = explore("K16CancelOrder");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "CANCELLED Earlier, (CANCELLED (Kill|Break), )*CANCELLED Later, "
        + "DISARMED FastTimer, DISARMED SlowTimer, CANCELLED Work, OCCURRED Abort, STARTED CleanUp");
    assertStep(reached, "OCCURRED Stop, CANCELLED Earlier, (CANCELLED Break, )?CANCELLED Later, "
        + "DISARMED FastTimer, DISARMED SlowTimer, COMPLETED Work, STARTED After");
    assertStep(reached, "OCCURRED Broken, CANCELLED Earlier, (CANCELLED Kill, )?CANCELLED Later, "
        + "DISARMED FastTimer, DISARMED SlowTimer, CANCELLED Work, OCCURRED OnOops, STARTED Fix");
    assertEquals(0, reached.steps("CANCELLED Later, .*CANCELLED Earlier"), reached.toString());
    assertEquals(0, reached.steps("DISARMED SlowTimer, .*DISARMED FastTimer"), reached.toString());
  }
  
  /** An end event with several triggers of which one is 'terminate' does not terminate. */
  @Test
  public void testK17TerminateInMultipleTrigger() {
    final Reached reached = explore("K17TerminateInMultipleTrigger");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(0, reached.coverage.terminatedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_COMPLETED"), reached.toString());
    assertLimitations(reached, "0xWFM9228");
  }
  
  /** A terminate end event inside a sub-process cancels only that sub-process. */
  @Test
  public void testK17TerminateInSubProcess() {
    final Reached reached = explore("K17TerminateInSubProcess");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    // the task that is completed first ends the search; the timer is disarmed if it still waits
    assertEquals(RUNS, reached.steps("OCCURRED Found, CANCELLED Look(Left|Right), "
        + "(DISARMED Patience, )?COMPLETED Search, STARTED Report"), reached.toString());
    assertStep(reached,
        "OCCURRED Found, CANCELLED LookRight, DISARMED Patience, COMPLETED Search, STARTED Report");
    assertStep(reached,
        "OCCURRED Found, CANCELLED LookLeft, DISARMED Patience, COMPLETED Search, STARTED Report");
    assertStep(reached, "OCCURRED Found, CANCELLED Look(Left|Right), COMPLETED Search");
  }
  
  /** A terminate end event on the level of the process; later signals are refused. */
  @Test
  public void testK17TerminateProcess() {
    final Reached reached = explore("K17TerminateProcess");
    assertEquals(RUNS, reached.coverage.terminatedRuns, reached.toString());
    assertEquals(RUNS, reached.onward.terminatedRuns, reached.toString());
    assertStep(reached,
        "OCCURRED Stop, CANCELLED Earlier, CANCELLED Later, DISARMED FastTimer, DISARMED SlowTimer");
    assertEquals(RUNS, reached.logged("0xWFM9206"), reached.toString());
    assertEquals(RUNS, reached.loggedOnward("0xWFM9206"), reached.toString());
  }
  
  /* ======================================================================
   * K18 to K21: loops, multi-instance activities, call activities, special sub-processes
   * ====================================================================== */
  
  /** A standard loop on a sub-process: every iteration instantiates the inner flow again. */
  @Test
  public void testK18LoopSubProcess() {
    final Reached reached = explore("K18LoopSubProcess");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_REPEATED") > RUNS / 2, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9211", "0xWFM9214");
  }
  
  /** A loop 'until' with a maximum of five iterations. */
  @Test
  public void testK18LoopUntilMax() {
    final Reached reached = explore("K18LoopUntilMax");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(4, reached.coverage.maxIterations, reached.toString());
    assertEquals(RUNS, kind(reached, "ACTIVITY_STARTED"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
    // a data object without value makes the loop repeat, the failed step leaves the task running
    assertTrue(reached.stepsAfterAFailedStep > 0, reached.toString());
    assertEquals(RUNS, reached.onward.finishedRuns, reached.toString());
  }
  
  /** A loop 'until' without maximum. */
  @Test
  public void testK18LoopUntilNoMax() {
    final Reached reached = explore("K18LoopUntilNoMax");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 5, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A loop 'while' with a maximum of three iterations; a false condition skips the task. */
  @Test
  public void testK18LoopWhileMax() {
    final Reached reached = explore("K18LoopWhileMax");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_STARTED") < 2 * reached.coverage.finishedRuns, reached
        .toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A loop 'while' without maximum. */
  @Test
  public void testK18LoopWhileNoMax() {
    final Reached reached = explore("K18LoopWhileNoMax");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 5, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A loop 'while' on a sub-process: a false condition skips it without instantiating it. */
  @Test
  public void testK18LoopWhileSubProcess() {
    final Reached reached = explore("K18LoopWhileSubProcess");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(1, reached.coverage.maxIterations, reached.toString());
    assertStep(reached, "^\\[OCCURRED Start, STARTED After\\]$");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9211", "0xWFM9214");
  }
  
  /** A looping task with boundary events: the interrupting one resets the counter. */
  @Test
  public void testK18LoopWithBoundary() {
    final Reached reached = explore("K18LoopWithBoundary");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 2, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow >= 2, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9214");
  }
  
  /** A task that repeats keeps its place among the running activities, a restarted one does not. */
  @Test
  public void testK18RepeatKeepsPosition() {
    final Reached reached = explore("K18RepeatKeepsPosition");
    assertTrue(reached.coverage.terminatedRuns > RUNS / 2, reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
    assertStep(reached, "OCCURRED Stop, CANCELLED Restarting, CANCELLED Looping, CANCELLED Beside");
    assertStep(reached, "OCCURRED Stop, CANCELLED Looping, CANCELLED Beside, CANCELLED Restarting");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9206", "0xWFM9214");
  }
  
  /** A number of instances that reads an attribute of an object of a class diagram. */
  @Test
  public void testK19MultiInstanceAttribute() {
    final Reached reached = explore("K19MultiInstanceAttribute");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 6, reached.toString());
    assertTrue(reached.logged("0xWFM9201") > RUNS / 10, reached.toString());
    assertCodes(reached, "0xWFM9201", "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** One instance per element of a list, a set, a map or an array. */
  @Test
  public void testK19MultiInstanceCollection() {
    final Reached reached = explore("K19MultiInstanceCollection");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
    assertTrue(reached.logged("0xWFM9212") > RUNS / 10, reached.toString());
    assertTrue(reached.logged("0xWFM9213") > RUNS / 10, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9212", "0xWFM9213");
  }
  
  /** A completion condition ends a multi-instance task early. */
  @Test
  public void testK19MultiInstanceCompletion() {
    final Reached reached = explore("K19MultiInstanceCompletion");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(4, reached.coverage.maxIterations, reached.toString());
    assertLimitations(reached, "0xWFM9223");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A fixed number of three instances. */
  @Test
  public void testK19MultiInstanceCount() {
    final Reached reached = explore("K19MultiInstanceCount");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_REPEATED"), reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
  }
  
  /** A number of instances that is evaluated again at every completion. */
  @Test
  public void testK19MultiInstanceExpression() {
    final Reached reached = explore("K19MultiInstanceExpression");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 6, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A collection that is a number: the task is skipped and the step stops behind it. */
  @Test
  public void testK19MultiInstanceNoCollection() {
    final Reached reached = explore("K19MultiInstanceNoCollection");
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertEquals(1, reached.coverage.maxTokensOnOneFlow, reached.toString());
    assertCodes(reached, "0xWFM9212", "0xWFM9213");
    // going on, the next step takes the token that the failed step left behind the task
    assertTrue(reached.onward.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.onward.traceKind("ACTIVITY_COMPLETED") > RUNS / 2, reached.toString());
    assertTrue(reached.stepsAfterAFailedStep > RUNS, reached.toString());
  }
  
  /** A multi-instance sub-process: the inner flow is instantiated once per instance. */
  @Test
  public void testK19MultiInstanceSubProcess() {
    final Reached reached = explore("K19MultiInstanceSubProcess");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, kind(reached, "ACTIVITY_REPEATED"), reached.toString());
    assertEquals(1, reached.coverage.maxIterations, reached.toString());
    assertTrue(reached.logged("0xWFM9211") > 0, reached.toString());
  }
  
  /** A collection that names no data object at all. */
  @Test
  public void testK19MultiInstanceUnknownCollection() {
    final Reached reached = explore("K19MultiInstanceUnknownCollection");
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertEquals(RUNS, reached.logged("0xWFM9212"), reached.toString());
    assertCodes(reached, "0xWFM9212");
    assertTrue(reached.onward.finishedRuns > RUNS / 2, reached.toString());
  }
  
  /** No instance at all: the task is skipped without a trace entry. */
  @Test
  public void testK19MultiInstanceZero() {
    final Reached reached = explore("K19MultiInstanceZero");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.steps("^\\[COMPLETED Before, STARTED After\\]$"), reached
        .toString());
    assertEquals(2 * RUNS, kind(reached, "ACTIVITY_STARTED"), reached.toString());
  }
  
  /** The process that the call activities of the next model refer to. */
  @Test
  public void testK20Callee() {
    final Reached reached = explore("K20Callee");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertLimitations(reached);
  }
  
  /** Call activities are opaque; the called process has to be loaded before. */
  @Test
  public void testK20Caller() {
    loadModel(CORPUS + "K20Callee");
    final Reached reached = explore("K20Caller");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 4, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_REPEATED") > RUNS / 4, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow >= 2, reached.toString());
    assertLimitations(reached, "0xWFM9220");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207");
  }
  
  /** Ad-hoc sub-processes: all inner tasks start at once. */
  @Test
  public void testK21AdHoc() {
    final Reached reached = explore("K21AdHoc");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(3, reached.coverage.maxRunningAtOnce, reached.toString());
    assertLimitations(reached, "0xWFM9222");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9211");
  }
  
  /** A transaction with a cancel end event and a cancel boundary event. */
  @Test
  public void testK21Transaction() {
    final Reached reached = explore("K21Transaction");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 4, reached.toString());
    assertLimitations(reached, "0xWFM9221", "0xWFM9226");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211", "0xWFM9214");
  }
  
  /* ======================================================================
   * K22 to K26: data, inline gateways, lanes, models that are not sound, combinations
   * ====================================================================== */
  
  /** A condition that assigns to an attribute of an object: its evaluation always fails. */
  @Test
  public void testK22AttributeAssign() {
    final Reached reached = explore("K22AttributeAssign");
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertTrue(reached.logged("0xWFM9201") > RUNS / 2, reached.toString());
    assertTrue(reached.logged("0xWFM9214") > RUNS / 10, reached.toString());
    assertCodes(reached, "0xWFM9201", "0xWFM9214");
    // going on, the condition counts as false and the default flow has been taken
    assertTrue(reached.onward.finishedRuns > RUNS / 2, reached.toString());
  }
  
  /** Conditions that assign to data objects. */
  @Test
  public void testK22ConditionAssigns() {
    final Reached reached = explore("K22ConditionAssigns");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** Conditions with an increment and a compound assignment. */
  @Test
  public void testK22ConditionIncrements() {
    final Reached reached = explore("K22ConditionIncrements");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.logged("0xWFM9214 An expression reads the data object(s) [tries]") > 0,
        reached.toString());
    assertEquals(0, reached.logged("[count]"), reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** Conditions over attributes of objects of a class diagram, also nested ones. */
  @Test
  public void testK22DataObjectAttributes() {
    final Reached reached = explore("K22DataObjectAttributes");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertTrue(reached.logged("0xWFM9201") > RUNS / 10, reached.toString());
    assertTrue(reached.logged("0xWFM9214") > RUNS / 10, reached.toString());
    assertCodes(reached, "0xWFM9201", "0xWFM9204", "0xWFM9205", "0xWFM9208", "0xWFM9214");
  }
  
  /** Data objects of the primitive types and of the type String, and a data store. */
  @Test
  public void testK22DataTypes() {
    final Reached reached = explore("K22DataTypes");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertEquals(4, reached.coverage.maxRunningAtOnce, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A data object that is declared inside a sub-process is a variable like any other. */
  @Test
  public void testK22SubProcessData() {
    final ASTWFProcess process = load(CORPUS + "K22SubProcessData");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    assertEquals(List.of("inner"), interpreter.getVariableSymbols().stream().map(
        VariableSymbol::getName).toList());
    final Reached reached = explore(process);
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9211", "0xWFM9214");
  }
  
  /** Complex gateways written inline; the order of the flows is not stable. */
  @Test
  public void testK23InlineComplexMerge() {
    final Reached reached = explore("K23InlineComplexMerge");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertTrue(reached.coverage.deadlockedRuns > RUNS / 10, reached.toString());
    assertLimitations(reached, "0xWFM9229");
  }
  
  /** Inline event based gateways as merges; the order of the flows is not stable. */
  @Test
  public void testK23InlineEventGateways() {
    final Reached reached = explore("K23InlineEventGateways");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "COMPLETED [CD], STARTED After");
    // the second token waits if the task is still running, and starts the task once more
    assertStep(reached, "COMPLETED After, STARTED After");
    assertEquals(7 * RUNS, kind(reached, "ACTIVITY_COMPLETED"), reached.toString());
  }
  
  /** An exclusive event based gateway written inline. */
  @Test
  public void testK23InlineEventSplit() {
    final Reached reached = explore("K23InlineEventSplit");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(2 * RUNS, kind(reached, "EVENT_ARMED"), reached.toString());
    assertEquals(RUNS, kind(reached, "EVENT_DISARMED"), reached.toString());
  }
  
  /** Tasks, a catching and a throwing event race behind an inline event based gateway. */
  @Test
  public void testK23InlineEventSplitOddTargets() {
    final Reached reached = explore("K23InlineEventSplitOddTargets");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.steps(
        "ARMED Paid, OCCURRED Noted, STARTED Call, STARTED Mail, STARTED File"), reached
            .toString());
    assertKinds(reached, "STARTED", "REPEATED", "COMPLETED", "CANCELLED", "ARMED", "DISARMED",
        "OCCURRED");
  }
  
  /** Inline gateways of the three plain kinds, each as split and as merge. */
  @Test
  public void testK23InlineGateways() {
    final Reached reached = explore("K23InlineGateways");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertEquals(3, reached.coverage.maxRunningAtOnce, reached.toString());
    assertTrue(reached.logged("0xWFM9214") > 0, reached.toString());
  }
  
  /** Lanes, also nested, only group nodes. */
  @Test
  public void testK23Lanes() {
    final Reached reached = explore("K23Lanes");
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > RUNS / 4, reached.toString());
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211");
  }
  
  /** A parallel merge that waits for a branch that never comes. */
  @Test
  public void testK24Deadlock() {
    final Reached reached = explore("K24Deadlock");
    assertEquals(0, reached.coverage.finishedRuns, reached.toString());
    assertTrue(reached.coverage.deadlockedRuns > RUNS / 2, reached.toString());
    assertEquals(RUNS, reached.coverage.deadlockedRuns + reached.coverage.runsEndedByAnError,
        reached.toString());
    assertEquals(RUNS, reached.onward.deadlockedRuns, reached.toString());
  }
  
  /** A cycle of two gateways: the token circles until the step is stopped. */
  @Test
  public void testK24Livelock() {
    final Reached reached = explore("K24Livelock");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertTrue(reached.logged("0xWFM9203") > RUNS / 10, reached.toString());
    assertCodes(reached, "0xWFM9203", "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /** A cycle through a task that its loop condition skips. */
  @Test
  public void testK24LivelockSkippedLoop() {
    final Reached reached = explore("K24LivelockSkippedLoop");
    assertTrue(reached.coverage.finishedRuns > RUNS / 4, reached.toString());
    assertTrue(reached.logged("0xWFM9203") > RUNS / 10, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 5, reached.toString());
    assertCodes(reached, "0xWFM9203", "0xWFM9204", "0xWFM9205", "0xWFM9214");
  }
  
  /**
   * Lanes, loops, a sub-process with boundary events, a multi-instance task, inclusive gateways.
   */
  @Test
  public void testK25Combination() {
    final Reached reached = explore("K25Combination");
    assertTrue(reached.coverage.finishedRuns > RUNS / 2, reached.toString());
    assertTrue(reached.coverage.maxIterations >= 5, reached.toString());
    assertTrue(reached.coverage.maxTokensOnOneFlow >= 3, reached.toString());
    assertKinds(reached, "STARTED", "REPEATED", "COMPLETED", "CANCELLED", "OCCURRED");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211", "0xWFM9214");
  }
  
  /** A looping sub-process with an event based gateway, a terminate and a boundary event. */
  @Test
  public void testK26Combination() {
    final Reached reached = explore("K26Combination");
    assertTrue(reached.coverage.finishedRuns > RUNS / 10, reached.toString());
    assertTrue(reached.coverage.deadlockedRuns > RUNS / 4, reached.toString());
    assertEquals(2, reached.coverage.maxIterations, reached.toString());
    assertKinds(reached, "STARTED", "REPEATED", "COMPLETED", "CANCELLED", "ARMED", "DISARMED",
        "OCCURRED");
    assertCodes(reached, "0xWFM9204", "0xWFM9205", "0xWFM9207", "0xWFM9211", "0xWFM9214");
  }
  
  /* ======================================================================
   * Models that the context conditions reject
   * ====================================================================== */
  
  /**
   * Loads a model that does not pass the context conditions.
   *
   * @param model the name of the model
   * @param codes the codes of the context conditions that reject it
   */
  protected ASTWFProcess loadRejected(final String model, final String... codes) {
    final ASTWFProcess process = loadModel(REJECTED + model).getWFProcess();
    assertEquals(Stream.of(codes).sorted().toList(), Log.getFindings().stream().map(
        finding -> finding.getMsg().substring(0, 9)).distinct().sorted().toList());
    Log.getFindings().clear();
    return process;
  }
  
  /**
   * A terminate end event that is executed as implicit start: the next node still starts. The
   * state that has ended and lists a running activity again is also rebuilt slot by slot.
   */
  @Test
  public void testR01TerminateImplicitStartProcess() {
    final Reached reached = explore(loadRejected("R01TerminateImplicitStartProcess", "0xWFM2006",
        "0xWFM2009"));
    assertEquals(RUNS, reached.steps("^\\[STARTED A, OCCURRED Stop, CANCELLED A, STARTED B\\]$"),
        reached.toString());
    // the instance has been terminated and lists B as running
    assertEquals(1, reached.coverage.maxRunningAtOnce, reached.toString());
    assertEquals(1, reached.onward.maxRunningAtOnce, reached.toString());
    assertTrue(reached.coverage.restoredInstances > 0, reached.toString());
    // every signal is refused; the one for B, which is listed as running, ends the run
    assertCodes(reached, "0xWFM9206");
    assertEquals(RUNS, reached.logged("0xWFM9206 The process instance has been terminated, 'B'"),
        reached.toString());
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertEquals(RUNS, reached.onward.terminatedRuns, reached.toString());
    assertEquals(RUNS, reached.loggedOnward("0xWFM9206"), reached.toString());
    assertTrue(reached.onward.codes.keySet().stream().allMatch(message -> message.contains(
        "0xWFM9206")), reached.toString());
  }
  
  /** The same inside a sub-process, which goes on with the node that started afterwards. */
  @Test
  public void testR02TerminateImplicitStartSubProcess() {
    final Reached reached = explore(loadRejected("R02TerminateImplicitStartSubProcess",
        "0xWFM2009"));
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertEquals(RUNS, reached.steps(
        "STARTED Work, STARTED A, OCCURRED Stop, CANCELLED A, STARTED B"), reached.toString());
  }
  
  /** An error end event as implicit start, caught: a task starts in a cancelled sub-process. */
  @Test
  public void testR03ErrorImplicitStartCaught() {
    final Reached reached = explore(loadRejected("R03ErrorImplicitStartCaught", "0xWFM2009"));
    assertEquals(RUNS, reached.coverage.finishedRuns, reached.toString());
    assertStep(reached, "CANCELLED A, CANCELLED Work, OCCURRED OnOops, STARTED B");
    assertTrue(reached.logged("0xWFM9207") > 0, reached.toString());
  }
  
  /**
   * An error end event as implicit start of the process: the failed instance starts a task. The
   * state that has failed and lists a running activity again is also rebuilt slot by slot.
   */
  @Test
  public void testR04ErrorImplicitStartProcess() {
    final Reached reached = explore(loadRejected("R04ErrorImplicitStartProcess", "0xWFM2006",
        "0xWFM2009"));
    assertEquals(RUNS, reached.steps("^\\[STARTED A, OCCURRED Broken, CANCELLED A, STARTED B\\]$"),
        reached.toString());
    // the instance has failed and lists B as running
    assertEquals(1, reached.coverage.maxRunningAtOnce, reached.toString());
    assertEquals(1, reached.onward.maxRunningAtOnce, reached.toString());
    assertEquals(RUNS, kind(reached, "ACTIVITY_CANCELLED"), reached.toString());
    assertTrue(reached.coverage.restoredInstances > 0, reached.toString());
    // every signal is refused; the one for B, which is listed as running, ends the run
    assertCodes(reached, "0xWFM9206");
    assertEquals(RUNS, reached.coverage.runsEndedByAnError, reached.toString());
    assertEquals(RUNS, reached.onward.failedRuns, reached.toString());
    assertEquals(RUNS, reached.onward.traceKind("ACTIVITY_CANCELLED"), reached.toString());
    assertEquals(RUNS, reached.loggedOnward("0xWFM9206"), reached.toString());
  }
  
  /** An intermediate throwing event with the trigger 'terminate' terminates the instance. */
  @Test
  public void testR05TerminateThrowEvent() {
    final Reached reached = explore(loadRejected("R05TerminateThrowEvent", "0xWFM2014"));
    assertEquals(RUNS, reached.coverage.terminatedRuns, reached.toString());
    assertTrue(kind(reached, "ACTIVITY_CANCELLED") > 0, reached.toString());
    assertEquals(RUNS, reached.logged("0xWFM9206"), reached.toString());
  }
  
  /* ======================================================================
   * Values
   * ====================================================================== */
  
  /**
   * A value by the type of the data object. Unlike the default values of {@link RandomRuns}, an
   * object of a class of a class diagram gets a map of its attributes, of which some are missing,
   * hold a value of another type or hold nothing; a collection is now and then a set, a map, an
   * array, a text or nothing at all.
   */
  protected static Optional<MCValue> valueFor(final VariableSymbol variable, final Random random) {
    final SymTypeExpression type = SymTypeRelations.normalize(variable.getType());
    if (NativeStorageSelector.isStoredAsBoolean(type)) {
      return Optional.of(new MCValueBoolean(random.nextBoolean()));
    }
    if (NativeStorageSelector.isStoredAsInt(type)) {
      return Optional.of(new MCValueInt(INTS[random.nextInt(INTS.length)]));
    }
    if (NativeStorageSelector.isStoredAsDouble(type)) {
      return Optional.of(new MCValueDouble(DOUBLES[random.nextInt(DOUBLES.length)]));
    }
    return Optional.of(new MCValueObject(objectFor(type, random, 0)));
  }
  
  /** A plain Java value for a type of the model: a text, a collection or a map of attributes. */
  protected static Object objectFor(final SymTypeExpression type, final Random random,
      final int depth) {
    if (NativeStorageSelector.isStoredAsBoolean(type)) {
      return random.nextBoolean();
    }
    if (NativeStorageSelector.isStoredAsInt(type)) {
      return INTS[random.nextInt(INTS.length)];
    }
    if (NativeStorageSelector.isStoredAsDouble(type)) {
      return DOUBLES[random.nextInt(DOUBLES.length)];
    }
    final String name = type.print();
    if (name.equals("String") || name.endsWith(".String")) {
      return TEXTS[random.nextInt(TEXTS.length)];
    }
    if (name.startsWith("List") || name.startsWith("Set") || name.startsWith("Collection")) {
      return collectionFor(random);
    }
    final Map<String, Object> attributes = new LinkedHashMap<>();
    if (type.hasTypeInfo() && depth < 2) {
      // the attributes of a class of a class diagram are fields
      final List<VariableSymbol> declared = new ArrayList<>(type.getTypeInfo().getVariableList());
      if (type.getTypeInfo() instanceof OOTypeSymbol classSymbol) {
        declared.addAll(classSymbol.getFieldList());
      }
      for (VariableSymbol attribute : declared) {
        final int choice = random.nextInt(12);
        if (choice == 0) {
          continue; // the object lacks the attribute
        }
        // an attribute may hold a value of another type or nothing at all
        attributes.put(attribute.getName(), choice == 1 ? "no fitting value"
            : choice == 2 ? null
            : objectFor(SymTypeRelations.normalize(attribute.getType()), random, depth + 1));
      }
    }
    return attributes;
  }
  
  /** A list of texts, or what else a data object of a collection type may hold. */
  protected static Object collectionFor(final Random random) {
    final List<Object> elements = new ArrayList<>();
    for (int i = random.nextInt(4); i > 0; i--) {
      elements.add(TEXTS[random.nextInt(TEXTS.length)]);
    }
    switch (random.nextInt(10)) {
      case 0: // a map counts by its entries
        final Map<String, Object> entries = new LinkedHashMap<>();
        elements.forEach(element -> entries.put("key" + entries.size(), element));
        return entries;
      case 1: // an array by its length
        return elements.toArray();
      case 2: // not a collection at all
        return "no collection";
      case 3:
        return new LinkedHashSet<>(elements);
      case 4: // an object slot that holds nothing
        return null;
      default:
        return elements;
    }
  }
  
}
