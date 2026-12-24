/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.ASTWFEventTriggerConditional;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.expressions.expressionsbasis._ast.ASTExpression;
import de.monticore.expressions.expressionsbasis._ast.ASTNameExpression;
import de.monticore.expressions.expressionsbasis._visitor.ExpressionsBasisVisitor2;
import de.monticore.interpreter.calculations.MICalculationVoid;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueBoolean;
import de.monticore.values.MCValueFactory;
import de.monticore.values.MCValueInt;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Tests the {@link ProcessInterpreter}. The first part has basic scenarios on small models; the
 * second part checks the interpreter part by part: instances as frames, behavior, expressions,
 * what a step logs, what the interpreter refuses, how it is built.
 */
public class ProcessInterpreterTest extends AbstractProcessInterpreterTest {
  
  /* ======================================================================
   * Basic scenarios
   * ====================================================================== */
  
  @Test
  public void testSequence() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    // the start event fires and the token stops at the first task
    interpreter.start(instance);
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(instance)));
    assertFalse(interpreter.isFinished(instance));
    
    interpreter.complete(instance, activity(interpreter, "Prepare"));
    assertEquals(List.of("Ship"), names(interpreter.getRunning(instance)));
    
    interpreter.complete(instance, activity(interpreter, "Ship"));
    assertTrue(interpreter.isFinished(instance));
    assertEquals(List.of("Start", "Done"), names(interpreter.getThrown(instance)));
    assertTrue(Log.getFindings().isEmpty());
  }
  
  @Test
  public void testExclusiveGatewayTakesConditionalBranch() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    final VariableSymbol amount = process.getSpannedScope().resolveVariable("amount").orElseThrow();
    interpreter.setVariable(instance, amount, new MCValueInt(150));
    
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "Check"));
    
    // amount > 100, so the conditional branch is taken and not the default one
    assertEquals(List.of("Approve"), names(interpreter.getRunning(instance)));
    
    interpreter.complete(instance, activity(interpreter, "Approve"));
    assertTrue(interpreter.isFinished(instance));
    assertTrue(Log.getFindings().isEmpty());
  }
  
  @Test
  public void testExclusiveGatewayTakesDefaultBranch() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    final VariableSymbol amount = process.getSpannedScope().resolveVariable("amount").orElseThrow();
    interpreter.setVariable(instance, amount, new MCValueInt(20));
    
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "Check"));
    
    assertEquals(List.of("Reject"), names(interpreter.getRunning(instance)));
    assertTrue(Log.getFindings().isEmpty());
  }
  
  @Test
  public void testParallelGatewaySplitsAndSynchronizes() {
    final ASTWFProcess process = load(MODELS + "ParallelProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    interpreter.start(instance);
    assertEquals(List.of("A", "B"), names(interpreter.getRunning(instance)));
    
    // the merge waits for both branches
    interpreter.complete(instance, activity(interpreter, "A"));
    assertEquals(List.of("B"), names(interpreter.getRunning(instance)));
    assertFalse(interpreter.isFinished(instance));
    
    interpreter.complete(instance, activity(interpreter, "B"));
    assertTrue(interpreter.isFinished(instance));
    assertTrue(interpreter.getThrown(instance).stream().anyMatch(e -> e.getName().equals("Done")));
    assertTrue(Log.getFindings().isEmpty());
  }
  
  @Test
  public void testCatchingEventWaitsForItsTrigger() {
    final ASTWFProcess process = load(MODELS + "EventProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "RequestOffer"));
    
    // the token rests in the catching event until the message arrives
    final ASTWFEvent offerReceived = event(interpreter, "OfferReceived");
    assertEquals(List.of("OfferReceived"), names(interpreter.getWaiting(instance)));
    assertFalse(interpreter.isFinished(instance));
    
    interpreter.occur(instance, offerReceived);
    assertTrue(interpreter.isFinished(instance));
    assertTrue(Log.getFindings().isEmpty());
  }
  
  /** A step changes the instance in place; a copy taken before keeps the state it had. */
  @Test
  public void testStateIsNotModifiedByAStep() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    
    final ProcessFrame second = interpreter.newInstance();
    interpreter.start(second);
    final ProcessFrame first = interpreter.copy(second);
    interpreter.complete(second, activity(interpreter, "Prepare"));
    
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(first)));
    assertEquals(List.of("Ship"), names(interpreter.getRunning(second)));
  }
  
  @Test
  public void testAStateKnowsWhatHappenedInItsStep() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    interpreter.start(instance);
    final List<ProcessTraceEntry> first = interpreter.getTrace(instance);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Prepare"), first.stream().map(
        ProcessTraceEntry::toString).collect(Collectors.toList()));
    
    // the trace belongs to one step, the next step starts a new one
    interpreter.complete(instance, activity(interpreter, "Prepare"));
    assertEquals(List.of("ACTIVITY_COMPLETED Prepare", "ACTIVITY_STARTED Ship"), interpreter
        .getTrace(instance).stream().map(ProcessTraceEntry::toString).collect(Collectors.toList()));
    assertEquals(2, first.size());
  }
  
  @Test
  public void testEnabledSignalsAndLimitations() {
    final ASTWFProcess process = load(MODELS + "EventProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    interpreter.start(instance);
    assertEquals(List.of("RequestOffer"), names(interpreter.getEnabledSignals(instance)));
    interpreter.complete(instance, activity(interpreter, "RequestOffer"));
    assertEquals(List.of("OfferReceived"), names(interpreter.getEnabledSignals(instance)));
    assertFalse(interpreter.isDeadlocked(instance));
    
    // the process only uses constructs that are executed as modelled
    assertTrue(interpreter.getLimitations().isEmpty());
    assertTrue(Log.getFindings().isEmpty());
  }
  
  @Test
  public void testAConditionOverADataObjectWithoutValueIsAnError() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "Check"));
    
    // 'amount' was never set; the interpreter does not assume a value for it
    assertTrue(Log.getFindings().stream().anyMatch(f -> f.getMsg().startsWith("0xWFM9214")));
    assertTrue(interpreter.snapshotVariables(instance).isEmpty());
  }
  
  /* ======================================================================
   * Instances
   * ====================================================================== */
  
  /** One set of calculations serves several instances; none of them disturbs another one. */
  @Test
  public void testInstancesAreIndependent() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol amount = variable(interpreter, "amount");
    final ASTWFActivity check = activity(interpreter, "Check");
    
    final ProcessFrame high = interpreter.newInstance();
    final ProcessFrame low = interpreter.newInstance();
    interpreter.setVariable(high, amount, new MCValueInt(150));
    interpreter.setVariable(low, amount, new MCValueInt(20));
    interpreter.start(high);
    interpreter.start(low);
    interpreter.complete(high, check);
    assertEquals(List.of("Approve"), names(interpreter.getRunning(high)));
    assertEquals(List.of("Check"), names(interpreter.getRunning(low)));
    interpreter.complete(low, check);
    assertEquals(List.of("Reject"), names(interpreter.getRunning(low)));
    assertEquals(150, interpreter.getVariable(high, amount).asInt());
    assertEquals(20, interpreter.getVariable(low, amount).asInt());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** A copy shares nothing with its original: neither slots nor the list of the events. */
  @Test
  public void testACopyIsIsolated() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol amount = variable(interpreter, "amount");
    
    final ProcessFrame original = interpreter.newInstance();
    interpreter.setVariable(original, amount, new MCValueInt(150));
    interpreter.start(original);
    final ProcessFrame copy = interpreter.copy(original);
    
    // the copy has the configuration and the data of the original, but the trace of no step
    assertEquals(List.of("Check"), names(interpreter.getRunning(copy)));
    assertEquals(List.of("Start"), names(interpreter.getThrown(copy)));
    assertEquals(150, interpreter.getVariable(copy, amount).asInt());
    assertTrue(interpreter.isAssigned(copy, amount));
    assertTrue(interpreter.getTrace(copy).isEmpty());
    assertEquals(2, interpreter.getTrace(original).size());
    
    // steps and values of the copy do not reach the original
    interpreter.setVariable(copy, amount, new MCValueInt(20));
    interpreter.complete(copy, activity(interpreter, "Check"));
    interpreter.complete(copy, activity(interpreter, "Reject"));
    assertTrue(interpreter.isFinished(copy));
    assertEquals(List.of("Start", "Done"), names(interpreter.getThrown(copy)));
    assertEquals(List.of("Check"), names(interpreter.getRunning(original)));
    assertEquals(List.of("Start"), names(interpreter.getThrown(original)));
    assertEquals(150, interpreter.getVariable(original, amount).asInt());
    assertEquals(2, interpreter.getTrace(original).size());
    
    // and the other way round
    interpreter.complete(original, activity(interpreter, "Check"));
    assertEquals(List.of("Approve"), names(interpreter.getRunning(original)));
    assertTrue(interpreter.isFinished(copy));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** An instance starts once; starting an instance that holds state is an error of the caller. */
  @Test
  public void testStartOnAUsedInstanceIsRefused() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    
    final ProcessFrame started = interpreter.newInstance();
    interpreter.start(started);
    assertThrows(IllegalStateException.class, () -> interpreter.start(started));
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(started)));
    
    // an instance that ran to its end has been used as well
    interpreter.completeAllRunning(started);
    assertTrue(interpreter.isFinished(started));
    assertThrows(IllegalStateException.class, () -> interpreter.start(started));
    
    final ProcessFrame restored = interpreter.newInstance();
    interpreter.addRunning(restored, activity(interpreter, "Ship"));
    assertThrows(IllegalStateException.class, () -> interpreter.start(restored));
    
    final ProcessFrame terminated = interpreter.newInstance();
    interpreter.setTerminated(terminated);
    assertThrows(IllegalStateException.class, () -> interpreter.start(terminated));
    
    final ProcessFrame failed = interpreter.newInstance();
    interpreter.setFailed(failed, "restored");
    assertThrows(IllegalStateException.class, () -> interpreter.start(failed));
    
    // an event that occurred or a counted iteration is state as well
    final ProcessFrame occurred = interpreter.newInstance();
    interpreter.addThrown(occurred, event(interpreter, "Start"));
    assertThrows(IllegalStateException.class, () -> interpreter.start(occurred));
    
    final ProcessFrame counted = interpreter.newInstance();
    interpreter.setIterations(counted, activity(interpreter, "Ship"), 1);
    assertThrows(IllegalStateException.class, () -> interpreter.start(counted));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** The state of an instance can be written slot by slot, the way an engine restores it. */
  @Test
  public void testAnInstanceCanBeRestored() {
    final ASTWFProcess process = loadExample("Approval");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity approve = activity(interpreter, "Approve");
    final ASTWFActivity sendReminder = activity(interpreter, "SendReminder");
    final ASTWFEvent reminder = event(interpreter, "Reminder");
    final ASTWFEvent timeout = event(interpreter, "Timeout");
    final SequenceFlow toSendReminder = reminder.getOutgoingsList().get(0);
    final SequenceFlow toGranted = approve.getOutgoingsList().get(0);
    
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.addToken(instance, toSendReminder);
    interpreter.addToken(instance, toGranted);
    interpreter.addToken(instance, toSendReminder);
    interpreter.addRunning(instance, sendReminder);
    interpreter.addRunning(instance, approve);
    interpreter.addRunning(instance, sendReminder);
    interpreter.addWaiting(instance, reminder);
    interpreter.addWaiting(instance, timeout);
    interpreter.addWaiting(instance, reminder);
    interpreter.addThrown(instance, event(interpreter, "Requested"));
    interpreter.setIterations(instance, approve, 3);
    
    // tokens of a flow lie together, the flows and the activities keep the order they came in
    assertEquals(List.of(toSendReminder, toSendReminder, toGranted), interpreter.getTokens(
        instance));
    assertEquals(2, interpreter.countTokens(instance, toSendReminder));
    assertEquals(List.of("SendReminder", "Approve"), names(interpreter.getRunning(instance)));
    assertEquals(List.of("Reminder", "Timeout"), names(interpreter.getWaiting(instance)));
    assertTrue(interpreter.isWaiting(instance, reminder));
    assertEquals(3, interpreter.getIterations(instance, approve));
    assertEquals(List.of("Requested"), names(interpreter.getThrown(instance)));
    assertFalse(interpreter.isFinished(instance));
    
    // the restored instance continues: the reminder ends and starts again with the next token
    interpreter.complete(instance, sendReminder);
    assertEquals(List.of("Approve", "SendReminder"), names(interpreter.getRunning(instance)));
    assertEquals(1, interpreter.countTokens(instance, toSendReminder));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * The message of a refused event prints the state of the instance: the flows that carry a token,
   * the running activities and the waiting events, each in the order in which the instance holds
   * them, and whether the instance has ended. The test also covers the states that the message
   * never shows, because an instance that has ended refuses the event before it looks at it.
   */
  @Test
  public void testHowTheStateIsPrinted() {
    final ASTWFProcess process = loadExample("Approval");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity approve = activity(interpreter, "Approve");
    final ASTWFActivity sendReminder = activity(interpreter, "SendReminder");
    final ASTWFEvent reminder = event(interpreter, "Reminder");
    final ASTWFEvent timeout = event(interpreter, "Timeout");
    final SequenceFlow toSendReminder = reminder.getOutgoingsList().get(0);
    final SequenceFlow toGranted = approve.getOutgoingsList().get(0);
    
    final ProcessFrame instance = interpreter.newInstance();
    assertEquals("BPMNState[tokens=; running=; waiting=]", interpreter.layout.printState(instance));
    
    for (SequenceFlow flow : List.of(toSendReminder, toGranted, toSendReminder)) {
      interpreter.addToken(instance, flow);
    }
    for (ASTWFActivity activity : List.of(sendReminder, approve)) {
      interpreter.addRunning(instance, activity);
    }
    for (ASTWFEvent event : List.of(timeout, reminder, timeout)) {
      interpreter.addWaiting(instance, event);
    }
    // the tokens of a flow lie together, a waiting event is listed once
    final String tokens = Stream.of(toSendReminder, toSendReminder, toGranted).map(
        SequenceFlow::getName).collect(Collectors.joining(", "));
    assertEquals("BPMNState[tokens=" + tokens + "; running=SendReminder, Approve; waiting=Timeout,"
        + " Reminder]", interpreter.layout.printState(instance));
    
    // an instance that has ended and lists a running activity again
    interpreter.setTerminated(instance);
    interpreter.addRunning(instance, approve);
    assertEquals("BPMNState[tokens=; running=Approve; waiting=; TERMINATED]", interpreter.layout
        .printState(instance));
    
    interpreter.setFailed(instance, "restored");
    assertEquals("BPMNState[tokens=; running=; waiting=; TERMINATED; FAILED]", interpreter.layout
        .printState(instance));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** A terminated or failed instance holds nothing anymore and refuses every signal. */
  @Test
  public void testATerminatedOrFailedInstanceRefusesSignals() {
    final ASTWFProcess process = load(MODELS + "EventProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity requestOffer = activity(interpreter, "RequestOffer");
    
    final ProcessFrame terminated = interpreter.newInstance();
    interpreter.start(terminated);
    interpreter.setTerminated(terminated);
    assertTrue(interpreter.isTerminated(terminated));
    assertTrue(interpreter.isFinished(terminated));
    assertFalse(interpreter.isDeadlocked(terminated));
    assertTrue(interpreter.getRunning(terminated).isEmpty());
    // what happened before stays
    assertEquals(List.of("Start"), names(interpreter.getThrown(terminated)));
    assertEquals(2, interpreter.getTrace(terminated).size());
    
    interpreter.complete(terminated, requestOffer);
    interpreter.occur(terminated, event(interpreter, "OfferReceived"));
    assertEquals(List.of("0xWFM9206 The process instance has been terminated, 'RequestOffer' cannot"
        + " be signalled anymore.", "0xWFM9206 The process instance has been terminated,"
            + " 'OfferReceived' cannot be signalled anymore."), Log.getFindings().stream().map(
                Finding::getMsg).toList());
    assertTrue(interpreter.getTrace(terminated).isEmpty());
    Log.getFindings().clear();
    
    final ProcessFrame failed = interpreter.newInstance();
    interpreter.start(failed);
    interpreter.setFailed(failed, null);
    assertTrue(interpreter.isFailed(failed));
    assertEquals(Optional.of(""), interpreter.getFailure(failed));
    assertTrue(interpreter.isFinished(failed));
    assertTrue(interpreter.getEnabledSignals(failed).isEmpty());
    interpreter.complete(failed, requestOffer);
    assertEquals(1, Log.getFindings().size());
    assertTrue(Log.getFindings().get(0).getMsg().startsWith("0xWFM9206"));
    
    final ProcessFrame running = interpreter.newInstance();
    assertEquals(Optional.empty(), interpreter.getFailure(running));
    assertFalse(interpreter.isFailed(running));
  }
  
  /* ======================================================================
   * Behavior
   * ====================================================================== */
  
  /**
   * Behavior runs when its element is executed, gets the frame of the instance and holds for all
   * instances. An activity executes its behavior when it starts, not when it completes.
   */
  @Test
  public void testBehaviorRunsWhenItsElementIsExecuted() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol amount = variable(interpreter, "amount");
    final ASTWFActivity check = activity(interpreter, "Check");
    final ASTWFActivity approve = activity(interpreter, "Approve");
    
    final List<String> executed = new ArrayList<>();
    for (ASTFlowElement node : interpreter.getNodes()) {
      interpreter.setBehavior(node, frame -> executed.add(node.getName()));
    }
    // a second behavior replaces the first one; this one writes a data object of its instance
    interpreter.setBehavior(check, frame -> {
      executed.add("Check");
      interpreter.setVariable((ProcessFrame) frame, amount, new MCValueInt(150));
    });
    
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.start(instance);
    assertEquals(List.of("Start", "Check"), executed);
    assertTrue(interpreter.isAssigned(instance, amount));
    assertEquals(150, interpreter.getVariable(instance, amount).asInt());
    
    interpreter.complete(instance, check);
    assertEquals(List.of("Start", "Check", "Decision", "Approve"), executed);
    interpreter.complete(instance, approve);
    assertEquals(List.of("Start", "Check", "Decision", "Approve", "Join", "Done"), executed);
    assertTrue(interpreter.isFinished(instance));
    
    // the behavior belongs to the process, so another instance executes it as well
    final ProcessFrame other = interpreter.newInstance();
    assertFalse(interpreter.isAssigned(other, amount));
    interpreter.start(other);
    assertEquals(150, interpreter.getVariable(other, amount).asInt());
    assertEquals(8, executed.size());
    
    // an element of another process is never executed here, so its behavior is refused
    final ASTWFProcess foreign = load(MODELS + "SimpleProcess");
    final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
        () -> interpreter.setBehavior(foreign.getFlowElementList().get(0), frame -> executed.add(
            "foreign")));
    assertTrue(refused.getMessage().contains("is no flow node of the process 'GatewayProcess'"),
        refused.getMessage());
    assertThrows(NullPointerException.class, () -> interpreter.setBehavior(check, null));
    assertThrows(NullPointerException.class, () -> interpreter.setBehavior(null, frame -> {
    }));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * A step is not reentrant: a behavior cannot signal the instance that executes it. It can drive
   * another instance, the lock belongs to the frame.
   */
  @Test
  public void testAStepInsideAStepIsRefused() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity prepare = activity(interpreter, "Prepare");
    final ASTWFActivity ship = activity(interpreter, "Ship");
    final ASTWFEvent start = event(interpreter, "Start");
    
    // a task that reports itself as completed as soon as its behavior has run
    interpreter.setBehavior(prepare, frame -> interpreter.complete((ProcessFrame) frame, prepare));
    final ProcessFrame instance = interpreter.newInstance();
    final IllegalStateException nested = assertThrows(IllegalStateException.class, () -> interpreter
        .start(instance));
    assertTrue(nested.getMessage().startsWith("A step is being executed on the process instance."),
        nested.getMessage());
    
    // the step ended with the exception, so the frame takes steps again; its state is undefined
    interpreter.setBehavior(prepare, MICalculationVoid.NOOP_CALC);
    assertDoesNotThrow(() -> interpreter.complete(instance, prepare));
    Log.getFindings().clear();
    
    // every way to take a step is refused
    final List<MICalculationVoid> steps = List.of(frame -> interpreter.occur((ProcessFrame) frame,
        start), frame -> interpreter.completeAllRunning((ProcessFrame) frame), frame -> interpreter
            .start((ProcessFrame) frame));
    for (MICalculationVoid step : steps) {
      interpreter.setBehavior(prepare, step);
      final ProcessFrame fresh = interpreter.newInstance();
      assertThrows(IllegalStateException.class, () -> interpreter.start(fresh));
    }
    interpreter.setBehavior(prepare, MICalculationVoid.NOOP_CALC);
    
    // a behavior that starts another instance of the process
    final ProcessFrame child = interpreter.newInstance();
    interpreter.setBehavior(ship, frame -> interpreter.start(child));
    final ProcessFrame parent = interpreter.newInstance();
    interpreter.start(parent);
    assertFalse(interpreter.isStarted(child));
    interpreter.complete(parent, prepare);
    assertEquals(List.of("Ship"), names(interpreter.getRunning(parent)));
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(child)));
    // each instance has the trace of its own step
    assertEquals(2, interpreter.getTrace(parent).size(), interpreter.getTrace(parent).toString());
    assertEquals(2, interpreter.getTrace(child).size(), interpreter.getTrace(child).toString());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /* ======================================================================
   * Expressions
   * ====================================================================== */
  
  /** Expressions are evaluated on an instance; what cannot be evaluated gives an error value. */
  @Test
  public void testEvaluate() {
    final ASTWFProcess process = load(MODELS + "Conditions");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol a = variable(interpreter, "a");
    final VariableSymbol n = variable(interpreter, "n");
    final ProcessFrame instance = interpreter.newInstance();
    
    // a condition of a flow: it has been built with the process
    final ASTExpression condition = activity(interpreter, "Decide").getOutgoingsList().stream()
        .filter(SequenceFlow::isConditional).findFirst().orElseThrow().getConditions().get(0)
        .getExpression();
    MCValue value = interpreter.evaluate(instance, condition);
    assertTrue(value.isError());
    assertTrue(value.asError().endsWith("The data object 'a' has no value."), value.asError());
    
    interpreter.setVariable(instance, a, new MCValueBoolean(true));
    value = interpreter.evaluate(instance, condition);
    assertTrue(value.isBoolean());
    assertTrue(value.asBoolean());
    
    // the condition of an event trigger: the token game does not use it, so it is built now
    final ASTExpression trigger = ((ASTWFEventTriggerConditional) event(interpreter, "Watch")
        .getTrigger()).getExpression();
    assertTrue(interpreter.evaluate(instance, trigger).isError());
    interpreter.setVariable(instance, n, new MCValueInt(99));
    assertTrue(interpreter.evaluate(instance, trigger).asBoolean());
    interpreter.setVariable(instance, n, new MCValueInt(7));
    assertFalse(interpreter.evaluate(instance, trigger).asBoolean());
    
    // it is evaluated on the instance it is given, also on one that was created before
    final ProcessFrame other = interpreter.newInstance();
    interpreter.setVariable(other, n, new MCValueInt(51));
    assertTrue(interpreter.evaluate(other, trigger).asBoolean());
    assertFalse(interpreter.evaluate(instance, trigger).asBoolean());
    
    // an expression over the data of another process cannot be built; that is an error value
    final ASTWFProcess foreign = load(MODELS + "GatewayProcess");
    final ASTExpression foreignCondition = foreign.getFlowElementList().stream().flatMap(
        element -> element.getOutgoingsList().stream()).filter(SequenceFlow::isConditional)
        .findFirst().orElseThrow().getConditions().get(0).getExpression();
    value = interpreter.evaluate(instance, foreignCondition);
    assertTrue(value.isError());
    // the text is the one of the framework, which does not find the data object in the frame
    assertTrue(value.asError().contains(
        "VariableSymbol de.monticore.bpmn.workflow.interpreter.GatewayProcess.amount"), value
            .asError());
    assertEquals(value.asError(), interpreter.evaluate(instance, foreignCondition).asError());
    
    // evaluating does not log, and the instance still takes its steps
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    interpreter.start(instance);
    assertEquals(List.of("Decide"), names(interpreter.getRunning(instance)));
  }
  
  /** The builder can log every expression calculation; the process runs as it does without. */
  @Test
  public void testBuilderWithExpressionLog() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = new ProcessInterpreterBuilder().withExpressionLog(true)
        .build(process);
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.setVariable(instance, variable(interpreter, "amount"), new MCValueInt(150));
    
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "Check"));
    assertEquals(List.of("Approve"), names(interpreter.getRunning(instance)));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /* ======================================================================
   * Messages
   * ====================================================================== */
  
  /** What a step logs: the kind of each finding, the position it points to and its text. */
  @Test
  public void testWhatAStepLogs() {
    final ASTWFProcess process = load(MODELS + "Conditions");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame instance = interpreter.newInstance();
    
    // no data object has a value: the conditions of 'Decide' cannot be evaluated
    interpreter.start(instance);
    interpreter.complete(instance, activity(interpreter, "Decide"));
    // 'n' is 0: a division by zero and a condition that does not hold, no flow is left
    interpreter.setVariable(instance, variable(interpreter, "n"), new MCValueInt(0));
    interpreter.complete(instance, activity(interpreter, "Always"));
    // signals that are not enabled
    interpreter.complete(instance, activity(interpreter, "High"));
    interpreter.occur(instance, event(interpreter, "Watch"));
    assertTrue(interpreter.isFinished(instance));
    
    assertEquals(List.of(
        "ERROR <26,13> 0xWFM9214 An expression reads the data object(s) [a], which have no value.",
        "ERROR <27,13> 0xWFM9214 An expression reads the data object(s) [b], which have no value.",
        "ERROR <29,13> 0xWFM9201 Evaluation of an expression failed: java.lang.ArithmeticException"
            + " occured: / by zero",
        "ERROR 0xWFM9208 No outgoing flow of 'Choice' is enabled and there is no default flow. The"
            + " token is lost.", "ERROR 0xWFM9204 Activity 'High' is not running.",
        "ERROR 0xWFM9205 Event 'Watch' is not enabled in state BPMNState[tokens=; running=;"
            + " waiting=]."), describeFindings());
  }
  
  /**
   * An expression that the type check reports is evaluated more than once. The type check derives
   * the type of an expression while the interpreter is built and reports it then, once. The
   * interpreter takes that finding out of the log and reports it at every evaluation of the
   * expression, on every instance, followed by its own error.
   */
  @Test
  public void testFindingsOfTheTypeCheckAtARepeatedEvaluation() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedConditions").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    Log.getFindings().clear();
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    final VariableSymbol which = variable(interpreter, "which");
    final VariableSymbol amount = variable(interpreter, "amount");
    
    // the condition that is no boolean and the one that does not type, each one several times
    final List<String> illTyped = new ArrayList<>();
    for (boolean value : new boolean[] { true, true, false, false, true, false }) {
      final ProcessFrame instance = interpreter.newInstance();
      interpreter.setVariable(instance, which, new MCValueBoolean(value));
      interpreter.setVariable(instance, amount, new MCValueInt(5));
      interpreter.start(instance);
      final List<String> findings = describeFindings();
      if (value) {
        assertEquals(List.of("ERROR <23,17> 0xWFM9202 Expected a boolean value but got 'Integer'."),
            findings);
      }
      else {
        // the finding of the type check, with the text of MontiCore, then the error of the step
        assertEquals(2, findings.size(), findings.toString());
        assertTrue(findings.get(0).startsWith("ERROR <25,15> 0xB0113 "), findings.toString());
        assertTrue(findings.get(1).startsWith(
            "ERROR <25,15> 0xWFM9201 Evaluation of an expression failed: "), findings.toString());
        // every evaluation reports the same
        illTyped.addAll(illTyped.isEmpty() ? findings : List.of());
        assertEquals(illTyped, findings);
      }
      // the step ends with the error, the token does not get past the gateway
      assertTrue(interpreter.getRunning(instance).isEmpty());
    }
  }
  
  /**
   * A data object that counts as assigned although it holds nothing determines the number of
   * instances of a task, cf. the model, which passes the CoCos. The interpreter logs why the loop
   * condition could not be evaluated and ends the step with a {@link NullPointerException} then.
   */
  @Test
  public void testACollectionThatCountsAsAssignedWithoutValue() {
    final ASTWFProcess process = load(MODELS + "failing.AssignedCollectionWithoutValue");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol source = variable(interpreter, "source");
    final VariableSymbol text = variable(interpreter, "text");
    
    // 'source' has no value: the loop condition fails, 'text' counts as assigned nevertheless
    final ProcessFrame instance = interpreter.newInstance();
    assertThrows(NullPointerException.class, () -> interpreter.start(instance));
    assertEquals(List.of("ERROR <14,20> 0xWFM9214 An expression reads the data object(s) [source],"
        + " which have no value."), describeFindings());
    assertTrue(interpreter.isAssigned(instance, text));
    assertFalse(interpreter.isAssigned(instance, source));
    assertEquals(Collections.singletonMap(text, null), interpreter.snapshotVariables(instance));
    
    // with a value the loop condition gives 'text' the value of 'source', which is no collection
    final ProcessFrame other = interpreter.newInstance();
    interpreter.setVariable(other, source, MCValueFactory.createMIValueOfNativeObject("b"));
    interpreter.start(other);
    assertEquals(List.of("ERROR 0xWFM9213 The data object 'text' that determines the number of"
        + " instances is not a collection."), describeFindings());
    // both tasks are left out, 'First' because its condition does not hold; the tokens move on
    assertEquals(List.of("After"), names(interpreter.getRunning(other)));
  }
  
  /** @return what has been logged, with kind and position, and empties the log */
  protected List<String> takeFindings() {
    final List<String> findings = Log.getFindings().stream().map(finding -> finding.getType() + " "
        + finding).toList();
    Log.getFindings().clear();
    return findings;
  }
  
  /**
   * @return what has been logged, and empties the log: per finding its kind, the line and the
   * column it points to, if it has a position, and its text. The name of the file is left out,
   * its form depends on the platform.
   */
  protected List<String> describeFindings() {
    final List<String> findings = Log.getFindings().stream().map(finding -> finding.getType()
        + finding.getSourcePosition().map(position -> " <" + position.getLine() + "," + position
            .getColumn() + ">").orElse("") + " " + finding.getMsg()).toList();
    Log.getFindings().clear();
    return findings;
  }
  
  /* ======================================================================
   * What the interpreter refuses
   * ====================================================================== */
  
  /** A signal for an element of another process is refused like one that is not enabled. */
  @Test
  public void testSignalsForElementsOfAnotherProcess() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ASTWFProcess foreign = load(MODELS + "EventProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessInterpreter foreignInterpreter = ProcessInterpreterBuilder.buildDefault(foreign);
    final ASTWFActivity foreignActivity = activity(foreignInterpreter, "RequestOffer");
    final ASTWFEvent foreignEvent = event(foreignInterpreter, "OfferReceived");
    
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.start(instance);
    final Object frameOfTheInterpreter = interpreter.getTopMostFrame();
    interpreter.complete(instance, foreignActivity);
    interpreter.occur(instance, foreignEvent);
    interpreter.occur(instance, foreignEvent);
    final String notEnabled = "ERROR 0xWFM9205 Event 'OfferReceived' is not enabled in state"
        + " BPMNState[tokens=; running=Prepare; waiting=].";
    assertEquals(List.of("ERROR 0xWFM9204 Activity 'RequestOffer' is not running.", notEnabled,
        notEnabled), describeFindings());
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(instance)));
    assertTrue(interpreter.getTrace(instance).isEmpty());
    // the refusal is put together without a traversal, which would renew the frame of the
    // interpreter
    assertSame(frameOfTheInterpreter, interpreter.getTopMostFrame());
    
    // the state of a foreign element is read as empty, nothing of it can be written
    assertFalse(interpreter.isRunning(instance, foreignActivity));
    assertFalse(interpreter.isWaiting(instance, foreignEvent));
    assertEquals(0, interpreter.getIterations(instance, foreignActivity));
    assertEquals(0, interpreter.countTokens(instance, foreignEvent.getOutgoingsList().get(0)));
    assertEquals("RequestOffer", interpreter.getQualifiedName(foreignActivity));
    assertEquals(Optional.empty(), interpreter.getScope(foreignActivity));
    final List<Executable> writes = List.of(() -> interpreter.addRunning(instance, foreignActivity),
        () -> interpreter.setIterations(instance, foreignActivity, 1), () -> interpreter.addWaiting(
            instance, foreignEvent), () -> interpreter.addThrown(instance, foreignEvent),
        () -> interpreter.addToken(instance, foreignEvent.getOutgoingsList().get(0)),
        () -> interpreter.setBehavior(foreignEvent, MICalculationVoid.NOOP_CALC));
    for (Executable write : writes) {
      assertThrows(IllegalArgumentException.class, write);
    }
    assertEquals(List.of("Start"), names(interpreter.getThrown(instance)));
    
    // null is no element; the methods that read the state of an element answer as for a foreign
    // one
    assertThrows(NullPointerException.class, () -> interpreter.complete(instance, null));
    assertThrows(NullPointerException.class, () -> interpreter.occur(instance, null));
    assertThrows(NullPointerException.class, () -> interpreter.addThrown(instance, null));
    assertThrows(NullPointerException.class, () -> interpreter.addToken(instance, null));
    assertFalse(interpreter.isRunning(instance, null));
    assertFalse(interpreter.isWaiting(instance, null));
    assertEquals(0, interpreter.countTokens(instance, null));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** A frame that another interpreter created is no instance: every method refuses it. */
  @Test
  public void testAFrameOfAnotherInterpreterIsRefused() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    // an interpreter of another process, and a second interpreter of the same process
    final ProcessInterpreter other = ProcessInterpreterBuilder.buildDefault(load(MODELS
        + "SimpleProcess"));
    final ProcessInterpreter twin = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame ofOther = other.newInstance();
    final ProcessFrame ofTwin = twin.newInstance();
    
    assertEquals(33, assertRefused(interpreter, ofOther));
    assertEquals(33, assertRefused(interpreter, ofTwin));
    // nothing has been written into the frames, their own interpreters execute them
    assertFalse(other.isStarted(ofOther));
    assertFalse(twin.isStarted(ofTwin));
    assertTrue(twin.snapshotVariables(ofTwin).isEmpty());
    other.start(ofOther);
    twin.start(ofTwin);
    assertEquals(List.of("Prepare"), names(other.getRunning(ofOther)));
    
    // a copy of an instance is an instance of the same interpreter
    final ProcessFrame instance = interpreter.newInstance();
    assertFalse(interpreter.isStarted(interpreter.copy(instance)));
    assertThrows(NullPointerException.class, () -> interpreter.start(null));
    assertThrows(NullPointerException.class, () -> interpreter.isFinished(null));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** @return the number of methods of the interpreter that have refused the frame */
  protected int assertRefused(final ProcessInterpreter interpreter, final ProcessFrame foreign) {
    final ASTWFActivity check = activity(interpreter, "Check");
    final ASTWFEvent start = event(interpreter, "Start");
    final VariableSymbol amount = variable(interpreter, "amount");
    final SequenceFlow flow = check.getOutgoingsList().get(0);
    final ASTExpression condition = interpreter.getNodes().stream().flatMap(node -> node
        .getOutgoingsList().stream()).filter(SequenceFlow::isConditional).findFirst().orElseThrow()
        .getConditions().get(0).getExpression();
    
    final List<Executable> calls = List.of(() -> interpreter.copy(foreign), () -> interpreter.start(
        foreign), () -> interpreter.complete(foreign, check), () -> interpreter.occur(foreign,
            start), () -> interpreter.completeAllRunning(foreign), () -> interpreter
                .getEnabledSignals(foreign), () -> interpreter.isDeadlocked(foreign),
        () -> interpreter.setVariable(foreign, amount, new MCValueInt(1)), () -> interpreter
            .getVariable(foreign, amount), () -> interpreter.isAssigned(foreign, amount),
        () -> interpreter.snapshotVariables(foreign), () -> interpreter.evaluate(foreign,
            condition), () -> interpreter.countTokens(foreign, flow), () -> interpreter.getTokens(
                foreign), () -> interpreter.getRunning(foreign), () -> interpreter.isRunning(
                    foreign, check), () -> interpreter.getWaiting(foreign), () -> interpreter
                        .isWaiting(foreign, start), () -> interpreter.getIterations(foreign, check),
        () -> interpreter.getThrown(foreign), () -> interpreter.getTrace(foreign), () -> interpreter
            .isTerminated(foreign), () -> interpreter.isFailed(foreign), () -> interpreter
                .getFailure(foreign), () -> interpreter.isFinished(foreign), () -> interpreter
                    .isStarted(foreign), () -> interpreter.addToken(foreign, flow),
        () -> interpreter.addRunning(foreign, check), () -> interpreter.addWaiting(foreign, start),
        () -> interpreter.addThrown(foreign, start), () -> interpreter.setIterations(foreign, check,
            1), () -> interpreter.setTerminated(foreign), () -> interpreter.setFailed(foreign,
                "refused"));
    for (Executable call : calls) {
      final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, call);
      assertTrue(refused.getMessage().startsWith("The frame is no instance of the process '"
          + interpreter.getProcess().getName() + "'"), refused.getMessage());
    }
    return calls.size();
  }
  
  /** A new instance has not been started, although it carries no token, like one that ended. */
  @Test
  public void testANewInstanceIsNotStarted() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    
    final ProcessFrame instance = interpreter.newInstance();
    assertFalse(interpreter.isStarted(instance));
    assertTrue(interpreter.isFinished(instance));
    // the values of the data objects do not count
    interpreter.setVariable(instance, variable(interpreter, "amount"), new MCValueInt(150));
    assertFalse(interpreter.isStarted(instance));
    assertFalse(interpreter.isStarted(interpreter.copy(instance)));
    
    interpreter.start(instance);
    assertTrue(interpreter.isStarted(instance));
    assertFalse(interpreter.isFinished(instance));
    assertTrue(interpreter.isStarted(interpreter.copy(instance)));
    interpreter.completeAllRunning(instance);
    assertTrue(interpreter.isStarted(instance));
    assertTrue(interpreter.isFinished(instance));
    
    // state that is written into an instance counts like state that a step left
    final ProcessFrame restored = interpreter.newInstance();
    interpreter.addThrown(restored, event(interpreter, "Start"));
    assertTrue(interpreter.isStarted(restored));
    assertTrue(interpreter.isFinished(restored));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** The methods of the super class address the frame of the interpreter, which is no instance. */
  @Test
  public void testMethodsOnTheFrameOfTheInterpreterAreRefused() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol amount = variable(interpreter, "amount");
    
    assertThrows(UnsupportedOperationException.class, () -> interpreter.setVariable(amount,
        new MCValueInt(1)));
    assertThrows(UnsupportedOperationException.class, () -> interpreter.getVariable(amount));
    assertThrows(UnsupportedOperationException.class, () -> interpreter.addVariable(amount));
    assertThrows(UnsupportedOperationException.class, () -> interpreter.addVariable(amount,
        new MCValueInt(1)));
    
    // a symbol that is no data object of the process, and a value that does not fit
    final ProcessFrame instance = interpreter.newInstance();
    final VariableSymbol unknown = load(MODELS + "Conditions").getSpannedScope().resolveVariable(
        "n").orElseThrow();
    assertThrows(IllegalArgumentException.class, () -> interpreter.setVariable(instance, unknown,
        new MCValueInt(1)));
    assertFalse(interpreter.isAssigned(instance, unknown));
    assertThrows(IllegalStateException.class, () -> interpreter.setVariable(instance, amount,
        new MCValueBoolean(true)));
    assertFalse(interpreter.isAssigned(instance, amount));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /* ======================================================================
   * Expressions that are not built with the process
   * ====================================================================== */
  
  /**
   * An expression that the token game does not evaluate is built when it is evaluated: not at all
   * as long as a data object it reads has no value, and what the type check reports is logged by
   * the evaluation that builds it. Nothing of the expression is kept. So the type check, which
   * finds the type in its store from then on, is not heard again when the expression is evaluated
   * once more; that differs from an expression that is built with the process.
   */
  @Test
  public void testAnExpressionThatIsBuiltOnDemand() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedTrigger").getWFProcess();
    Log.getFindings().clear();
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final VariableSymbol amount = variable(interpreter, "amount");
    final VariableSymbol which = variable(interpreter, "which");
    final ASTExpression trigger = ((ASTWFEventTriggerConditional) event(interpreter, "Watch")
        .getTrigger()).getExpression();
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.setVariable(instance, which, new MCValueBoolean(true));
    
    // 'amount' has no value: the expression is not even built, so nothing is reported
    MCValue value = interpreter.evaluate(instance, trigger);
    assertTrue(value.asError().endsWith("The data object 'amount' has no value."), value.asError());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    
    // now it is built, and the type check reports it
    interpreter.setVariable(instance, amount, new MCValueInt(5));
    value = interpreter.evaluate(instance, trigger);
    assertTrue(value.isError());
    // the finding has the text of the type check of MontiCore
    final List<String> findings = describeFindings();
    assertEquals(1, findings.size(), findings.toString());
    assertTrue(findings.get(0).startsWith("ERROR <15,26> 0xB0113 "), findings.toString());
    
    // evaluated again, the type check finds the type in its store and stays silent
    assertEquals(value.asError(), interpreter.evaluate(instance, trigger).asError());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    
    // nothing of the expression is kept, however often it is evaluated
    assertFalse(interpreter.workflowData.isPresentEvaluation(trigger));
    assertFalse(interpreter.workflowData.isPresentReadVariables(trigger));
    // an expression of the process is not built on demand
    final ASTWFProcess other = load(MODELS + "Conditions");
    final ProcessInterpreter conditions = ProcessInterpreterBuilder.buildDefault(other);
    final ASTExpression built = other.getFlowElementList().stream().flatMap(element -> element
        .getOutgoingsList().stream()).filter(SequenceFlow::isConditional).findFirst().orElseThrow()
        .getConditions().get(0).getExpression();
    assertTrue(conditions.workflowData.isPresentEvaluation(built));
    assertThrows(IllegalArgumentException.class, () -> conditions.workflowHandler.evaluateOnce(
        built, conditions.newInstance()));
    assertTrue(conditions.workflowData.isPresentEvaluation(built));
  }
  
  /**
   * The frames of the instances are laid out when the interpreter is built. An expression that is
   * built later cannot get slots of its own; if building it declares a variable, it is refused.
   */
  @Test
  public void testAnExpressionBuiltOnDemandMustNotDeclareVariables() {
    final ASTWFProcess process = load(MODELS + "Conditions");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTExpression trigger = ((ASTWFEventTriggerConditional) event(interpreter, "Watch")
        .getTrigger()).getExpression();
    final ASTExpression condition = activity(interpreter, "Decide").getOutgoingsList().stream()
        .filter(SequenceFlow::isConditional).findFirst().orElseThrow().getConditions().get(0)
        .getExpression();
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.setVariable(instance, variable(interpreter, "n"), new MCValueInt(99));
    interpreter.setVariable(instance, variable(interpreter, "a"), new MCValueBoolean(true));
    assertTrue(interpreter.evaluate(instance, trigger).asBoolean());
    
    // as a handler of a sub-language might do: a variable is declared for every name that is met
    interpreter.workflowHandler.getTraverser().add4ExpressionsBasis(new ExpressionsBasisVisitor2() {
      
      @Override
      public void visit(final ASTNameExpression node) {
        interpreter.layout.declare("declared for " + node.getName(), interpreter.layout.intType);
      }
      
    });
    final IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
        () -> interpreter.evaluate(instance, trigger));
    assertTrue(refused.getMessage().startsWith("The expression declares variables, it cannot be"
        + " evaluated on the instances of 'Conditions'."), refused.getMessage());
    assertFalse(interpreter.workflowData.isPresentEvaluation(trigger));
    assertFalse(interpreter.workflowData.isPresentReadVariables(trigger));
    
    // an expression of the process has been built before, nothing is traversed for it anymore
    assertTrue(interpreter.evaluate(instance, condition).asBoolean());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * No expression handler of MontiCore builds a calculation for the literal {@code null}. A
   * condition that consists of it cannot be evaluated; the interpreter reports that with the text
   * of the framework whenever the condition is evaluated. The framework leaves its stack behind
   * when it fails to build an expression. The interpreter clears that up, so the other conditions
   * of the process are not affected, also those that are evaluated for the first time afterwards.
   */
  @Test
  public void testAnExpressionThatNoHandlerBuilds() {
    final ASTWFProcess process = loadModel(MODELS + "NullCondition").getWFProcess();
    Log.getFindings().clear();
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    final VariableSymbol amount = variable(interpreter, "amount");
    
    // 'amount' leads to the condition that is the literal: the step ends with the error
    final List<String> actual = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      final ProcessFrame instance = interpreter.newInstance();
      interpreter.setVariable(instance, amount, new MCValueInt(5));
      interpreter.start(instance);
      actual.addAll(takeFindings());
      assertTrue(interpreter.getRunning(instance).isEmpty());
      assertTrue(interpreter.isDeadlocked(instance));
    }
    assertEquals(2, actual.size(), actual.toString());
    assertEquals(actual.get(0), actual.get(1));
    assertTrue(actual.get(0).contains("0xWFM9201 Evaluation of an expression failed:"
        + " java.lang.IllegalStateException occured: 0xF1111 internal error: Interpreter stack is"
        + " not clean after traversal. The interpreter is misconfigured."), actual.toString());
    
    // 'amount' leads past the literal, to a condition that has not been evaluated before
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.setVariable(instance, amount, new MCValueInt(0));
    interpreter.start(instance);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    assertEquals(List.of("No"), names(interpreter.getRunning(instance)));
    
    // nothing of the failed build is left on the stacks that the handlers share
    assertTrue(interpreter.workflowData.getFrameLayoutStack().isEmpty());
    assertFalse(interpreter.workflowData.isPresentCalculation());
  }
  
  /* ======================================================================
   * Building
   * ====================================================================== */
  
  /** The builder says what is missing instead of failing somewhere inside. */
  @Test
  public void testTheBuilderChecksItsPreconditions() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    assertThrows(NullPointerException.class, () -> ProcessInterpreterBuilder.buildDefault(null));
    
    // without the primitive types the slots of the control flow state cannot be declared
    WorkflowMill.globalScope().clear();
    final IllegalStateException missing = assertThrows(IllegalStateException.class,
        () -> ProcessInterpreterBuilder.buildDefault(process));
    assertTrue(missing.getMessage().contains("BasicSymbolsMill.initializePrimitives()"), missing
        .getMessage());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * An expression that the type check reports does not end the JVM while the interpreter is built,
   * also if the log fails quickly: the finding is kept for the evaluation of the expression. The
   * setting of the log is restored, and a build that fails leaves no error in the log that would
   * end the JVM instead of the exception.
   */
  @Test
  public void testBuildingWithALogThatFailsQuickly() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedConditions").getWFProcess();
    Log.getFindings().clear();
    final AtomicInteger ended = new AtomicInteger();
    Log.setErrorHook(ended::incrementAndGet);
    Log.enableFailQuick(true);
    try {
      final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
      assertTrue(Log.isFailQuickEnabled());
      assertEquals(0, ended.get());
      assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
      assertEquals(process, interpreter.getProcess());
      
      final ProcessInterpreterBuilder failing = new ProcessInterpreterBuilder() {
        
        @Override
        protected ProcessInterpreter assemble(final ASTWFProcess process) {
          Log.warn("0xWFMTEST a warning that building logs");
          Log.error("0xWFMTEST an error that building logs");
          throw new UnsupportedOperationException("building failed");
        }
        
      };
      assertThrows(UnsupportedOperationException.class, () -> failing.build(process));
      assertTrue(Log.isFailQuickEnabled());
      assertEquals(0, ended.get());
      assertEquals(1, Log.getFindings().size(), Log.getFindings().toString());
      assertTrue(Log.getFindings().get(0).isWarning());
    }
    finally {
      Log.enableFailQuick(false);
    }
    
    // a log that does not fail quickly stays that way
    Log.getFindings().clear();
    ProcessInterpreterBuilder.buildDefault(process);
    assertFalse(Log.isFailQuickEnabled());
    assertEquals(0, ended.get());
  }
  
  /** Once the process has been traversed, the calculations of its flow nodes are final. */
  @Test
  public void testTheCalculationsAreFinalAfterPhaseOne() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity prepare = activity(interpreter, "Prepare");
    final ElementCalculations ofActivity = interpreter.workflowData.getElementCalculations(prepare);
    final ElementCalculations ofEvent = interpreter.workflowData.getElementCalculations(event(
        interpreter, "Start"));
    
    final List<Executable> writes = List.of(() -> ofActivity.setIsEnabled(frame -> true),
        () -> ofActivity.setFire(MICalculationVoid.NOOP_CALC), () -> ofActivity.setExecute(
            MICalculationVoid.NOOP_CALC), () -> ofActivity.setSignal(MICalculationVoid.NOOP_CALC),
        () -> ofActivity.setCompleteActivity(MICalculationVoid.NOOP_CALC), () -> ofEvent
            .setThrowEvent(MICalculationVoid.NOOP_CALC), () -> interpreter.workflowData
                .addElementCalculations(prepare));
    for (Executable write : writes) {
      final IllegalStateException refused = assertThrows(IllegalStateException.class, write);
      assertTrue(refused.getMessage().startsWith("The process has been traversed"), refused
          .getMessage());
    }
    
    // an activity has no calculation that lets it occur, an event has none that completes it
    assertTrue(assertThrows(IllegalStateException.class, ofActivity::getThrowEvent).getMessage()
        .startsWith("The flow node is no event"));
    assertTrue(assertThrows(IllegalStateException.class, ofEvent::getCompleteActivity).getMessage()
        .startsWith("The flow node is no activity"));
    
    // the behavior stays writable, and the process runs with the calculations it was built with
    final List<String> executed = new ArrayList<>();
    ofActivity.setBehavior(frame -> executed.add("Prepare"));
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.start(instance);
    interpreter.completeAllRunning(instance);
    assertTrue(interpreter.isFinished(instance));
    assertEquals(List.of("Prepare"), executed);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** The counters of an instance do not wrap: one more than they can hold is an exception. */
  @Test
  public void testTheCountersOfAnInstanceDoNotWrap() {
    final ASTWFProcess process = load(MODELS + "SimpleProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity prepare = activity(interpreter, "Prepare");
    final ASTWFActivity ship = activity(interpreter, "Ship");
    final SequenceFlow flow = prepare.getOutgoingsList().get(0);
    final ProcessFrame instance = interpreter.newInstance();
    
    // the tokens of a flow
    interpreter.addToken(instance, flow);
    interpreter.layout.getTokenPlace(flow).count.set(instance, Integer.MAX_VALUE);
    assertThrows(ArithmeticException.class, () -> interpreter.addToken(instance, flow));
    assertEquals(Integer.MAX_VALUE, interpreter.countTokens(instance, flow));
    
    // the iterations of an activity
    interpreter.addRunning(instance, prepare);
    interpreter.setIterations(instance, prepare, Integer.MAX_VALUE);
    assertThrows(ArithmeticException.class, () -> interpreter.layout.getActivityPlace(
        prepare).iterations.increment(instance));
    assertEquals(Integer.MAX_VALUE, interpreter.getIterations(instance, prepare));
    
    // the sequence numbers that keep the order of what an instance holds
    interpreter.layout.counter.set(instance, Integer.MAX_VALUE);
    assertThrows(ArithmeticException.class, () -> interpreter.addRunning(instance, ship));
    assertFalse(interpreter.isRunning(instance, ship));
    assertEquals(Integer.MAX_VALUE, interpreter.layout.counter.get(instance));
    assertEquals(List.of("Prepare"), names(interpreter.getRunning(instance)));
  }
  
  /** The parts of the interpreter check what they are given. */
  @Test
  public void testThePartsCheckTheirArguments() {
    final ASTWFProcess process = load(MODELS + "GatewayProcess");
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ASTWFActivity check = activity(interpreter, "Check");
    final ASTFlowElement decision = node(interpreter, "Decision");
    
    // only a gateway has a type and a direction
    assertTrue(interpreter.layout.gatewayType(decision).isExclusive());
    assertFalse(interpreter.layout.isMerging(decision));
    assertThrows(IllegalArgumentException.class, () -> interpreter.layout.gatewayType(check));
    assertThrows(IllegalArgumentException.class, () -> interpreter.layout.isMerging(check));
    
    // a nested traversal is undone down to the depth that the stack had before it, never below
    final WorkflowInterpreterData data = new WorkflowInterpreterData();
    data.restore(0);
    data.getFrameLayoutStack().push(interpreter.layout.getFrameLayout());
    data.getFrameLayoutStack().push(interpreter.layout.getFrameLayout());
    data.putCalculation(MICalculationVoid.NOOP_CALC);
    data.restore(1);
    assertEquals(1, data.getFrameLayoutStack().size());
    assertFalse(data.isPresentCalculation());
    assertThrows(IllegalStateException.class, () -> data.restore(2));
    
    // the handlers need the way in which their interpreter executes a calculation
    assertThrows(IllegalStateException.class, data::getCalculateWithCatch);
    assertThrows(NullPointerException.class, () -> data.setCalculateWithCatch(null));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /**
   * No model is refused: an interpreter can be built for every example of the engine and for
   * every model of these tests, also for those that the CoCos reject. Building it logs nothing,
   * building it again gives the same nodes and limitations, and an instance can be started.
   */
  @Test
  public void testNoModelIsRefused() throws IOException {
    final List<String> examples = modelsIn(Path.of(EXAMPLES_DIR));
    final List<String> models = modelsIn(Path.of(MODEL_DIR, MODELS.split("\\.")));
    assertEquals(8, examples.size(), examples.toString());
    assertTrue(models.size() >= 63, models.toString());
    
    final List<String> built = new ArrayList<>();
    for (String name : examples) {
      setUp();
      built.add(assertBuilt(loadExample(name)));
    }
    for (String name : models) {
      setUp();
      final ASTWFProcess process = loadModel(MODELS + name).getWFProcess();
      Log.getFindings().clear();
      built.add(assertBuilt(process));
    }
    assertEquals(examples.size() + models.size(), built.size());
  }
  
  /** @return the names of the models in the directory, without their file extension */
  protected List<String> modelsIn(final Path directory) throws IOException {
    try (
        Stream<Path> files = Files.list(directory)
    ) {
      return files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(".wfm"))
          .map(file -> file.substring(0, file.length() - ".wfm".length())).sorted().toList();
    }
  }
  
  /** @return the name of the process, after an interpreter has been built for it twice */
  protected String assertBuilt(final ASTWFProcess process) {
    final ProcessInterpreter first = ProcessInterpreterBuilder.buildDefault(process);
    assertEquals(List.of(), takeFindings(), process.getName());
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    assertEquals(List.of(), takeFindings(), process.getName());
    assertSame(process, interpreter.getProcess(), process.getName());
    assertEquals(first.getNodes(), interpreter.getNodes(), process.getName());
    assertEquals(first.getLimitations(), interpreter.getLimitations(), process.getName());
    
    // the instance starts; what the start logs is checked in the tests of the model
    final ProcessFrame instance = interpreter.newInstance();
    interpreter.start(instance);
    assertTrue(interpreter.isStarted(instance), process.getName());
    Log.getFindings().clear();
    return process.getName();
  }
  
}
