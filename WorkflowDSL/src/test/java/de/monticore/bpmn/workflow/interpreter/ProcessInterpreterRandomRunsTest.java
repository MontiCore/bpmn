/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.trafos.AddNameToInlineFlowNodes;
import de.monticore.bpmn.trafos.AddSequenceFlowToFlowNodes;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTWFGateway;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow.interpreter.RandomRuns.Coverage;
import de.monticore.bpmn.workflow.interpreter.RandomRuns.Settings;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueFactory;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Executes models with the {@link ProcessInterpreter} in random runs, cf. {@link RandomRuns}, which
 * checks after every step what holds in every run. Every test checks that its runs reached what
 * the model is there for; runs that probed nothing would pass as well.
 */
public class ProcessInterpreterRandomRunsTest extends AbstractProcessInterpreterTest {
  
  protected static final int RUNS = 300;
  
  /** The codes of the messages that refuse a signal. */
  protected static final Set<String> REFUSALS = Set.of("0xWFM9204", "0xWFM9205", "0xWFM9206",
      "0xWFM9207", "0xWFM9210", "0xWFM9211");
  
  /** Performs the runs with the default settings. */
  protected Coverage explore(final ASTWFProcess process) {
    return explore(process, new Settings());
  }
  
  /**
   * Performs runs in which a fifth of the signals is not enabled, instead of 8 percent. The
   * message of a refused event (0xWFM9205) prints the state of the instance; that is how a test
   * sees which activities were running at once and where tokens rested. A test that asks for
   * several such states, or for one that few runs pass, needs more of these messages than the
   * default settings yield in 300 runs.
   */
  protected Coverage exploreWithMoreRefusals(final ASTWFProcess process) {
    return explore(process, new Settings().wrongSignalProbability(0.2));
  }
  
