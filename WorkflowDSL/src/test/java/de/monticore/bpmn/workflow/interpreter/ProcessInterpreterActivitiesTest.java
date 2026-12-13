/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Tests how the {@link ProcessInterpreter} executes activities and scopes: sub-processes, loop and
 * multi-instance markers, terminate events, errors and the cancellation of what is inside a
 * sub-process. Every test plays a fixed sequence of signals on an instance, cf. {@link Scenario},
 * and states after every step what has to have happened.
 */
public class ProcessInterpreterActivitiesTest extends AbstractScenarioTest {
  
  /* ======================================================================
   * Sub-processes
   * ====================================================================== */
  
  /** The inner flow of a sub-process starts with it, and it completes when nothing is left. */
  @Test
  public void testASubProcessIsExecutedInside() {
    final Scenario scenario = new Scenario(loadExample("Validation")).set("valid", true);
    
    assertEquals(List.of("EVENT_OCCURRED Submitted", "ACTIVITY_STARTED Validate",
        "EVENT_OCCURRED Validate.Begin", "ACTIVITY_STARTED Validate.CheckData"), scenario.start());
    assertEquals(List.of("Validate", "Validate.CheckData"), scenario.running());
    // the environment completes the task inside and may trigger the boundary event
    assertEquals(List.of("Validate.CheckData", "Validate.OnInvalid"), scenario.enabled());
    
    // the sub-process itself cannot be completed from outside
    assertEquals(List.of(), scenario.complete("Validate"));
    assertEquals(List.of("ERROR 0xWFM9211 Sub-process 'Validate' completes on its own as soon as"
        + " its inner flow has ended, it cannot be completed from outside."), scenario.findings);
    assertEquals(List.of("Validate", "Validate.CheckData"), scenario.running());
    
    assertEquals(List.of("ACTIVITY_COMPLETED Validate.CheckData", "EVENT_OCCURRED Validate.Passed",
        "ACTIVITY_COMPLETED Validate", "ACTIVITY_STARTED Review"), scenario.complete(
            "Validate.CheckData"));
    
    // the review has two instances
    assertEquals(List.of("ACTIVITY_REPEATED Review"), scenario.complete("Review"));
    assertEquals(1, scenario.iterations("Review"));
    assertEquals(List.of("ACTIVITY_COMPLETED Review", "EVENT_OCCURRED Accepted"), scenario.complete(
        "Review"));
    assertEquals(0, scenario.iterations("Review"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** Sub-processes inside each other; levels that wait for a start event or have none. */
  @Test
  public void testNestedSubProcesses() {
    final Scenario scenario = new Scenario(load(MODELS + "NestedSubProcess"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Outer",
        "EVENT_OCCURRED Outer.OuterStart", "ACTIVITY_STARTED Outer.Check"), scenario.start());
    
    // every start event of 'Inner' has a trigger, so they wait
    final List<String> armed = List.of("ACTIVITY_COMPLETED Outer.Check",
        "ACTIVITY_STARTED Outer.Inner", "EVENT_ARMED Outer.Inner.Mail",
        "EVENT_ARMED Outer.Inner.Late");
    assertEquals(armed, scenario.complete("Outer.Check"));
    assertEquals(List.of("Outer.Inner.Mail", "Outer.Inner.Late"), scenario.enabled());
    
    // nothing can be completed, so no step is taken: the trace is still the one of the last step
    assertEquals(armed, scenario.completeAllRunning());
    assertEquals(List.of("Outer", "Outer.Inner"), scenario.running());
    
    // the first start event that occurs starts the inner flow, the other one does not anymore
    assertEquals(List.of("EVENT_DISARMED Outer.Inner.Mail", "EVENT_OCCURRED Outer.Inner.Late",
        "ACTIVITY_STARTED Outer.Inner.Check"), scenario.occur("Outer.Inner.Late"));
    
    // 'Loose' has no start event: its tasks without incoming flow start on their own
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Inner.Check", "EVENT_OCCURRED Outer.Inner"
        + ".InnerEnd", "ACTIVITY_COMPLETED Outer.Inner", "ACTIVITY_STARTED Outer.Loose",
        "ACTIVITY_STARTED Outer.Loose.Left", "ACTIVITY_STARTED Outer.Loose.Right"), scenario
            .complete("Outer.Inner.Check"));
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Loose.Right", "EVENT_OCCURRED Outer.Loose"
        + ".LooseEnd"), scenario.complete("Outer.Loose.Right"));
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Loose.Left", "ACTIVITY_STARTED Outer.Loose"
        + ".Last"), scenario.complete("Outer.Loose.Left"));
    
    // nothing starts in 'Idle', so it ends in the step it starts in; the levels end inside out
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Loose.Last", "EVENT_OCCURRED Outer.Loose"
        + ".LooseEnd", "ACTIVITY_COMPLETED Outer.Loose", "ACTIVITY_STARTED Outer.Idle",
        "ACTIVITY_COMPLETED Outer.Idle", "EVENT_OCCURRED Outer.OuterEnd",
        "ACTIVITY_COMPLETED Outer", "ACTIVITY_STARTED Check"), scenario.complete(
            "Outer.Loose.Last"));
    
    assertEquals(List.of("ACTIVITY_COMPLETED Check", "EVENT_OCCURRED Done"), scenario
        .completeAllRunning());
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** Of two sub-processes that have ended, the one that started first is completed first. */
  @Test
  public void testTheSubProcessThatStartedFirstEndsFirst() {
    final Scenario scenario = new Scenario(load(MODELS + "SubProcessEndOrder"));
    
    // 'Second' is declared first, but its token takes a detour
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED First",
        "EVENT_OCCURRED First.FirstStart", "EVENT_OCCURRED First.FirstEnd", "EVENT_OCCURRED Detour",
        "ACTIVITY_STARTED Second", "EVENT_OCCURRED Second.SecondStart",
        "EVENT_OCCURRED Second.SecondEnd", "ACTIVITY_COMPLETED First",
        "ACTIVITY_STARTED AfterFirst", "ACTIVITY_COMPLETED Second", "ACTIVITY_STARTED AfterSecond"),
        scenario.start());
    assertEquals(List.of("AfterFirst", "AfterSecond"), scenario.running());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** Transactions and ad-hoc sub-processes are executed like embedded sub-processes. */
  @Test
  public void testTransactionAndAdHocSubProcess() {
    final Scenario scenario = new Scenario(load(MODELS + "TransactionAdHoc")).set("fine", false);
    assertEquals(List.of("0xWFM9221 Transaction 'Booking' is executed like an embedded sub-process;"
        + " cancellation and compensation are not executed.",
        "0xWFM9226 Event 'Booking.OnCancel' cancels a transaction, which is not executed: it only"
            + " passes its token on.",
        "0xWFM9226 Event 'Booking.Cancelled' cancels a transaction, which is not executed: it only"
            + " passes its token on.",
        "0xWFM9222 Ad-hoc sub-process 'Prepare' is executed like an embedded sub-process; its"
            + " completion condition and its ordering are not evaluated."), scenario.interpreter
                .getLimitations());
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Booking",
        "EVENT_OCCURRED Booking.Begin", "ACTIVITY_STARTED Booking.Reserve"), scenario.start());
    assertEquals(List.of("Booking.Reserve", "Booking.OnCancel"), scenario.enabled());
    
    // the cancel end event only ends its path; the tasks of the ad-hoc sub-process start at once
    assertEquals(List.of("ACTIVITY_COMPLETED Booking.Reserve", "EVENT_OCCURRED Booking.Cancelled",
        "ACTIVITY_COMPLETED Booking", "ACTIVITY_STARTED Prepare", "ACTIVITY_STARTED Prepare.Pick",
        "ACTIVITY_STARTED Prepare.Pack"), scenario.complete("Booking.Reserve"));
    assertEquals(List.of(), scenario.complete("Prepare"));
    assertTrue(scenario.findings.get(0).contains("0xWFM9211 Sub-process 'Prepare'"),
        scenario.findings.toString());
    
    scenario.completeAllRunning();
    assertTrue(scenario.isFinished());
    assertEquals(List.of("Start", "Booking.Begin", "Booking.Cancelled", "Done"), scenario.thrown());
  }
  
  /** A token that rests inside a sub-process keeps it active, nothing else has to be there. */
  @Test
  public void testATokenKeepsASubProcessActive() {
    final Scenario scenario = new Scenario(load(MODELS + "StuckSubProcess"));
    scenario.start();
    
    // the merge waits for a branch that never comes
    assertEquals(List.of("ACTIVITY_COMPLETED Stuck.Only"), scenario.complete("Stuck.Only"));
    assertEquals(List.of("FromOnlyToBoth"), scenario.tokens());
    assertEquals(List.of("Stuck"), scenario.running());
    assertEquals(List.of("Stuck.Rescue"), scenario.enabled());
    assertFalse(scenario.isFinished());
    
    // the boundary event removes the token without a trace
    assertEquals(List.of("ACTIVITY_CANCELLED Stuck", "EVENT_OCCURRED Stuck.Rescue",
        "ACTIVITY_STARTED Recover"), scenario.occur("Stuck.Rescue"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of(), scenario.findings);
  }
  
  /* ======================================================================
   * Loops and multi-instance activities
   * ====================================================================== */
  
  /** A loop that is checked before an iteration; its maximum; the skipped task. */
  @Test
  public void testStandardLoopWhile() {
    final ASTWFProcess process = load(MODELS + "StandardLoop");
    
    // the condition does not hold when the task is to start: the task is not executed at all
    final Scenario skipped = new Scenario(process).withBehaviors().set("more", false);
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_OCCURRED Done"), skipped.start());
    assertEquals(List.of("Start", "Done"), skipped.executed);
    assertTrue(skipped.isFinished());
    
    // the condition holds all the time: the task ends with its third iteration
    final Scenario repeated = new Scenario(process).withBehaviors().set("more", true);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Work"), repeated.start());
    assertEquals(List.of("ACTIVITY_REPEATED Work"), repeated.complete("Work"));
    assertEquals(1, repeated.iterations("Work"));
    assertEquals(List.of("ACTIVITY_REPEATED Work"), repeated.complete("Work"));
    assertEquals(2, repeated.iterations("Work"));
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "EVENT_OCCURRED Done"), repeated.complete(
        "Work"));
    assertEquals(0, repeated.iterations("Work"));
    // the behavior of the task ran once per iteration
    assertEquals(List.of("Start", "Work", "Work", "Work", "Done"), repeated.executed);
    
    // the condition does not hold anymore after the first iteration
    final Scenario once = new Scenario(process).set("more", true);
    once.start();
    once.set("more", false);
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "EVENT_OCCURRED Done"), once.complete("Work"));
    assertEquals(List.of(), once.findings);
  }
  
  /** A loop that is checked after an iteration; a boundary event resets its iterations. */
  @Test
  public void testStandardLoopUntil() {
    // the task is entered although its condition holds already
    final Scenario entered = new Scenario(load(MODELS + "LoopUntilMax")).set("ok", true);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Retry"), entered.start());
    assertEquals(List.of("ACTIVITY_COMPLETED Retry", "EVENT_OCCURRED Done"), entered.complete(
        "Retry"));
    
    final Scenario scenario = new Scenario(load(MODELS + "LoopUntilNoMax")).set("ok", false);
    scenario.start();
    assertEquals(List.of("EVENT_OCCURRED Remind", "ACTIVITY_STARTED Nudge"), scenario.occur(
        "Remind"));
    assertEquals(List.of("ACTIVITY_REPEATED Retry"), scenario.complete("Retry"));
    assertEquals(List.of("ACTIVITY_REPEATED Retry"), scenario.complete("Retry"));
    assertEquals(2, scenario.iterations("Retry"));
    // a task that repeats keeps its place among the running activities
    assertEquals(List.of("Retry", "Nudge"), scenario.running());
    
    // the interrupting boundary event cancels the task with its iterations; it starts anew
    assertEquals(List.of("ACTIVITY_CANCELLED Retry", "EVENT_OCCURRED Timeout",
        "ACTIVITY_STARTED Retry"), scenario.occur("Timeout"));
    assertEquals(0, scenario.iterations("Retry"));
    assertEquals(List.of("Nudge", "Retry"), scenario.running());
    
    scenario.set("ok", true);
    assertEquals(List.of("ACTIVITY_COMPLETED Retry", "EVENT_OCCURRED Done"), scenario.complete(
        "Retry"));
    assertEquals(List.of(), scenario.findings);
  }
  
  /** A loop condition that cannot be evaluated: a 'while' ends, an 'until' goes on. */
  @Test
  public void testLoopConditionWithoutValue() {
    final Scenario until = new Scenario(load(MODELS + "LoopUntilNoMax"));
    until.start();
    assertEquals(List.of("ACTIVITY_REPEATED Retry"), until.complete("Retry"));
    assertEquals(1, until.findings.size());
    assertTrue(until.findings.get(0).contains("0xWFM9214 An expression reads the data object(s)"
        + " [ok], which have no value."), until.findings.toString());
    
    // completing all activities stops at the step that failed
    assertEquals(List.of("ACTIVITY_REPEATED Retry"), until.completeAllRunning());
    assertEquals(1, until.findings.size());
    assertEquals(2, until.iterations("Retry"));
    assertEquals(List.of("Retry"), until.running());
    
    final Scenario whileLoop = new Scenario(load(MODELS + "LoopWhileNoMax"));
    assertEquals(List.of("EVENT_OCCURRED Start"), whileLoop.start());
    assertEquals(1, whileLoop.findings.size());
    assertTrue(whileLoop.findings.get(0).contains("0xWFM9214"), whileLoop.findings.toString());
    // the task has been skipped, but the step ended with the error: the token rests behind it
    assertEquals(List.of("FromPollToAfter"), whileLoop.tokens());
    assertEquals(List.of(), whileLoop.running());
  }
  
  /** A sub-process with a loop starts its inner flow once per iteration. */
  @Test
  public void testLoopingSubProcess() {
    final ASTWFProcess process = load(MODELS + "LoopSubProcess");
    final Scenario scenario = new Scenario(process).withBehaviors().set("due", true).set("ok",
        true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Pay", "EVENT_OCCURRED Pay.Begin",
        "ACTIVITY_STARTED Pay.Charge"), scenario.start());
    final List<String> repeat = List.of("ACTIVITY_COMPLETED Pay.Charge",
        "EVENT_OCCURRED Pay.Charged", "ACTIVITY_REPEATED Pay", "EVENT_OCCURRED Pay.Begin",
        "ACTIVITY_STARTED Pay.Charge");
    assertEquals(repeat, scenario.complete("Pay.Charge"));
    assertEquals(1, scenario.iterations("Pay"));
    assertEquals(repeat, scenario.complete("Pay.Charge"));
    assertEquals(2, scenario.iterations("Pay"));
    assertEquals(List.of("Pay", "Pay.Charge"), scenario.running());
    // the third iteration is the last one
    assertEquals(List.of("ACTIVITY_COMPLETED Pay.Charge", "EVENT_OCCURRED Pay.Charged",
        "ACTIVITY_COMPLETED Pay", "ACTIVITY_STARTED Between"), scenario.complete("Pay.Charge"));
    // the behavior of the sub-process runs before its inner flow starts, in every iteration
    assertEquals(List.of("Start", "Pay", "Pay.Begin", "Pay.Charge", "Pay.Charged", "Pay",
        "Pay.Begin", "Pay.Charge", "Pay.Charged", "Pay", "Pay.Begin", "Pay.Charge", "Pay.Charged",
        "Between"), scenario.executed);
    
    // 'Spin' has nothing inside that waits: it starts and ends in one step
    assertEquals(List.of("ACTIVITY_COMPLETED Between", "ACTIVITY_STARTED Spin",
        "EVENT_OCCURRED Spin.Turn", "EVENT_OCCURRED Spin.Turned", "ACTIVITY_COMPLETED Spin",
        "EVENT_OCCURRED Done"), scenario.complete("Between"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // a sub-process that is skipped does not start its inner flow
    final Scenario skipped = new Scenario(process).withBehaviors().set("due", false);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Between"), skipped.start());
    assertEquals(List.of("Start", "Between"), skipped.executed);
    
    // 'Spin' never ends: the interpreter gives up after 10001 rounds, two per iteration
    skipped.set("ok", false);
    final List<String> trace = skipped.complete("Between");
    assertEquals(1, skipped.findings.size());
    assertEquals("ERROR 0xWFM9203 The process 'LoopSubProcess' did not stabilize within 10000"
        + " steps. Is the model sound?", skipped.findings.get(0));
    assertEquals(5000, skipped.iterations("Spin"));
    assertEquals(5000, trace.stream().filter("ACTIVITY_REPEATED Spin"::equals).count());
    assertEquals(List.of("Spin"), skipped.running());
    assertEquals(List.of("FromTurnToTurned"), skipped.tokens());
  }
  
  /** The number of instances is evaluated when the task is to start and at every completion. */
  @Test
  public void testMultiInstanceByExpression() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceExpression");
    
    for (int none : new int[] { 0, -1 }) {
      final Scenario skipped = new Scenario(process).withBehaviors().set("voters", none);
      assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Tally"), skipped.start());
      assertEquals(List.of("Start", "Tally"), skipped.executed);
    }
    
    final Scenario scenario = new Scenario(process).set("voters", 3);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Vote"), scenario.start());
    assertEquals(List.of("ACTIVITY_REPEATED Vote"), scenario.complete("Vote"));
    // one voter left in the meantime: the second completion is the last one
    scenario.set("voters", 2);
    assertEquals(List.of("ACTIVITY_COMPLETED Vote", "ACTIVITY_STARTED Tally"), scenario.complete(
        "Vote"));
    assertEquals(List.of(), scenario.findings);
    
    // without a value the number is 0 after the error: skipped, and the step ends
    final Scenario missing = new Scenario(process);
    assertEquals(List.of("EVENT_OCCURRED Start"), missing.start());
    assertTrue(missing.findings.get(0).contains("0xWFM9214"), missing.findings.toString());
    assertEquals(List.of("FromVoteToTally"), missing.tokens());
  }
  
  /** One instance per element of a collection, a map or an array. */
  @Test
  public void testMultiInstanceByCollection() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceCollection");
    
    assertEquals(2, instancesOfEach(process, List.of("a", "b")));
    assertEquals(1, instancesOfEach(process, Set.of("a")));
    assertEquals(3, instancesOfEach(process, Map.of("a", 1, "b", 2, "c", 3)));
    assertEquals(2, instancesOfEach(process, new String[] { "a", "b" }));
    assertEquals(4, instancesOfEach(process, new int[4]));
    
    // no element: the task is skipped
    final Scenario empty = new Scenario(process).set("items", List.of());
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED AfterEach"), empty.start());
    assertEquals(List.of(), empty.findings);
    
    final Scenario noCollection = new Scenario(process).set("items", "text");
    assertEquals(List.of("EVENT_OCCURRED Start"), noCollection.start());
    assertEquals(List.of("ERROR 0xWFM9213 The data object 'items' that determines the number of"
        + " instances is not a collection."), noCollection.findings);
    
    final Scenario noValue = new Scenario(process);
    assertEquals(List.of("EVENT_OCCURRED Start"), noValue.start());
    assertEquals(List.of("ERROR 0xWFM9212 The data object 'items' that determines the number of"
        + " instances has no value."), noValue.findings);
    
    // a data object of that name does not exist at all
    final Scenario unknown = new Scenario(process).set("items", List.of()).set("strange", false);
    unknown.start();
    assertEquals(List.of("ACTIVITY_COMPLETED AfterEach"), unknown.complete("AfterEach"));
    assertEquals(List.of("ERROR 0xWFM9212 The data object 'nothing' that determines the number of"
        + " instances has no value."), unknown.findings);
  }
  
  /** @return how often 'Each' has to be completed if the data object 'items' has the value */
  protected int instancesOfEach(final ASTWFProcess process, final Object items) {
    final Scenario scenario = new Scenario(process).set("items", items);
    scenario.start();
    int instances = 0;
    while (scenario.running().contains("Each")) {
      scenario.complete("Each");
      instances++;
    }
    assertEquals(List.of("AfterEach"), scenario.running());
    assertEquals(List.of(), scenario.findings);
    return instances;
  }
  
  /** The completion condition ends a multi-instance task before all instances are done. */
  @Test
  public void testMultiInstanceWithCompletionCondition() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceCompletion");
    
    final Scenario early = new Scenario(process).set("enough", false);
    early.start();
    assertEquals(List.of("ACTIVITY_REPEATED Ask"), early.complete("Ask"));
    early.set("enough", true);
    assertEquals(List.of("ACTIVITY_COMPLETED Ask", "EVENT_OCCURRED Done"), early.complete("Ask"));
    
    final Scenario all = new Scenario(process).set("enough", false);
    all.start();
    for (int i = 1; i < 5; i++) {
      assertEquals(List.of("ACTIVITY_REPEATED Ask"), all.complete("Ask"));
      assertEquals(i, all.iterations("Ask"));
    }
    assertEquals(List.of("ACTIVITY_COMPLETED Ask", "EVENT_OCCURRED Done"), all.complete("Ask"));
    assertEquals(List.of(), all.findings);
    assertEquals(1, all.interpreter.getLimitations().size());
    assertTrue(all.interpreter.getLimitations().get(0).startsWith("0xWFM9223"));
  }
  
  /** An instance that is restored in the middle of a loop continues with the next iteration. */
  @Test
  public void testARestoredInstanceContinuesItsLoop() {
    final ASTWFProcess process = load(MODELS + "StandardLoop");
    
    final Scenario last = new Scenario(process).set("more", true).restoreRunning("Work", 2);
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "EVENT_OCCURRED Done"), last.complete("Work"));
    
    final Scenario notLast = new Scenario(process).set("more", true).restoreRunning("Work", 1);
    assertEquals(List.of("ACTIVITY_REPEATED Work"), notLast.complete("Work"));
    assertEquals(2, notLast.iterations("Work"));
    
    // an instance with an iteration counter has been used, it cannot be started
    final ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);
    final ProcessFrame used = interpreter.newInstance();
    interpreter.setIterations(used, activity(interpreter, "Work"), 1);
    assertThrows(IllegalStateException.class, () -> interpreter.start(used));
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
  }
  
  /** Iterations that an activity brings along are forgotten when it starts. */
  @Test
  public void testTheIterationsStartAnewWhenAnActivityStarts() {
    final Scenario scenario = new Scenario(load(MODELS + "LoopUntilNoMax")).set("ok", false)
        .restoreRunning("Nudge", 0).restoreToken("FromEntryToRetry").restoreIterations("Retry", 2);
    assertEquals(List.of("Nudge"), scenario.running());
    assertEquals(2, scenario.iterations("Retry"));
    
    assertEquals(List.of("ACTIVITY_COMPLETED Nudge", "ACTIVITY_STARTED Retry",
        "EVENT_OCCURRED Nudged"), scenario.complete("Nudge"));
    assertEquals(0, scenario.iterations("Retry"));
    assertEquals(List.of("ACTIVITY_REPEATED Retry"), scenario.complete("Retry"));
    assertEquals(1, scenario.iterations("Retry"));
    assertEquals(List.of(), scenario.findings);
  }
  
  /** If the completion condition holds, the number of instances is not evaluated anymore. */
  @Test
  public void testTheCompletionConditionComesBeforeTheNumberOfInstances() {
    final ASTWFProcess process = load(MODELS + "MultiInstanceConditions");
    
    // two instances; then the number cannot be evaluated anymore, a division by zero
    final Scenario settled = new Scenario(process).set("settled", false).set("share", 5);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Poll"), settled.start());
    settled.set("share", 0).set("settled", true);
    assertEquals(List.of("ACTIVITY_COMPLETED Poll", "EVENT_OCCURRED Done"), settled.complete(
        "Poll"));
    assertEquals(List.of(), settled.findings);
    
    // the completion condition does not hold, so the number is needed: the error is logged
    final Scenario open = new Scenario(process).set("settled", false).set("share", 5);
    open.start();
    open.set("share", 0);
    assertEquals(List.of("ACTIVITY_COMPLETED Poll", "EVENT_OCCURRED Done"), open.complete("Poll"));
    assertEquals(1, open.findings.size());
    assertTrue(open.findings.get(0).contains("0xWFM9201 Evaluation of an expression failed"),
        open.findings.toString());
    
    // the number cannot be evaluated when the task is to start: it is skipped after the error
    final Scenario skipped = new Scenario(process).set("settled", false).set("share", 0);
    assertEquals(List.of("EVENT_OCCURRED Start"), skipped.start());
    assertTrue(skipped.findings.get(0).contains("0xWFM9201"), skipped.findings.toString());
    assertEquals(List.of("FromPollToDone"), skipped.tokens());
  }
  
  /**
   * A number of instances that is no integer: the CoCos reject the model, the interpreter reports
   * the value when it evaluates it and skips the task. The process has no start event, so the
   * second task is looked at although the first one failed.
   */
  @Test
  public void testANumberOfInstancesThatIsNoInteger() {
    final ASTWFProcess process = loadModel(MODELS + "IllTypedCardinality").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    Log.getFindings().clear();
    final Scenario scenario = new Scenario(process).set("flag", true).set("ratio", 1.5);
    
    assertEquals(List.of("ACTIVITY_STARTED After"), scenario.start());
    assertEquals(2, scenario.findings.size(), scenario.findings.toString());
    assertTrue(scenario.findings.get(0).contains("0xWFM9209 Expected an integer value but got"
        + " 'Boolean'."), scenario.findings.toString());
    assertTrue(scenario.findings.get(1).contains("0xWFM9209 Expected an integer value but got"
        + " 'Double'."), scenario.findings.toString());
    // both tasks have been skipped and passed their token on
    assertEquals(List.of("FromSecondToAfter"), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "ACTIVITY_STARTED After"), scenario.complete(
        "After"));
    assertEquals(List.of("ACTIVITY_COMPLETED After"), scenario.complete("After"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** Call activities are completed by the environment, also with a loop marker. */
  @Test
  public void testCallActivities() {
    final Scenario scenario = new Scenario(load(MODELS + "CallActivity"));
    final List<String> limitations = scenario.interpreter.getLimitations();
    assertEquals(3, limitations.size(), limitations.toString());
    assertTrue(limitations.stream().allMatch(limitation -> limitation.startsWith(
        "0xWFM9220 Call activity")), limitations.toString());
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Delegate"), scenario.start());
    assertEquals(List.of("Delegate"), scenario.enabled());
    assertEquals(List.of("ACTIVITY_COMPLETED Delegate", "ACTIVITY_STARTED Charge"), scenario
        .complete("Delegate"));
    assertEquals(List.of("Charge", "Failed", "Slow"), scenario.enabled());
    assertEquals(List.of("EVENT_OCCURRED Slow", "ACTIVITY_STARTED Nudge"), scenario.occur("Slow"));
    // 'Charge' and 'Notify' have two instances each
    assertEquals(List.of("ACTIVITY_REPEATED Charge"), scenario.complete("Charge"));
    assertEquals(List.of("ACTIVITY_COMPLETED Charge", "ACTIVITY_STARTED Notify"), scenario.complete(
        "Charge"));
    assertEquals(List.of("ACTIVITY_REPEATED Notify"), scenario.complete("Notify"));
    assertEquals(List.of("ACTIVITY_COMPLETED Notify", "EVENT_OCCURRED Done"), scenario.complete(
        "Notify"));
    assertEquals(List.of(), scenario.findings);
    
    // the interrupting boundary event cancels the call activity with its completed instance
    final Scenario failed = new Scenario(scenario.interpreter.getProcess());
    failed.start();
    failed.complete("Delegate");
    assertEquals(List.of("ACTIVITY_REPEATED Charge"), failed.complete("Charge"));
    assertEquals(1, failed.iterations("Charge"));
    assertEquals(List.of("ACTIVITY_CANCELLED Charge", "EVENT_OCCURRED Failed",
        "ACTIVITY_STARTED Apologize"), failed.occur("Failed"));
    assertEquals(0, failed.iterations("Charge"));
    assertEquals(List.of(), failed.findings);
  }
  
  /* ======================================================================
   * Cancellation, terminate and errors
   * ====================================================================== */
  
  /** What is inside an interrupted sub-process is cancelled in the order it started. */
  @Test
  public void testABoundaryEventCancelsWhatIsInsideASubProcess() {
    final ASTWFProcess process = load(MODELS + "CancelOrder");
    final Scenario scenario = new Scenario(process);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Work",
        "EVENT_OCCURRED Work.Begin", "ACTIVITY_STARTED Work.Earlier", "EVENT_ARMED Work.FastTimer",
        "EVENT_ARMED Work.Gate"), scenario.start());
    assertEquals(List.of("EVENT_OCCURRED Work.Gate", "ACTIVITY_STARTED Work.Later",
        "EVENT_ARMED Work.SlowTimer"), scenario.occur("Work.Gate"));
    // 'Later' and 'SlowTimer' are declared before 'Earlier' and 'FastTimer'
    assertEquals(List.of("Work", "Work.Earlier", "Work.Later"), scenario.running());
    assertEquals(List.of("Work.FastTimer", "Work.SlowTimer"), scenario.waiting());
    
    // first the activities, then the events, each in the order they started; the owner is last
    assertEquals(List.of("ACTIVITY_CANCELLED Work.Earlier", "ACTIVITY_CANCELLED Work.Later",
        "EVENT_DISARMED Work.FastTimer", "EVENT_DISARMED Work.SlowTimer", "ACTIVITY_CANCELLED Work",
        "EVENT_OCCURRED Work.Abort", "ACTIVITY_STARTED CleanUp"), scenario.occur("Work.Abort"));
    assertEquals(List.of("CleanUp"), scenario.running());
    assertEquals(List.of(), scenario.waiting());
    
    // a token inside is removed without a trace; what runs beside the sub-process goes on
    final Scenario withToken = new Scenario(process);
    withToken.start();
    withToken.occur("Work.Gate");
    assertEquals(List.of("ACTIVITY_COMPLETED Work.Earlier"), withToken.complete("Work.Earlier"));
    assertEquals(List.of("FromEarlierToSync"), withToken.tokens());
    assertEquals(List.of("EVENT_OCCURRED Work.Nudge", "ACTIVITY_STARTED Remind"), withToken.occur(
        "Work.Nudge"));
    assertEquals(List.of("ACTIVITY_CANCELLED Work.Later", "EVENT_DISARMED Work.FastTimer",
        "EVENT_DISARMED Work.SlowTimer", "ACTIVITY_CANCELLED Work", "EVENT_OCCURRED Work.Abort",
        "ACTIVITY_STARTED CleanUp"), withToken.occur("Work.Abort"));
    assertEquals(List.of(), withToken.tokens());
    assertEquals(List.of("Remind", "CleanUp"), withToken.running());
    assertEquals(List.of(), withToken.findings);
    
    // the boundary events of a sub-process that is not running anymore cannot be triggered
    assertEquals(List.of(), withToken.occur("Work.Nudge"));
    assertEquals(List.of("ERROR 0xWFM9207 Boundary event 'Nudge' cannot be triggered, 'Work' is"
        + " not running."), withToken.findings);
  }
  
  /** A terminate end event on the level of the process ends the instance. */
  @Test
  public void testATerminateEventEndsTheInstance() {
    final Scenario scenario = new Scenario(load(MODELS + "TerminateEvent"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Earlier", "EVENT_ARMED Pause",
        "EVENT_OCCURRED Detour", "ACTIVITY_STARTED Later", "ACTIVITY_STARTED Short"), scenario
            .start());
    
    // one of the three instances of 'Earlier' is done
    assertEquals(List.of("ACTIVITY_REPEATED Earlier"), scenario.complete("Earlier"));
    assertEquals(1, scenario.iterations("Earlier"));
    
    // the activities are recorded in the order they started, then the waiting events
    assertEquals(List.of("ACTIVITY_COMPLETED Short", "EVENT_OCCURRED Stop",
        "ACTIVITY_CANCELLED Earlier", "ACTIVITY_CANCELLED Later", "EVENT_DISARMED Pause"), scenario
            .complete("Short"));
    assertTrue(scenario.interpreter.isTerminated(scenario.instance));
    assertFalse(scenario.interpreter.isFailed(scenario.instance));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.running());
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of(), scenario.enabled());
    // what happened stays
    assertEquals(List.of("Start", "Detour", "Stop"), scenario.thrown());
    // the completed instances do not
    assertEquals(0, scenario.iterations("Earlier"));
    
    assertEquals(List.of(), scenario.complete("Earlier"));
    assertEquals(List.of("ERROR 0xWFM9206 The process instance has been terminated, 'Earlier'"
        + " cannot be signalled anymore."), scenario.findings);
  }
  
  /** A terminate end event inside a sub-process ends only that sub-process. */
  @Test
  public void testATerminateEventEndsItsSubProcess() {
    final Scenario scenario = new Scenario(load(MODELS + "TerminateInSubProcess"));
    scenario.start();
    assertEquals(List.of("Beside", "Search", "Search.Earlier", "Search.Later", "Search.Find",
        "Search.Deep", "Search.Deep.Dig"), scenario.running());
    assertEquals(List.of("Search.Patience"), scenario.waiting());
    // one of the three instances of 'Dig' is done
    assertEquals(List.of("ACTIVITY_REPEATED Search.Deep.Dig"), scenario.complete(
        "Search.Deep.Dig"));
    assertEquals(1, scenario.iterations("Search.Deep.Dig"));
    
    // everything inside is cancelled, also 'Deep' with what is inside it, in the order it started;
    // then the sub-process completes regularly
    assertEquals(List.of("ACTIVITY_COMPLETED Search.Find", "EVENT_OCCURRED Search.Found",
        "ACTIVITY_CANCELLED Search.Earlier", "ACTIVITY_CANCELLED Search.Later",
        "ACTIVITY_CANCELLED Search.Deep", "ACTIVITY_CANCELLED Search.Deep.Dig",
        "EVENT_DISARMED Search.Patience", "ACTIVITY_COMPLETED Search", "ACTIVITY_STARTED Report"),
        scenario.complete("Search.Find"));
    assertFalse(scenario.interpreter.isTerminated(scenario.instance));
    assertEquals(List.of("Beside", "Report"), scenario.running());
    assertEquals(0, scenario.iterations("Search.Deep.Dig"));
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.findings);
    
    scenario.completeAllRunning();
    assertTrue(scenario.isFinished());
  }
  
  /** An error is caught by the boundary event of the sub-process it is thrown in. */
  @Test
  public void testAnErrorIsCaughtAtTheSubProcess() {
    final ASTWFProcess process = loadExample("Validation");
    final Scenario scenario = new Scenario(process).set("valid", false);
    scenario.start();
    
    assertEquals(List.of("ACTIVITY_COMPLETED Validate.CheckData", "EVENT_OCCURRED Validate.Invalid",
        "ACTIVITY_CANCELLED Validate", "EVENT_OCCURRED Validate.OnInvalid", "ACTIVITY_STARTED Fix"),
        scenario.complete("Validate.CheckData"));
    assertEquals(List.of("Fix"), scenario.running());
    assertEquals(List.of("Submitted", "Validate.Begin", "Validate.Invalid", "Validate.OnInvalid"),
        scenario.thrown());
    assertFalse(scenario.interpreter.isFailed(scenario.instance));
    assertEquals(List.of(), scenario.findings);
    
    // the environment triggers the handler: the task inside is cancelled before the sub-process
    final Scenario triggered = new Scenario(process);
    triggered.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Validate.CheckData", "ACTIVITY_CANCELLED Validate",
        "EVENT_OCCURRED Validate.OnInvalid", "ACTIVITY_STARTED Fix"), triggered.occur(
            "Validate.OnInvalid"));
    assertEquals(List.of(), triggered.findings);
  }
  
  /** An error passes the levels without a handler for it and interrupts each of them. */
  @Test
  public void testAnErrorPassesThroughTheLevels() {
    final Scenario scenario = new Scenario(load(MODELS + "ErrorTwoLevels")).set("valid", false);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Outer",
        "EVENT_OCCURRED Outer.OuterBegin", "ACTIVITY_STARTED Outer.Watch",
        "EVENT_ARMED Outer.Pause", "ACTIVITY_STARTED Outer.Inner",
        "EVENT_OCCURRED Outer.Inner.InnerBegin", "ACTIVITY_STARTED Outer.Inner.Record",
        "ACTIVITY_STARTED Outer.Inner.Check"), scenario.start());
    
    // the inner level has no handler for this error, the outer one has
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Inner.Check",
        "EVENT_OCCURRED Outer.Inner.Invalid", "ACTIVITY_CANCELLED Outer.Inner.Record",
        "ACTIVITY_CANCELLED Outer.Inner", "ACTIVITY_CANCELLED Outer.Watch",
        "EVENT_DISARMED Outer.Pause", "ACTIVITY_CANCELLED Outer", "EVENT_OCCURRED Outer.OnInvalid",
        "ACTIVITY_STARTED Fix"), scenario.complete("Outer.Inner.Check"));
    assertEquals(List.of("Fix"), scenario.running());
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.tokens());
    assertFalse(scenario.interpreter.isFailed(scenario.instance));
    assertEquals(List.of(), scenario.findings);
  }
  
  /** An error that nobody catches ends the instance abnormally. */
  @Test
  public void testAnErrorThatIsNotCaughtFailsTheInstance() {
    final Scenario scenario = new Scenario(load(MODELS + "ErrorNotCaught")).set("valid", false);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Beside", "EVENT_ARMED Pause",
        "ACTIVITY_STARTED Outer", "EVENT_OCCURRED Outer.OuterBegin", "ACTIVITY_STARTED Outer.Inner",
        "EVENT_OCCURRED Outer.Inner.InnerBegin", "ACTIVITY_STARTED Outer.Inner.Check"), scenario
            .start());
    
    // one of the two instances of 'Beside' is done
    assertEquals(List.of("ACTIVITY_REPEATED Beside"), scenario.complete("Beside"));
    assertEquals(1, scenario.iterations("Beside"));
    
    // both levels are interrupted, then everything that is left in the instance
    assertEquals(List.of("ACTIVITY_COMPLETED Outer.Inner.Check",
        "EVENT_OCCURRED Outer.Inner.Invalid", "ACTIVITY_CANCELLED Outer.Inner",
        "ACTIVITY_CANCELLED Outer", "ACTIVITY_CANCELLED Beside", "EVENT_DISARMED Pause"), scenario
            .complete("Outer.Inner.Check"));
    assertEquals(Optional.of("The error 'invalidInput' thrown by the end event"
        + " 'Outer.Inner.Invalid' has not been caught."), scenario.interpreter.getFailure(
            scenario.instance));
    assertTrue(scenario.interpreter.isFailed(scenario.instance));
    assertFalse(scenario.interpreter.isTerminated(scenario.instance));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.running());
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.enabled());
    assertEquals(List.of("Start", "Outer.OuterBegin", "Outer.Inner.InnerBegin",
        "Outer.Inner.Invalid"), scenario.thrown());
    assertEquals(0, scenario.iterations("Beside"));
    assertEquals(List.of(), scenario.findings);
    
    assertEquals(List.of(), scenario.occur("Pause"));
    assertEquals(List.of("ERROR 0xWFM9206 The process instance has been terminated, 'Pause' cannot"
        + " be signalled anymore."), scenario.findings);
    
    // an error end event on the level of the process
    final Scenario top = new Scenario(load(MODELS + "ErrorEndEvent")).set("valid", false);
    top.start();
    assertEquals(List.of("ACTIVITY_COMPLETED Check", "EVENT_OCCURRED Invalid"), top.complete(
        "Check"));
    assertEquals(Optional.of("The error 'invalidInput' thrown by the end event 'Invalid' has not"
        + " been caught."), top.interpreter.getFailure(top.instance));
  }
  
  /**
   * End events without incoming flow in a process without start events. Starting the instance
   * executes every node without incoming flow, also behind an event that ended the instance.
   */
  @Test
  public void testStartingGoesOnAfterTheInstanceHasEnded() {
    final ASTWFProcess process = loadModel(MODELS + "LooseEndEvents").getWFProcess();
    // the CoCos reject these events; the interpreter executes them
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().map(Finding::getMsg).allMatch(message -> message.matches(
        "0xWFM20\\d\\d .*")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Scenario scenario = new Scenario(process);
    
    assertEquals(List.of("ACTIVITY_STARTED Before", "EVENT_OCCURRED Stop",
        "ACTIVITY_CANCELLED Before", "ACTIVITY_STARTED Between", "EVENT_OCCURRED Break",
        "ACTIVITY_CANCELLED Between", "ACTIVITY_STARTED After"), scenario.start());
    assertTrue(scenario.interpreter.isTerminated(scenario.instance));
    assertEquals(Optional.of("The error 'oops' thrown by the end event 'Break' has not been"
        + " caught."), scenario.interpreter.getFailure(scenario.instance));
    // the instance has ended, but the task that started last is still there
    assertTrue(scenario.isFinished());
    assertEquals(List.of("After"), scenario.running());
    assertEquals(List.of("After"), scenario.enabled());
    assertEquals(List.of(), scenario.findings);
    
    // completing all running activities takes no step in an instance that has ended
    assertEquals(7, scenario.completeAllRunning().size());
    assertEquals(List.of("After"), scenario.running());
    assertEquals(List.of(), scenario.findings);
    
    assertEquals(List.of(), scenario.complete("After"));
    assertTrue(scenario.findings.get(0).contains("0xWFM9206"), scenario.findings.toString());
    assertEquals(List.of("After"), scenario.running());
  }
  
}