  /** Performs the runs and checks what the runs of every model have to cover. */
  protected Coverage explore(final ASTWFProcess process, final Settings settings) {
    final Coverage coverage = new RandomRuns(process, settings.runs(RUNS)).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    assertEquals(RUNS, coverage.runs, coverage.toString());
    assertTrue(coverage.steps > RUNS / 2, coverage.toString());
    assertTrue(coverage.wrongSignals > 0, coverage.toString());
    assertTrue(coverage.restoredInstances > 0, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") > 0, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_COMPLETED") > 0, coverage.toString());
    // signals that are not enabled have been refused
    assertTrue(logged(coverage, "0xWFM9204") > 0, coverage.toString());
    return coverage;
  }
  
  /**
   * @return how often a message that contains the text has been logged, be the text a code, a part
   * of a message or a part of the state that the message of a refused event prints
   */
  protected int logged(final Coverage coverage, final String text) {
    return coverage.code(text);
  }
  
  /**
   * @return the codes of what went wrong inside the steps, i.e., all codes that have been logged
   * but those of refused signals, which leave the instance as it was and end no run
   */
  protected List<String> stepErrors(final Coverage coverage) {
    return coverage.codes.keySet().stream().map(message -> message.replaceFirst(
        "(?s)^(?:error|warning) (0x[0-9A-Za-z]+).*$", "$1")).filter(code -> !REFUSALS.contains(
            code)).distinct().sorted().toList();
  }
  
  /**
   * Checks that nothing went wrong in any step but that an expression read a data object without
   * a value (0xWFM9214), which happened: a data object has no value at the start of every tenth
   * run.
   */
  protected void assertOnlyMissingValuesEndRuns(final Coverage coverage) {
    assertEquals(List.of("0xWFM9214"), stepErrors(coverage), coverage.toString());
    assertTrue(coverage.runsEndedByAnError > 0, coverage.toString());
  }
  
  /**
   * Checks that every run finished, unless an expression read a data object without a value, and
   * that both happened.
   */
  protected void assertFinishedUnlessAValueIsMissing(final Coverage coverage) {
    assertOnlyMissingValuesEndRuns(coverage);
    assertTrue(coverage.finishedRuns > 0, coverage.toString());
    assertEquals(RUNS, coverage.finishedRuns + coverage.runsEndedByAnError, coverage.toString());
  }
  
  /** @return how often a message that the pattern finds something in has been logged */
  protected int loggedMatching(final Coverage coverage, final String regex) {
    final Pattern pattern = Pattern.compile(regex);
    return coverage.codes.entrySet().stream().filter(entry -> pattern.matcher(entry.getKey())
        .find()).mapToInt(Map.Entry::getValue).sum();
  }
  
  /* ======================================================================
   * The models of the basic scenarios
   * ====================================================================== */
  
  @Test
  public void testSimpleProcess() {
    final Coverage coverage = explore(load(MODELS + "SimpleProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205") > 0, coverage.toString());
  }
  
  @Test
  public void testGatewayProcess() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    // both branches have been taken: the texts of refused signals print the running activity
    assertTrue(logged(coverage, "running=Approve;") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Reject;") > 0, coverage.toString());
    // the data object of the condition has no value: one message, and the run ends
    assertEquals(coverage.runsEndedByAnError, logged(coverage, "0xWFM9214"), coverage.toString());
  }
  
  @Test
  public void testParallelProcess() {
    final Coverage coverage = explore(load(MODELS + "ParallelProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // a branch waits at the merge for the other one
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
  }
  
  @Test
  public void testEventProcess() {
    final Coverage coverage = explore(load(MODELS + "EventProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'OfferReceived'") > 0, coverage.toString());
  }
  
  /* ======================================================================
   * The examples of the engine
   * ====================================================================== */
  
  @Test
  public void testExampleApproval() {
    final Coverage coverage = explore(loadExample("Approval"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // the timeout interrupts the approval, the reminder does not
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // reminders that are due while one is being sent wait as tokens
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207") > 0, coverage.toString());
  }
  
  @Test
  public void testExampleDeadlock() {
    final Coverage coverage = explore(loadExample("Deadlock"));
    // no run finishes: it gets stuck, unless it ended before at a condition that reads no value
    assertEquals(0, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.deadlockedRuns > 0, coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
    assertEquals(RUNS, coverage.deadlockedRuns + coverage.runsEndedByAnError, coverage.toString());
  }
  
  @Test
  public void testExampleMonthlyTimesheet() {
    final Coverage coverage = explore(loadExample("MonthlyTimesheet"));
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    // the loops are taken and the boundary events of both kinds occur
    assertTrue(coverage.steps > 20 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207") > 0, coverage.toString());
  }
  
  @Test
  public void testExampleOrder() {
    final Coverage coverage = explore(loadExample("Order"));
    assertFinishedUnlessAValueIsMissing(coverage);
  }
  
  /* ======================================================================
   * Models for what the others do not reach
   * ====================================================================== */
  
  /** Start events with a trigger and their alternatives, throwing and catching events. */
  @Test
  public void testStartEvents() {
    final Coverage coverage = explore(load(MODELS + "StartEvents"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // both start events are armed, one occurs, the other one is disarmed; later 'Pause' is armed
    assertEquals(3 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertEquals(5 * RUNS, coverage.traceKind("EVENT_OCCURRED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'ByMessage'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'ByTimer'") > 0, coverage.toString());
  }
  
  /** Boundary events of all kinds and conditional flows of a task with a default flow. */
  @Test
  public void testBoundaryEvents() {
    final Coverage coverage = explore(load(MODELS + "BoundaryEvents"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    // the task passes its token on along two conditional flows at once
    assertTrue(coverage.maxRunningAtOnce >= 3, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Undo'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9210 Boundary event 'Undo'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214") > 0, coverage.toString());
  }
  
  /** Conditions without default flows and conditions that cannot be evaluated. */
  @Test
  public void testConditions() {
    final Coverage coverage = explore(load(MODELS + "Conditions"));
    assertTrue(coverage.finishedRuns > RUNS / 8, coverage.toString());
    assertTrue(coverage.runsEndedByAnError > RUNS / 8, coverage.toString());
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_ARMED") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9201") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9208 No outgoing flow of 'Choice'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9208 No outgoing flow of 'High'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [b]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [n]") > 0,
        coverage.toString());
  }
  
  /** A condition that assigns to a data object. */
  @Test
  public void testAssignment() {
    final Coverage coverage = explore(load(MODELS + "Assignment"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    // the loop is taken
    assertTrue(coverage.traceKind("ACTIVITY_COMPLETED") > 2 * RUNS, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [limit]") > 0,
        coverage.toString());
    // the data object that the condition assigns to needs no value
    assertEquals(0, logged(coverage, "[count"), coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
  }
  
  /** A start event without a trigger next to one with a trigger; the order of waiting events. */
  @Test
  public void testMixedStartEvents() {
    final Coverage coverage = explore(load(MODELS + "MixedStartEvents"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // 'Early' and 'Late' are armed in every run, the start event with a trigger never is
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(0, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'ByMessage'") > 0, coverage.toString());
    // both events wait at once, 'Early' first although 'Late' is declared first
    assertTrue(logged(coverage, "waiting=Early, Late]") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "waiting=Late, Early]"), coverage.toString());
  }
  
  /** Tokens that rest on several flows at once; activities that start in another order. */
  @Test
  public void testTokenOrder() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "TokenOrder"));
    assertTrue(coverage.finishedRuns > 0, coverage.toString());
    assertTrue(coverage.deadlockedRuns > 0, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 3, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // a token in front of 'Hold' does not arm it again while it is waiting
    assertTrue(coverage.traceKind("EVENT_ARMED") > RUNS / 2, coverage.toString());
    assertTrue(loggedMatching(coverage, "tokens=[^;]*FromTockToHold, FromTockToHold[^;]*;"
        + " running=[^;]*; waiting=Hold") > 0, coverage.toString());
    // a flow that gets another token stays where it is among the flows with tokens
    assertTrue(loggedMatching(coverage,
        "tokens=(FromTickToRemind, )+FromTickToRemind, FromTockToHold") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage,
        "tokens=(FromTockToHold, )+FromTockToHold, FromTickToRemind") > 0, coverage.toString());
    // 'Work' started before 'Remind', which is declared first
    assertTrue(logged(coverage, "running=Work, Remind;") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "running=Remind, Work;"), coverage.toString());
  }
  
  /** Which flows a task, an exclusive split and an event take, depending on the conditions. */
  @Test
  public void testConditionalFlows() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "ConditionalFlows"));
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    // next to its unconditional flow 'Work' takes its conditional flow or its default flow
    assertTrue(logged(coverage, "running=Always, Sometimes;") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Always, Otherwise;") > 0, coverage.toString());
    // the exclusive split takes the first flow whose condition holds, also if the next one holds
    assertTrue(loggedMatching(coverage, "running=[^;]*[ =]Big[,;]") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "running=[^;]*Positive") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "running=[^;]*Rest") > 0, coverage.toString());
    assertEquals(0, loggedMatching(coverage, "running=[^;]*[ =]Big[,;][^;]*Positive"), coverage
        .toString());
    assertEquals(0, loggedMatching(coverage, "running=[^;]*Positive[^;]*[ =]Big[,;]"), coverage
        .toString());
    // a flow into the block needs the condition in front of the block and its own, if it has one
    assertTrue(loggedMatching(coverage, "running=[^;]*Nested(Big, NestedSmall|Small, NestedBig)")
        > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "running=[^;]*NestedSmall;") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "running=[^;]*Plain") > 0, coverage.toString());
    // a condition that reads two data objects reports all of them that have no value
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [extra, n]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [extra]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [n]") > 0,
        coverage.toString());
  }
  
  /** A level without start events: tasks, a gateway and events start on their own. */
  @Test
  public void testImplicitStart() {
    final ASTWFProcess process = loadModel(MODELS + "ImplicitStart").getWFProcess();
    // the CoCos want an incoming flow at an intermediate event; the interpreter starts it as well
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().startsWith(
        "0xWFM2020")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Coverage coverage = explore(process);
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    // the catching event is armed and the other event occurs when the instance starts
    assertEquals(RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertTrue(coverage.traceKind("EVENT_OCCURRED") > RUNS, coverage.toString());
    assertTrue(coverage.maxRunningAtOnce >= 3, coverage.toString());
    // the task that compensates never starts, its boundary event never occurs
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Revert'") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "running=Revert"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9210 Boundary event 'Undo'") > 0, coverage.toString());
  }
  
  /** Inline gateways and a level without start events. */
  @Test
  public void testInlineGateways() {
    final Coverage coverage = explore(load(MODELS + "InlineGateways"));
    assertFinishedUnlessAValueIsMissing(coverage);
    // the three branches run at once and wait at the merge for each other
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
    // the process has no events at all
    assertEquals(0, coverage.traceKind("EVENT_OCCURRED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Left'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Right'") > 0, coverage.toString());
  }
  
  /** Sub-processes without inner nodes and their boundary events. */
  @Test
  public void testOpaqueSubProcess() {
    final Coverage coverage = explore(load(MODELS + "OpaqueSubProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Stop'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Booking'") > 0, coverage.toString());
  }
  
  /** Gateways that pass a token in a circle until the interpreter gives up. */
  @Test
  public void testLivelock() {
    final Coverage coverage = explore(load(MODELS + "Livelock"));
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9203") > RUNS / 4, coverage.toString());
    // a run ends when the token circles, or before at the condition if it reads no value
    assertEquals(List.of("0xWFM9203", "0xWFM9214"), stepErrors(coverage), coverage.toString());
    assertEquals(coverage.runsEndedByAnError, logged(coverage, "0xWFM9203") + logged(coverage,
        "0xWFM9214"), coverage.toString());
    assertEquals(RUNS, coverage.finishedRuns + coverage.runsEndedByAnError, coverage.toString());
  }
  
  /**
   * Conditions that do not pass the CoCos. What the type check reports about a condition and what
   * goes wrong when its calculation is built has to show when the condition is evaluated, not when
   * the interpreter is built.
   */
  @Test
  public void testIllTypedConditions() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedConditions").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    Log.getFindings().clear();
    
    final Coverage coverage = new RandomRuns(process, new Settings().runs(RUNS)).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    // every run ends when it starts, at one of the two conditions
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9202") > RUNS / 4, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9201") > RUNS / 4, coverage.toString());
    assertEquals(RUNS, logged(coverage, "0xWFM9201") + logged(coverage, "0xWFM9202") + logged(
        coverage, "0xWFM9214"), coverage.toString());
    // the type check reported the condition that does not type, in every run that evaluated it
    assertEquals(logged(coverage, "0xWFM9201"), logged(coverage, "0xB0113"), coverage.toString());
  }
  
  /**
   * A model whose symbol table has not been completed: its data objects have no type. An
   * interpreter warns when it is built and leaves the data objects out; a condition over such a
   * data object fails when it is evaluated. The runs build two interpreters before they begin,
   * hence two warnings.
   */
  @Test
  public void testDataObjectsWithoutType() {
    final ASTWFProcess process = parseOnly(MODELS + "GatewayProcess", true);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    
    final RandomRuns runs = new RandomRuns(process, new Settings().runs(RUNS));
    final List<String> warnings = Log.getFindings().stream().filter(Finding::isWarning).map(
        Finding::getMsg).toList();
    assertEquals(2, warnings.size(), Log.getFindings().toString());
    assertTrue(warnings.get(0).startsWith("0xWFM9200 No type for data object 'amount'"), warnings
        .toString());
    assertEquals(warnings.get(0), warnings.get(1));
    assertTrue(runs.getInterpreter().getVariableSymbols().isEmpty());
    
    final Coverage coverage = runs.run();
    System.out.println("[runs] " + process.getName() + " without types: " + coverage);
    // every run completes 'Check' and ends at the condition, which cannot be evaluated
    assertEquals(RUNS, coverage.runs, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertEquals(RUNS, logged(coverage, "0xWFM9201"), coverage.toString());
    // the data object is not known, so it is not missed either
    assertEquals(0, logged(coverage, "0xWFM9214"), coverage.toString());
  }
  
  /* ======================================================================
   * Activities and scopes: the examples of the engine
   * ====================================================================== */
  
  @Test
  public void testExampleValidation() {
    final Coverage coverage = explore(loadExample("Validation"));
    assertFinishedUnlessAValueIsMissing(coverage);
    // the error end event interrupts the sub-process, or the environment triggers its handler
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 2, coverage.toString());
    // the review has two instances
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 8, coverage.toString());
    assertEquals(1, coverage.maxIterations, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Validate'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnInvalid'") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Validate, CheckData;") > 0, coverage.toString());
  }
  
  @Test
  public void testExampleOrderToDeliveryWorkflow() {
    final Coverage coverage = explore(loadExample("OrderToDeliveryWorkflow"), new Settings().values(
        this::orderToDeliveryValue));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    // one instance of the check per ordered product, three at most
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxIterations, coverage.toString());
    // the sub-process in the lane is executed inside
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'ShipOrder'") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=ShipOrder, SecurePackageWithTape;") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "0xWFM9210 Boundary event 'PossibleCancellation'") > 0, coverage
        .toString());
    // an object of the class diagram without value
    assertTrue(logged(coverage, "0xWFM9214") > 0, coverage.toString());
  }
  
  /** Objects of the class diagram of the example, given as plain data like in its scripts. */
  protected Optional<MCValue> orderToDeliveryValue(final VariableSymbol variable,
      final Random random) {
    final Map<String, Object> attributes = new LinkedHashMap<>();
    switch (variable.getName()) {
      case "order":
        attributes.put("orderID", "O-1");
        attributes.put("numberOfOrderedProducts", random.nextInt(4));
        break;
      case "checker":
        attributes.put("allProductsAvailable", random.nextBoolean());
        break;
      case "agreement":
        attributes.put("isOrderPickedUp", random.nextBoolean());
        break;
      default:
        return RandomRuns.defaultValue(variable, random);
    }
    return Optional.of(MCValueFactory.createMIValueOfNativeObject(attributes));
  }
  
  /* ======================================================================
   * Activities and scopes: loops and multi-instance activities
   * ====================================================================== */
  
  /** A loop that is checked before an iteration, with a maximum. */
  @Test
  public void testStandardLoop() {
    final ASTWFProcess process = load(MODELS + "StandardLoop");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    // the task repeats while the condition holds and ends with its third iteration at the latest
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 2, coverage.toString());
    assertEquals(2, coverage.maxIterations, coverage.toString());
    // a condition that does not hold when the task is to start skips the task
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") < RUNS, coverage.toString());
    assertEquals(coverage.traceKind("ACTIVITY_STARTED"), coverage.traceKind("ACTIVITY_COMPLETED"),
        coverage.toString());
    // without a value the condition cannot be evaluated: the task is skipped after the error
    assertEquals(coverage.runsEndedByAnError, logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [more]"), coverage.toString());
  }
  
  /** A loop that is checked before an iteration, without a maximum. */
  @Test
  public void testLoopWhileNoMax() {
    final Coverage coverage = explore(load(MODELS + "LoopWhileNoMax"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS, coverage.toString());
    assertTrue(coverage.maxIterations > 10, coverage.toString());
    // 'After' starts in every run that finishes, 'Poll' only if its condition holds
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") > coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") < 2 * coverage.finishedRuns, coverage
        .toString());
  }
  
  /** A loop that is checked after an iteration, with a maximum. */
  @Test
  public void testLoopUntilMax() {
    final ASTWFProcess process = load(MODELS + "LoopUntilMax");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    // the task is entered whatever its condition says and ends with its fourth iteration
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 2, coverage.toString());
    assertEquals(3, coverage.maxIterations, coverage.toString());
    // a condition that cannot be evaluated does not hold, so the task repeats after the error
    assertEquals(coverage.runsEndedByAnError, logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [ok]"), coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > coverage.runsEndedByAnError, coverage
        .toString());
  }
  
  /** A loop that is checked after an iteration, without a maximum, with boundary events. */
  @Test
  public void testLoopUntilNoMax() {
    final Coverage coverage = explore(load(MODELS + "LoopUntilNoMax"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS, coverage.toString());
    assertTrue(coverage.maxIterations > 4, coverage.toString());
    // the interrupting boundary event cancels the task with its iterations, then it starts anew
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") > 4 * RUNS, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Timeout'") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Retry, Nudge;") > 0, coverage.toString());
  }
  
  /** Sub-processes that repeat, one of them until the interpreter gives up. */
  @Test
  public void testLoopSubProcess() {
    final Coverage coverage = explore(load(MODELS + "LoopSubProcess"));
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Pay'") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Pay, Charge;") > 0, coverage.toString());
    // 'Spin' repeats on its own; after 10001 rounds, two per iteration, the interpreter gives up
    assertTrue(logged(coverage, "0xWFM9203") > RUNS / 4, coverage.toString());
    assertEquals(5000, coverage.maxIterations, coverage.toString());
    // its condition cannot be evaluated: it repeats once more and the step ends
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [ok]") > 0,
        coverage.toString());
    assertEquals(logged(coverage, "0xWFM9203") + logged(coverage, "0xWFM9214"),
        coverage.runsEndedByAnError, coverage.toString());
  }
  
  /** A multi-instance task with a fixed number of instances. */
  @Test
  public void testMultiInstance() {
    final Coverage coverage = explore(load(MODELS + "MultiInstance"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_REPEATED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(1, coverage.maxIterations, coverage.toString());
  }
  
  /** A multi-instance task whose number of instances is an expression. */
  @Test
  public void testMultiInstanceExpression() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceExpression");
    final Coverage coverage = explore(process);
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS, coverage.toString());
    assertTrue(coverage.maxIterations > 5, coverage.toString());
    // 'Tally' starts in every run that finishes, 'Vote' only if there is at least one voter
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") > coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_STARTED") < 2 * coverage.finishedRuns, coverage
        .toString());
    // without a value the number is 0 after the error, so the task is skipped
    assertEquals(coverage.runsEndedByAnError, logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [voters]"), coverage.toString());
  }
  
  /** Multi-instance tasks with one instance per element of a data object. */
  @Test
  public void testMultiInstanceCollection() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceCollection");
    final Coverage coverage = explore(process);
    // one instance per element of the list, three at most
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxIterations, coverage.toString());
    // every run ends at a task whose number of instances cannot be determined
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9213 The data object 'label'") > RUNS / 4, coverage
        .toString());
    assertTrue(logged(coverage, "0xWFM9212 The data object 'label'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9212 The data object 'nothing'") > RUNS / 4, coverage
        .toString());
    // the list has no value
    assertTrue(logged(coverage, "0xWFM9212 The data object 'items'") > 0, coverage.toString());
  }
  
  /** A multi-instance task with a completion condition. */
  @Test
  public void testMultiInstanceCompletion() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceCompletion");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    // five instances at most, fewer if the completion condition holds before
    assertEquals(4, coverage.maxIterations, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") < 4 * RUNS, coverage.toString());
    // a completion condition that cannot be evaluated does not hold, the instances go on
    assertEquals(coverage.runsEndedByAnError, logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [enough]"), coverage.toString());
  }
  
  /** A completion condition next to a number of instances that cannot always be evaluated. */
  @Test
  public void testMultiInstanceConditions() {
    final Coverage coverage = explore(load(MODELS + "MultiInstanceConditions"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    // the task has more than one instance in the runs in which the share is 1, 2, 3 or 5
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > 0, coverage.toString());
    assertTrue(coverage.maxIterations >= 4, coverage.toString());
    // the division by zero, when the task is to start or when it is completed
    assertTrue(logged(coverage, "0xWFM9201 Evaluation of an expression failed") > RUNS / 20,
        coverage.toString());
    assertEquals(logged(coverage, "0xWFM9201") + logged(coverage, "0xWFM9214"),
        coverage.runsEndedByAnError, coverage.toString());
  }
  
  /** Call activities with boundary events and a loop marker. */
  @Test
  public void testCallActivity() {
    final Coverage coverage = explore(load(MODELS + "CallActivity"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 4, coverage.toString());
    assertEquals(1, coverage.maxIterations, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Delegate'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Failed'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Slow'") > 0, coverage.toString());
  }
  
  /* ======================================================================
   * Activities and scopes: sub-processes
   * ====================================================================== */
  
  /** A sub-process in a sub-process; levels with, without and with unreachable start nodes. */
  @Test
  public void testNestedSubProcess() {
    final Coverage coverage = explore(load(MODELS + "NestedSubProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // four sub-processes and six tasks start and end in every run
    assertEquals(10 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(10 * RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    // both start events of 'Inner' are armed, one occurs, the other one is disarmed
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertTrue(logged(coverage, "running=Outer, Inner; waiting=Mail, Late]") > 0, coverage
        .toString());
    // the tasks of 'Loose' without incoming flow start on their own
    assertEquals(4, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=Outer, Loose, Left, Right;") > 0, coverage.toString());
    // 'Idle' ends in the step it starts in
    assertEquals(0, logged(coverage, "Idle;"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Idle'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Outer'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Inner'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Loose'") > 0, coverage.toString());
  }
  
  /** Of two sub-processes that have ended, the one that started first is completed first. */
  @Test
  public void testSubProcessEndOrder() {
    final Coverage coverage = explore(load(MODELS + "SubProcessEndOrder"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(4 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // an event that is refused right after the start prints what is running then
    assertTrue(logged(coverage, "running=AfterFirst, AfterSecond;") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "running=AfterSecond, AfterFirst;"), coverage.toString());
  }
  
  /** The same when the sub-process that started first is also declared first. */
  @Test
  public void testSubProcessEndModelOrder() {
    final Coverage coverage = explore(load(MODELS + "SubProcessEndModelOrder"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(4 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=AfterFirst, AfterSecond;") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "running=AfterSecond, AfterFirst;"), coverage.toString());
  }
  
  /** A sub-process that is kept active by nothing but a token that rests inside it. */
  @Test
  public void testStuckSubProcess() {
    final Coverage coverage = explore(load(MODELS + "StuckSubProcess"));
    // only the boundary event ends the sub-process, so every run takes that way
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") >= RUNS, coverage.toString());
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
    assertTrue(logged(coverage, "tokens=FromOnlyToBoth; running=Stuck; waiting=]") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'After'") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "running=After"), coverage.toString());
  }
  
  /** A transaction and an ad-hoc sub-process with inner nodes. */
  @Test
  public void testTransactionAndAdHocSubProcess() {
    final ASTWFProcess process = load(MODELS + "TransactionAdHoc");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 2, coverage.toString());
    assertTrue(logged(coverage, "running=Booking, Reserve;") > 0, coverage.toString());
    // two tasks of the ad-hoc sub-process start at once
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=Prepare, Pick, Pack;") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Booking'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Prepare'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnCancel'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [fine]") > 0,
        coverage.toString());
  }
  
  /** A boundary event interrupts a sub-process whose content started against the model order. */
  @Test
  public void testCancelOrder() {
    final Coverage coverage = explore(load(MODELS + "CancelOrder"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS, coverage.toString());
    assertEquals(4, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    // 'Earlier' started before 'Later' and 'FastTimer' waits before 'SlowTimer'
    assertTrue(loggedMatching(coverage, "running=Work, Earlier, Later[,;]") > 0, coverage
        .toString());
    assertEquals(0, loggedMatching(coverage, "running=[^;]*Later[^;]*Earlier"), coverage
        .toString());
    assertTrue(logged(coverage, "waiting=FastTimer, SlowTimer]") > 0, coverage.toString());
    assertEquals(0, logged(coverage, "waiting=SlowTimer, FastTimer]"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Abort'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Work'") > 0, coverage.toString());
  }
  
  /* ======================================================================
   * Activities and scopes: terminate and errors
   * ====================================================================== */
  
  /** A terminate end event on the level of the process. */
  @Test
  public void testTerminateEvent() {
    final Coverage coverage = explore(load(MODELS + "TerminateEvent"));
    assertEquals(RUNS, coverage.terminatedRuns, coverage.toString());
    assertEquals(0, coverage.finishedRuns, coverage.toString());
    // what is still running is cancelled, the event that is still waiting is disarmed
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 2, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS / 4, coverage.toString());
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=Earlier, Later, Short;") > 0, coverage.toString());
    // every run ends with a signal that the terminated instance refuses
    assertEquals(RUNS, logged(coverage, "0xWFM9206"), coverage.toString());
  }
  
  /** A terminate end event inside a sub-process. */
  @Test
  public void testTerminateInSubProcess() {
    final Coverage coverage = explore(load(MODELS + "TerminateInSubProcess"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(0, coverage.terminatedRuns, coverage.toString());
    assertEquals(0, logged(coverage, "0xWFM9206"), coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS / 4, coverage.toString());
    assertEquals(7, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=Beside, Search, Earlier, Later, Find, Deep, Dig;") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Search'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Deep'") > 0, coverage.toString());
  }
  
  /** An error end event on the level of the process: nobody can catch the error. */
  @Test
  public void testErrorEndEvent() {
    final ASTWFProcess process = load(MODELS + "ErrorEndEvent");
    final Coverage coverage = explore(process);
    assertTrue(coverage.failedRuns > RUNS / 4, coverage.toString());
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    // a run fails or finishes, unless the condition that decides it reads no value
    assertOnlyMissingValuesEndRuns(coverage);
    assertEquals(coverage.runsEndedByAnError, logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [valid]"), coverage.toString());
    assertEquals(RUNS, coverage.failedRuns + coverage.finishedRuns + coverage.runsEndedByAnError,
        coverage.toString());
    // every run that failed ends with a signal that the instance refuses
    assertEquals(coverage.failedRuns, logged(coverage, "0xWFM9206"), coverage.toString());
  }
  
  /** An error that passes the inner sub-process and is caught at the outer one. */
  @Test
  public void testErrorTwoLevels() {
    final Coverage coverage = explore(load(MODELS + "ErrorTwoLevels"));
    assertFinishedUnlessAValueIsMissing(coverage);
    assertEquals(0, coverage.failedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > 2 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS / 4, coverage.toString());
    assertEquals(5, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "running=Outer, Watch, Inner, Record, Check;") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "running=Fix;") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnInvalid'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnOther'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Outer'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Inner'") > 0, coverage.toString());
  }
  
  /** An error that passes two levels and is caught by nobody. */
  @Test
  public void testErrorNotCaught() {
    final Coverage coverage = explore(load(MODELS + "ErrorNotCaught"));
    assertTrue(coverage.failedRuns > RUNS / 8, coverage.toString());
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertOnlyMissingValuesEndRuns(coverage);
    assertEquals(RUNS, coverage.failedRuns + coverage.finishedRuns + coverage.runsEndedByAnError,
        coverage.toString());
    assertEquals(coverage.failedRuns, logged(coverage, "0xWFM9206"), coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > 0, coverage.toString());
    assertEquals(4, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnAny'") > 0, coverage.toString());
  }
  
  /**
   * End events without incoming flow inside sub-processes without start events. The CoCos reject
   * them; the interpreter executes them like any node without incoming flow, and the nodes behind
   * them still start although the sub-process has been ended.
   */
  @Test
  public void testLooseEndEventsInSubProcess() {
    final ASTWFProcess process = loadModel(MODELS + "LooseEndEventsInSubProcess").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().matches(
        "0xWFM20\\d\\d .*")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Coverage coverage = explore(process);
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertEquals(0, coverage.terminatedRuns + coverage.failedRuns, coverage.toString());
    // the terminate event cancels the task before it, the error cancels the sub-process
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") >= 3 * RUNS, coverage.toString());
    // the task behind the error end event runs in a sub-process that is not running anymore
    assertTrue(logged(coverage, "running=AfterError, Repair;") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'OnOops'") > 0, coverage.toString());
  }
  
  /**
   * End events without incoming flow on the level of the process, which has no start events. The
   * instance has been terminated and has failed when it has started, and the task that started
   * after that is listed as running. The runs can rebuild such a state since they apply the end
   * of an instance before its running activities; the exact trace is checked in
   * {@code ProcessInterpreterActivitiesTest#testStartingGoesOnAfterTheInstanceHasEnded}.
   */
  @Test
  public void testLooseEndEvents() {
    final ASTWFProcess process = loadModel(MODELS + "LooseEndEvents").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().matches(
        "0xWFM20\\d\\d .*")), Log.getFindings().toString());
    Log.getFindings().clear();
    
    final Coverage coverage = new RandomRuns(process, new Settings().runs(RUNS)).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    assertEquals(RUNS, coverage.runs, coverage.toString());
    // the three tasks start when the instance starts, the two end events cancel one each
    assertEquals(3 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_CANCELLED"), coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_OCCURRED"), coverage.toString());
    assertEquals(0, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
    // every signal is refused, also the one for the task that is listed as running, which ends
    // the run
    assertEquals(List.of(), stepErrors(coverage), coverage.toString());
    assertEquals(coverage.steps, logged(coverage, "0xWFM9206"), coverage.toString());
    assertEquals(RUNS, logged(coverage,
        "0xWFM9206 The process instance has been terminated, 'After'"), coverage.toString());
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertTrue(coverage.wrongSignals > 0, coverage.toString());
    // the state that has ended and has a running activity again has been written slot by slot
    assertTrue(coverage.restoredInstances > 0, coverage.toString());
  }
  
  /* ======================================================================
   * Inclusive, complex and event based gateways; events of every kind
   * ====================================================================== */
  
  /** A message and a timer race behind an exclusive event based gateway. */
  @Test
  public void testExampleOffer() {
    final Coverage coverage = explore(loadExample("Offer"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // both events are armed in every run, the one that occurs disarms the other one
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertEquals(0, coverage.traceKind("ACTIVITY_CANCELLED"), coverage.toString());
    // each event won some runs; the one that lost cannot be triggered anymore
    assertTrue(logged(coverage, "0xWFM9205 Event 'Paid' is not enabled in state BPMNState[tokens=;"
        + " running=Cancel; waiting=]") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Expired' is not enabled in state BPMNState["
        + "tokens=; running=Ship; waiting=]") > 0, coverage.toString());
  }
  
  /** An inclusive split with a default flow and the inclusive merge behind it. */
  @Test
  public void testExampleShipment() {
    final ASTWFProcess process = loadExample("Shipment");
    final Coverage coverage = exploreWithMoreRefusals(process);
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // both extras, and no extra at all
    assertTrue(logged(coverage, "running=BookCourier, AddPadding;") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=StandardHandling;") > 0, coverage.toString());
    // the merge holds the token of one extra while the other one is running
    assertTrue(loggedMatching(coverage, "tokens=From(BookCourier|AddPadding)ToExtrasDone;"
        + " running=(BookCourier|AddPadding);") > 0, coverage.toString());
    assertEquals(0, loggedMatching(coverage, "running=[^;]*(BookCourier|AddPadding), HandOver"),
        coverage.toString());
    // each of the two conditions misses its data object in some run
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [express]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [fragile]") > 0,
        coverage.toString());
  }
  
  /** An inclusive split without a default flow. */
  @Test
  public void testInclusiveNoDefault() {
    final ASTWFProcess process = load(MODELS + "InclusiveNoDefault");
    final Coverage coverage = explore(process);
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9208 No outgoing flow of 'Options'") > RUNS / 10, coverage
        .toString());
    assertTrue(logged(coverage, "running=TaskA, TaskB;") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "tokens=FromTask[AB]ToJoin; running=Task[AB];") > 0,
        coverage.toString());
    assertEquals(0, loggedMatching(coverage, "running=[^;]*Task[AB], After"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [a]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [b]") > 0,
        coverage.toString());
  }
  
  /** An inclusive merge inside a loop, behind a waiting event and behind a boundary event. */
  @Test
  public void testInclusiveLoop() {
    final ASTWFProcess process = load(MODELS + "InclusiveLoop");
    final Coverage coverage = explore(process);
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertTrue(coverage.steps > 5 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_ARMED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.maxRunningAtOnce >= 3, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Skip'") > 0, coverage.toString());
    // the merge waits for the event on the way to it
    assertTrue(logged(coverage, "tokens=FromTaskAToJoin; running=; waiting=Wait]") > 0, coverage
        .toString());
    // it waits for a token that is on its way to 'Late'
    assertTrue(loggedMatching(coverage, "tokens=[^;]*FromSkipToLate[^;]*; running=Late;") > 0,
        coverage.toString());
    // it waits for 'Review' behind it, whose token can come back through the loop
    assertTrue(logged(coverage, "tokens=FromLateToJoin; running=Review; waiting=]") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [a]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [again]") > 0,
        coverage.toString());
  }
  
  /** An inclusive merge that need not wait for a token that can arrive on either of its flows. */
  @Test
  public void testInclusiveSharedBranch() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "InclusiveSharedBranch"));
    assertFinishedUnlessAValueIsMissing(coverage);
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    // 'After' runs once or twice, 'First' and 'Second' once
    assertTrue(coverage.traceKind("ACTIVITY_COMPLETED") > 3 * coverage.finishedRuns, coverage
        .toString());
    // the merge has not waited for 'Second', and it has waited for 'First'
    assertTrue(loggedMatching(coverage, "running=(Second, After|After, Second);") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "tokens=FromOwnToJoin; running=First;") > 0, coverage.toString());
  }
  
  /** An inclusive merge behind a task and its reminder waits for the task and the reminder. */
  @Test
  public void testInclusiveReminder() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "InclusiveReminder"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(logged(coverage, "tokens=FromRemindToJoin; running=Work;") > 0, coverage.toString());
    assertTrue(logged(coverage, "tokens=FromWorkToJoin; running=Remind;") > 0, coverage.toString());
    assertEquals(0, loggedMatching(coverage, "running=(Work, After|After, Work);"), coverage
        .toString());
  }
  
  /** An inclusive merge behind an event based gateway one of whose branches is shared. */
  @Test
  public void testInclusiveRace() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "InclusiveRace"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // the merge does not wait for the open race, it waits for the winner that repeats
    assertTrue(loggedMatching(coverage, "running=(TakeCalls, After|After, TakeCalls); waiting="
        + "TooLate") > 0, coverage.toString());
    assertTrue(logged(coverage, "tokens=FromSharedToJoin; running=TakeCalls; waiting=]") > 0,
        coverage.toString());
    assertEquals(0, loggedMatching(coverage, "tokens=FromSharedToJoin;[^\\]]*waiting=TooLate"),
        coverage.toString());
  }
  
  /** An inclusive merge whose token arrives in the step in which the race begins. */
  @Test
  public void testInclusiveAnswer() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "InclusiveAnswer"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "tokens=FromAskToJoin; running=; waiting=Answer, TooLate") > 0,
        coverage.toString());
    assertEquals(0, loggedMatching(coverage, "running=After; waiting=(Answer|TooLate)"), coverage
        .toString());
  }
  
  /** An inclusive merge that activities can reach through their boundary events only. */
  @Test
  public void testInclusiveBoundary() {
    final Coverage coverage = exploreWithMoreRefusals(load(MODELS + "InclusiveBoundary"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 2, coverage.toString());
    assertEquals(5, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    // the merge waits for the task and for the sub-process, then for the sub-process alone
    assertTrue(logged(coverage, "tokens=FromQuickToJoin; running=Watch, Guard, Patrol;") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "tokens=FromQuickToJoin; running=Guard, Patrol;") > 0, coverage
        .toString());
    // it waits for the tasks behind the boundary events
    assertTrue(loggedMatching(coverage, "tokens=[^;]*FromQuickToJoin[^;]*; running=[^;]*(React"
        + "|Repair|Note)") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Alarm'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Breach'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Guard'") > 0, coverage.toString());
  }
  
  /** Inclusive gateways that pass a token in a circle until the interpreter gives up. */
  @Test
  public void testInclusiveLivelock() {
    final Coverage coverage = explore(load(MODELS + "InclusiveLivelock"));
    assertTrue(coverage.finishedRuns > RUNS / 4, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9203") > RUNS / 4, coverage.toString());
    // a run ends when the token circles, or before at a condition that reads no value
    assertEquals(List.of("0xWFM9203", "0xWFM9214"), stepErrors(coverage), coverage.toString());
    assertEquals(coverage.runsEndedByAnError, logged(coverage, "0xWFM9203") + logged(coverage,
        "0xWFM9214"), coverage.toString());
    assertEquals(RUNS, coverage.finishedRuns + coverage.runsEndedByAnError, coverage.toString());
  }
  
  /** A complex split and a complex merge that waits for all its branches. */
  @Test
  public void testComplexGateway() {
    final ASTWFProcess process = load(MODELS + "ComplexGateway");
    final Coverage coverage = explore(process);
    // the default flow is only taken alone, so the three branches never all get a token
    assertEquals(0, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.deadlockedRuns > RUNS / 2, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(0, logged(coverage, "running=After"), coverage.toString());
    // the conditions of the split miss their data objects
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [cheap]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [quick]") > 0,
        coverage.toString());
    // the guards are not evaluated: nobody misses the data object they read
    assertEquals(0, logged(coverage, "strict"), coverage.toString());
  }
  
  /** A complex merge with a number of activations, which a test has to set on the AST. */
  @Test
  public void testComplexGatewayWithActivationCount() {
    final ASTWFProcess process = load(MODELS + "ComplexGateway");
    
    setActivationCount(process, "Collect", "2");
    final Coverage two = explore(process);
    // both conditions hold in about a quarter of the runs
    assertTrue(two.finishedRuns > RUNS / 8, two.toString());
    assertTrue(two.deadlockedRuns > RUNS / 4, two.toString());
    
    setActivationCount(process, "Collect", "1");
    final Coverage one = explore(process);
    assertEquals(0, one.deadlockedRuns, one.toString());
    assertEquals(RUNS, one.finishedRuns + one.runsEndedByAnError, one.toString());
    assertTrue(one.finishedRuns > RUNS / 2, one.toString());
    // the merge fires for each branch on its own: the second token waits for 'After' to end
    assertTrue(logged(one, "tokens=FromCollectToAfter; running=After;") > 0, one.toString());
    
    // a merge that needs no branch fires until the interpreter gives up, when the instance starts
    setActivationCount(process, "Collect", "0");
    final Coverage none = new RandomRuns(process, new Settings().runs(RUNS)).run();
    System.out.println("[runs] " + process.getName() + " without activations: " + none);
    assertEquals(RUNS, none.runsEndedByAnError, none.toString());
    assertEquals(0, none.steps, none.toString());
    assertTrue(logged(none, "0xWFM9203") > RUNS / 2, none.toString());
    // unless a condition of the split reads no value, which ends the step before; a run in which
    // both conditions do so logs two messages
    assertEquals(List.of("0xWFM9203", "0xWFM9214"), stepErrors(none), none.toString());
    assertTrue(logged(none, "0xWFM9203") + logged(none, "0xWFM9214") >= RUNS, none.toString());
    assertTrue(none.maxTokensOnOneFlow > 9990, none.toString());
  }
  
  /** A receive task with two instances and two events behind an exclusive event based gateway. */
  @Test
  public void testEventBasedGateway() {
    final ASTWFProcess process = load(MODELS + "EventBasedGateway");
    final Coverage coverage = explore(process);
    assertFinishedUnlessAValueIsMissing(coverage);
    // the task wins and repeats, or an event wins and cancels it
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 8, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS, coverage.toString());
    assertEquals(1, coverage.maxIterations, coverage.toString());
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
    // after the first instance of the task the events are out
    assertTrue(logged(coverage, "0xWFM9205 Event 'Alarm' is not enabled in state BPMNState[tokens=;"
        + " running=GetCall; waiting=]") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Talk;") > 0, coverage.toString());
    assertTrue(logged(coverage, "running=Flee;") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [retry]") > 0,
        coverage.toString());
  }
  
  /** Parallel event based gateways: nobody loses, the merge waits for both events. */
  @Test
  public void testEventBasedParallel() {
    final Coverage coverage = explore(load(MODELS + "EventBasedParallel"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(0, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertEquals(4 * RUNS, coverage.traceKind("EVENT_OCCURRED"), coverage.toString());
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
    // a token waits at the merge while the other event is still waiting
    assertTrue(loggedMatching(coverage, "tokens=From[^;]+; running=; waiting=Ping\\]") > 0, coverage
        .toString());
    assertTrue(loggedMatching(coverage, "tokens=From[^;]+; running=; waiting=Pong\\]") > 0, coverage
        .toString());
  }
  
  /** Event based gateways without incoming flow in a process without start events. */
  @Test
  public void testEventBasedNoStart() {
    final Coverage coverage = explore(load(MODELS + "EventBasedNoStart"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    // the event occurs and cancels the task, or the task is completed and disarms the event
    assertTrue(coverage.traceKind("EVENT_OCCURRED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS / 4, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_OCCURRED") + coverage.traceKind("EVENT_DISARMED"),
        coverage.toString());
    assertEquals(coverage.traceKind("EVENT_OCCURRED"), coverage.traceKind("ACTIVITY_CANCELLED"),
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Bored'") > 0, coverage.toString());
  }
  
  /** A task behind two exclusive event based gateways; the CoCos reject the model. */
  @Test
  public void testEventBasedTwoGateways() {
    final ASTWFProcess process = loadModel(MODELS + "EventBasedTwoGateways").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().startsWith(
        "0xWFM5011")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    // two activities are running only if the token of the second gateway started the task again
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "tokens=; running=Hear, Leave; waiting=Tired]") > 0, coverage
        .toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Bored'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Tired'") > 0, coverage.toString());
  }
  
  /**
   * A gateway directly behind an exclusive event based gateway is no alternative that loses; the
   * CoCos reject the model.
   */
  @Test
  public void testEventBasedGatewayTarget() {
    final ASTWFProcess process = loadModel(MODELS + "EventBasedGatewayTarget").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().startsWith(
        "0xWFM50")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // both events are armed, the one that occurs disarms the other one
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertEquals(0, coverage.traceKind("ACTIVITY_CANCELLED"), coverage.toString());
    // the task runs for the token of the gateway and once more for the token of the event
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
  }
  
  /**
   * A receive task whose number of instances is read from a data object. Without any instance its
   * branch goes on at once, and the event must not lead to a second branch.
   */
  @Test
  public void testEventBasedNoInstance() {
    final Coverage coverage = explore(load(MODELS + "EventBasedNoInstance"));
    assertFinishedUnlessAValueIsMissing(coverage);
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    // a task that is skipped wins before the event is armed
    assertTrue(coverage.traceKind("EVENT_ARMED") < coverage.finishedRuns, coverage.toString());
  }
  
  /** Two flows to each alternative of an exclusive event based gateway: one branch goes on. */
  @Test
  public void testEventBasedTwoFlows() {
    final Coverage coverage = explore(load(MODELS + "EventBasedTwoFlows"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(1, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(0, coverage.maxTokensOnOneFlow, coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
  }
  
  /**
   * Many tokens at one exclusive event based gateway. The process always offers another one, so
   * no run finishes. Who wins is stated by {@link ProcessInterpreterRacesTest}.
   */
  @Test
  public void testEventBasedRaces() {
    final Coverage coverage = explore(load(MODELS + "EventBasedRaces"));
    assertOnlyMissingValuesEndRuns(coverage);
    assertEquals(0, coverage.finishedRuns, coverage.toString());
    // both receive tasks and the task that sends the tokens
    assertEquals(3, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow > 3, coverage.toString());
    assertTrue(coverage.maxIterations > 5, coverage.toString());
  }
  
  /** Merges that pass every token on, with two branches that arrive in the same step. */
  @Test
  public void testMergeConsumption() {
    final Coverage coverage = explore(load(MODELS + "MergeConsumption"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
    // the task behind each of the merges runs twice
    assertEquals(4 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(4 * RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(9 * RUNS, coverage.traceKind("EVENT_OCCURRED"), coverage.toString());
  }
  
  /** Conditions at a parallel split and at a merge, which are not evaluated. */
  @Test
  public void testConditionsIgnored() {
    final Coverage coverage = explore(load(MODELS + "ConditionsIgnored"));
    // nobody misses a data object, and every flow gets its token whatever the values are
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(0, coverage.runsEndedByAnError, coverage.toString());
    assertEquals(0, logged(coverage, "0xWFM9214"), coverage.toString());
    assertEquals(3 * RUNS, coverage.traceKind("ACTIVITY_COMPLETED"), coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
  }
  
  /** Inclusive and complex gateways that are written into the flows. */
  @Test
  public void testInlineSpecialGateways() {
    final ASTWFProcess process = load(MODELS + "InlineSpecialGateways");
    final Coverage coverage = explore(process);
    // the inline complex merge waits for both branches, of which the second is conditional
    assertTrue(coverage.finishedRuns > RUNS / 8, coverage.toString());
    assertTrue(coverage.deadlockedRuns > RUNS / 8, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertEquals(1, coverage.maxTokensOnOneFlow, coverage.toString());
    assertEquals(0, logged(coverage, "0xWFM9208"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [a]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [both]") > 0,
        coverage.toString());
  }
  
  /** Event based gateways that are written into the flows, with whatever follows them. */
  @Test
  public void testInlineEventGateways() {
    final Coverage coverage = explore(load(MODELS + "InlineEventGateways"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.maxRunningAtOnce >= 6, coverage.toString());
    assertTrue(coverage.maxTokensOnOneFlow >= 2, coverage.toString());
    // the winner cancels the tasks and the sub-process with what is inside, and disarms the event
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > 2 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_DISARMED") > RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_REPEATED") > RUNS / 8, coverage.toString());
    assertEquals(1, coverage.maxIterations, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'Visit'") > 0, coverage.toString());
  }
  
  /** Events of every kind and with every kind of trigger. */
  @Test
  public void testEventKinds() {
    final ASTWFProcess process = load(MODELS + "EventKinds");
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // 'terminate' among several triggers of an end event does not terminate
    assertEquals(0, coverage.terminatedRuns, coverage.toString());
    assertEquals(0, logged(coverage, "0xWFM9206"), coverage.toString());
    // the chain of catching events is passed, or the boundary event interrupts the task
    assertTrue(coverage.traceKind("EVENT_ARMED") > 2 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("EVENT_OCCURRED") > 8 * RUNS, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Limit'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Mixed'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Enough'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Each'") > 0, coverage.toString());
    // no condition of an event is evaluated: nobody misses the data object
    assertEquals(List.of(), stepErrors(coverage), coverage.toString());
  }
  
  /** An inclusive merge next to a branch that splits and joins again without leading to it. */
  @Test
  public void testInclusiveDiamond() {
    final Coverage coverage = explore(load(MODELS + "InclusiveDiamond"));
    assertTrue(coverage.finishedRuns > RUNS / 2, coverage.toString());
    assertTrue(coverage.maxRunningAtOnce >= 4, coverage.toString());
    // the merge does not wait for the other branch: 'After' runs while 'Sort' is still running
    assertTrue(loggedMatching(coverage, "tokens=; running=(Sort, After|After, Sort);") > 0, coverage
        .toString());
    // it waits for its own branch
    assertTrue(loggedMatching(coverage,
        "tokens=[^;]*FromTask[AB]ToJoin[^;]*; running=[^;]*Task[AB]") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9214") > 0, coverage.toString());
  }
  
  /** Start events with a trigger in two sub-processes that are running at once. */
  @Test
  public void testStartEventScopes() {
    final Coverage coverage = explore(load(MODELS + "StartEventScopes"));
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // five events wait in every run; in each sub-process one start event occurs, the other is out
    assertEquals(5 * RUNS, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(2 * RUNS, coverage.traceKind("EVENT_DISARMED"), coverage.toString());
    assertEquals(0, coverage.traceKind("ACTIVITY_CANCELLED"), coverage.toString());
    // the start events of the other sub-process and the event of the process keep waiting
    assertTrue(loggedMatching(coverage, "waiting=Hold, ByA, ByB\\]") > 0, coverage.toString());
    assertTrue(loggedMatching(coverage, "waiting=(Hold, )?OnA, OnB\\]") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9211 Sub-process 'First'") > 0, coverage.toString());
  }
  
  /**
   * Numbers of instances that are no integers; the model does not pass the CoCos. Every run ends
   * when it starts: both tasks are evaluated and skipped, each with its error.
   */
  @Test
  public void testIllTypedCardinality() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedCardinality").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    Log.getFindings().clear();
    
    final Coverage coverage = new RandomRuns(process, new Settings().runs(RUNS)).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    // each task logs one error in every run: its number is no integer, or its data object has no
    // value
    final int noFlag = logged(coverage, "0xWFM9214 An expression reads the data object(s) [flag]");
    final int noRatio = logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [ratio]");
    assertTrue(noFlag > 0, coverage.toString());
    assertTrue(noRatio > 0, coverage.toString());
    assertEquals(RUNS, noFlag + logged(coverage,
        "0xWFM9209 Expected an integer value but got 'Boolean'"), coverage.toString());
    assertEquals(RUNS, noRatio + logged(coverage,
        "0xWFM9209 Expected an integer value but got 'Double'"), coverage.toString());
  }
  
  /**
   * A condition that assigns to an attribute of an object of the class diagram. Every run ends
   * when it starts: the object has no value, or the evaluation of the condition fails.
   */
  @Test
  public void testAttributeAssign() {
    final ASTWFProcess process = load(MODELS + "AttributeAssign");
    final Coverage coverage = new RandomRuns(process, new Settings().runs(RUNS).values(
        this::orderToDeliveryValue)).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    assertEquals(0, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    // the object is read, although the condition assigns to its attribute
    assertTrue(logged(coverage, "0xWFM9214 An expression reads the data object(s) [order]") > 0,
        coverage.toString());
    assertTrue(logged(coverage, "0xWFM9201") > RUNS / 2, coverage.toString());
    assertEquals(RUNS, logged(coverage, "0xWFM9201") + logged(coverage, "0xWFM9214"), coverage
        .toString());
  }
  
  /** A boundary event without a trigger and an end event that is marked as catching. */
  @Test
  public void testRejectedEvents() {
    final ASTWFProcess process = loadModel(MODELS + "RejectedEvents").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().matches(
        "0xWFM20\\d\\d .*")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // the task is completed and the end event occurs at once, or the boundary event interrupts it
    assertTrue(coverage.traceKind("ACTIVITY_CANCELLED") > RUNS / 4, coverage.toString());
    assertTrue(coverage.traceKind("ACTIVITY_COMPLETED") > RUNS / 4, coverage.toString());
    assertEquals(0, coverage.traceKind("EVENT_ARMED"), coverage.toString());
    assertEquals(RUNS, coverage.traceKind("ACTIVITY_CANCELLED") + coverage.traceKind(
        "ACTIVITY_COMPLETED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9207 Boundary event 'Bare'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9205 Event 'Caught'") > 0, coverage.toString());
  }
  
  /* ======================================================================
   * Models that the front end does not hand over like this
   * ====================================================================== */
  
  /**
   * Parses a model without the steps of the front end that follow. The symbol table is not
   * completed, so no data object has a type and no activity is marked as a compensation handler.
   *
   * @param qualifiedName the qualified name of a model in the test resources
   * @param withSymbols whether the symbols are created and the flows are added to the nodes, which
   * are found through their symbols; without, the process is a set of nodes without any flow
   * @return its process
   */
  protected ASTWFProcess parseOnly(final String qualifiedName, final boolean withSymbols) {
    final ASTWorkflowCompilationUnit ast = parseModel(qualifiedName);
    if (withSymbols) {
      WorkflowMill.scopesGenitorDelegator().createFromAST(ast);
      new AddNameToInlineFlowNodes().transform(ast);
      new AddSequenceFlowToFlowNodes().transform(ast);
    }
    return ast.getWFProcess();
  }
  
  /**
   * A compensation handler in a model whose symbol table has not been completed. No symbol marks
   * the handler; the interpreter recognizes it by the boundary event that names it.
   */
  @Test
  public void testCompensationHandlerWithoutCompletedSymbolTable() {
    final ASTWFProcess process = parseOnly(MODELS + "corpus.K09ImplicitStartCompensation", true);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // 'Cancel' has no incoming flow in a process without start events and does not start
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Cancel'") > 0, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9210 Boundary event 'Undo'") > 0, coverage.toString());
    assertTrue(ProcessInterpreterBuilder.buildDefault(process).getLimitations().stream().anyMatch(
        limitation -> limitation.startsWith("0xWFM9224 Activity 'Cancel'")));
  }
  
  /**
   * A model without symbols, i.e., nodes without flows. The interpreter leaves its data objects
   * out without a warning. The start event occurs and nothing follows it.
   */
  @Test
  public void testModelWithoutSymbols() {
    final ASTWFProcess process = parseOnly(MODELS + "GatewayProcess", false);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    
    final RandomRuns runs = new RandomRuns(process, new Settings().runs(RUNS));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    assertTrue(runs.getInterpreter().getVariableSymbols().isEmpty());
    
    final Coverage coverage = runs.run();
    System.out.println("[runs] " + process.getName() + " without symbols: " + coverage);
    assertEquals(RUNS, coverage.runs, coverage.toString());
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    assertEquals(Map.of("EVENT_OCCURRED", RUNS), coverage.traceKinds, coverage.toString());
    // every run ends with a signal that the finished instance refuses
    assertEquals(RUNS, coverage.wrongSignals, coverage.toString());
    assertEquals(List.of(), stepErrors(coverage), coverage.toString());
  }
  
  /**
   * A compensation handler without symbol in a process without start events and without flows:
   * every activity starts on its own but the handler, which the interpreter recognizes by the
   * boundary event that names it.
   */
  @Test
  public void testCompensationHandlerWithoutSymbols() {
    final ASTWFProcess process = parseOnly(MODELS + "corpus.K09ImplicitStartCompensation", false);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    final Coverage coverage = explore(process);
    assertEquals(RUNS, coverage.finishedRuns, coverage.toString());
    // 'Book' and 'Pay' start at once, 'Cancel' never does
    assertEquals(2 * RUNS, coverage.traceKind("ACTIVITY_STARTED"), coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
    assertTrue(logged(coverage, "0xWFM9204 Activity 'Cancel'") > 0, coverage.toString());
    assertTrue(ProcessInterpreterBuilder.buildDefault(process).getLimitations().stream().anyMatch(
        limitation -> limitation.startsWith("0xWFM9224 Activity 'Cancel'")));
  }
  
  /**
   * Complex gateways without a guard. The grammar demands a guard, so the test removes the guards
   * from the AST. The gateways behave as before, and no limitation is left to report.
   */
  @Test
  public void testComplexGatewayWithoutGuard() {
    final ASTWFProcess process = load(MODELS + "ComplexGateway");
    assertFalse(ProcessInterpreterBuilder.buildDefault(process).getLimitations().isEmpty());
    process.getFlowElementList().stream().filter(element -> element instanceof ASTWFGateway)
        .forEach(element -> ((ASTWFGateway) element).getType().setGuardAbsent());
    
    final Coverage coverage = explore(process);
    assertTrue(ProcessInterpreterBuilder.buildDefault(process).getLimitations().isEmpty());
    assertEquals(0, coverage.finishedRuns, coverage.toString());
    assertTrue(coverage.deadlockedRuns > RUNS / 2, coverage.toString());
    assertEquals(2, coverage.maxRunningAtOnce, coverage.toString());
  }
  
  /**
   * A data object that counts as assigned although it holds nothing, and an expression that is
   * nothing but this data object: it has no value at all. The model does not pass the CoCos.
   */
  @Test
  public void testAssignedWithoutValue() {
    final ASTWFProcess process = loadModel(MODELS + "AssignedWithoutValue").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    Log.getFindings().clear();
    
    // 'text' never gets a value from outside, only from the loop condition of 'First'
    final Coverage coverage = new RandomRuns(process, new Settings().runs(RUNS).values((variable,
        random) -> variable.getName().equals("text") ? Optional.empty() : RandomRuns.defaultValue(
            variable, random))).run();
    System.out.println("[runs] " + process.getName() + ": " + coverage);
    // every run ends when it starts, at the number of instances of 'Second'
    assertEquals(RUNS, coverage.runsEndedByAnError, coverage.toString());
    // 'source' has no value: the loop condition cannot be evaluated, 'text' counts as assigned
    // nevertheless and is an expression without value
    final int noSource = logged(coverage,
        "0xWFM9214 An expression reads the data object(s) [source]");
    assertTrue(noSource > 0, coverage.toString());
    assertEquals(noSource, logged(coverage, "occured: The expression has no value."), coverage
        .toString());
    // otherwise the loop condition gave 'text' the value of 'source', which is no number
    assertEquals(RUNS - noSource, logged(coverage, "0xWFM9209 Expected an integer value but got"),
        coverage.toString());
    assertEquals(0, logged(coverage, "[text]"), coverage.toString());
  }
  
}
