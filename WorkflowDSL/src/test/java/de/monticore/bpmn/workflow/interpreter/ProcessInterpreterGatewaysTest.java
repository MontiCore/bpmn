/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.se_rwth.commons.logging.Log;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Tests how the {@link ProcessInterpreter} executes inclusive, complex and event based gateways
 * and the events of every kind. Every test plays a fixed sequence of signals on an instance, cf.
 * {@link Scenario}, and states after every step what has to have happened.
 */
public class ProcessInterpreterGatewaysTest extends AbstractScenarioTest {
  
  protected static final String LIVELOCK = "ERROR 0xWFM9203 The process '%s' did not stabilize"
      + " within 10000 steps. Is the model sound?";
  
  /* ======================================================================
   * Inclusive gateways
   * ====================================================================== */
  
  /** An inclusive split takes every flow whose condition holds, the merge waits for them. */
  @Test
  public void testInclusiveSplitAndMerge() {
    final ASTWFProcess process = loadExample("Shipment");
    final Scenario scenario = new Scenario(process).set("express", true).set("fragile", true);
    
    assertEquals(List.of("EVENT_OCCURRED Ordered", "ACTIVITY_STARTED Pack",
        "ACTIVITY_STARTED Invoice"), scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED Invoice"), scenario.complete("Invoice"));
    // both conditions hold, so the default flow is not taken
    assertEquals(List.of("ACTIVITY_COMPLETED Pack", "ACTIVITY_STARTED BookCourier",
        "ACTIVITY_STARTED AddPadding"), scenario.complete("Pack"));
    
    // the merge waits for the other branch that was taken
    assertEquals(List.of("ACTIVITY_COMPLETED AddPadding"), scenario.complete("AddPadding"));
    assertEquals(List.of("FromAddPaddingToExtrasDone"), scenario.tokens());
    assertEquals(List.of("BookCourier"), scenario.running());
    // it does not wait for the branches that were not taken
    assertEquals(List.of("ACTIVITY_COMPLETED BookCourier", "ACTIVITY_STARTED HandOver"), scenario
        .complete("BookCourier"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED HandOver", "EVENT_OCCURRED Shipped"), scenario
        .complete("HandOver"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // no condition holds: the default flow is taken, and the merge passes its token on at once
    final Scenario standard = new Scenario(process).set("express", false).set("fragile", false);
    standard.start();
    standard.complete("Invoice");
    assertEquals(List.of("ACTIVITY_COMPLETED Pack", "ACTIVITY_STARTED StandardHandling"), standard
        .complete("Pack"));
    assertEquals(List.of("ACTIVITY_COMPLETED StandardHandling", "ACTIVITY_STARTED HandOver"),
        standard.complete("StandardHandling"));
    assertEquals(List.of(), standard.findings);
    
    // a condition that cannot be evaluated counts as false; the flow before it has been taken
    final Scenario incomplete = new Scenario(process).set("express", true);
    incomplete.start();
    incomplete.complete("Invoice");
    assertEquals(List.of("ACTIVITY_COMPLETED Pack"), incomplete.complete("Pack"));
    assertEquals(1, incomplete.findings.size());
    assertTrue(incomplete.findings.get(0).contains("0xWFM9214 An expression reads the data"
        + " object(s) [fragile], which have no value."), incomplete.findings.toString());
    assertEquals(List.of("FromExtrasToBookCourier"), incomplete.tokens());
  }
  
  /** An inclusive split without a default flow loses its token if no condition holds. */
  @Test
  public void testInclusiveSplitWithoutDefaultFlow() {
    final ASTWFProcess process = load(MODELS + "InclusiveNoDefault");
    final Scenario scenario = new Scenario(process).set("a", false).set("b", false);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Before"), scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED Before"), scenario.complete("Before"));
    assertEquals(List.of("ERROR 0xWFM9208 No outgoing flow of 'Options' is enabled and there is no"
        + " default flow. The token is lost."), scenario.findings);
    assertEquals(List.of(), scenario.tokens());
    assertTrue(scenario.isFinished());
    
    final Scenario one = new Scenario(process).set("a", false).set("b", true);
    one.start();
    assertEquals(List.of("ACTIVITY_COMPLETED Before", "ACTIVITY_STARTED TaskB"), one.complete(
        "Before"));
    assertEquals(List.of("ACTIVITY_COMPLETED TaskB", "ACTIVITY_STARTED After"), one.complete(
        "TaskB"));
    assertEquals(List.of(), one.findings);
  }
  
  /**
   * An inclusive merge in a loop waits for a token on its way, for a running activity and for
   * what is behind it, because through the loop a token there can reach its other branches.
   */
  @Test
  public void testAnInclusiveMergeInALoop() {
    final ASTWFProcess process = load(MODELS + "InclusiveLoop");
    final Scenario scenario = new Scenario(process).set("a", true).set("b", false).set("again",
        true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED TaskA"), scenario.start());
    assertEquals(List.of("EVENT_OCCURRED Skip", "ACTIVITY_STARTED Late"), scenario.occur("Skip"));
    assertEquals(List.of("EVENT_OCCURRED Skip"), scenario.occur("Skip"));
    assertEquals(List.of("FromSkipToLate"), scenario.tokens());
    
    // the merge waits for 'Late', which is running and has a second token in front of it
    assertEquals(List.of("ACTIVITY_COMPLETED TaskA"), scenario.complete("TaskA"));
    assertEquals(List.of("FromSkipToLate", "FromTaskAToJoin"), scenario.tokens());
    assertEquals(List.of("Late"), scenario.enabled());
    
    // 'Late' starts again; it cannot reach the branches of the merge that are still empty
    assertEquals(List.of("ACTIVITY_COMPLETED Late", "ACTIVITY_STARTED Late",
        "ACTIVITY_STARTED Review"), scenario.complete("Late"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("Late", "Review"), scenario.running());
    
    // now the merge waits for 'Review': through the loop its token can come back to 'TaskA'
    assertEquals(List.of("ACTIVITY_COMPLETED Late"), scenario.complete("Late"));
    assertEquals(List.of("FromLateToJoin"), scenario.tokens());
    assertEquals(List.of("Review"), scenario.running());
    
    // the token goes round the loop: within the step the merge waits for it on every flow on its
    // way to 'TaskA', where nothing is running and nothing is waiting, then for 'TaskA'
    assertEquals(List.of("ACTIVITY_COMPLETED Review", "ACTIVITY_STARTED TaskA"), scenario.complete(
        "Review"));
    assertEquals(List.of("FromLateToJoin"), scenario.tokens());
    assertEquals(List.of("EVENT_OCCURRED Skip", "ACTIVITY_STARTED Late"), scenario.occur("Skip"));
    assertEquals(List.of("ACTIVITY_COMPLETED TaskA", "ACTIVITY_STARTED Review"), scenario.complete(
        "TaskA"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Late"), scenario.complete("Late"));
    assertEquals(List.of("FromLateToJoin"), scenario.tokens());
    
    // the loop is left: once the token is at the end event, nothing can arrive anymore
    scenario.set("again", false);
    assertEquals(List.of("ACTIVITY_COMPLETED Review", "ACTIVITY_STARTED Review",
        "EVENT_OCCURRED Done"), scenario.complete("Review"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Review", "EVENT_OCCURRED Done"), scenario.complete(
        "Review"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of("Start", "Skip", "Skip", "Skip", "Done", "Done"), scenario.thrown());
    assertEquals(List.of(), scenario.findings);
  }
  
  /**
   * An inclusive merge does not wait for a token that can also get onto an incoming flow on which
   * one has arrived already (table 13.3 of BPMN, second part): the token would then start the merge
   * once more anyway.
   */
  @Test
  public void testAnInclusiveMergeWithABranchThatIsShared() {
    final ASTWFProcess process = load(MODELS + "InclusiveSharedBranch");
    final Scenario own = new Scenario(process).set("share", false);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED First",
        "ACTIVITY_STARTED Second"), own.start());
    assertEquals(List.of("ACTIVITY_COMPLETED First", "ACTIVITY_STARTED After"), own.complete(
        "First"));
    // the token of 'Second' arrives on the other flow and the merge fires again
    assertEquals(List.of("ACTIVITY_COMPLETED Second", "EVENT_OCCURRED Own"), own.complete(
        "Second"));
    assertEquals(List.of("FromJoinToAfter"), own.tokens());
    own.complete("After");
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), own.complete("After"));
    assertTrue(own.isFinished());
    assertEquals(List.of(), own.findings);
    
    // the other way round: 'First' can only get onto the flow that is still empty
    final Scenario waiting = new Scenario(process).set("share", false);
    waiting.start();
    assertEquals(List.of("ACTIVITY_COMPLETED Second", "EVENT_OCCURRED Own"), waiting.complete(
        "Second"));
    assertEquals(List.of("FromOwnToJoin"), waiting.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED First", "ACTIVITY_STARTED After"), waiting.complete(
        "First"));
    assertEquals(List.of(), waiting.tokens());
    assertEquals(List.of("After"), waiting.running());
    assertEquals(List.of(), waiting.findings);
  }
  
  /**
   * An inclusive merge behind a task and its reminder waits for both, whoever comes first. The
   * task can get to the branch of the reminder via its boundary event only, which is no sequence
   * flow; that does not make the merge fire without the task.
   */
  @Test
  public void testAnInclusiveMergeOfATaskAndItsReminder() {
    final ASTWFProcess process = load(MODELS + "InclusiveReminder");
    final Scenario reminded = new Scenario(process);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Work"), reminded.start());
    assertEquals(List.of("EVENT_OCCURRED Reminder", "ACTIVITY_STARTED Remind"), reminded.occur(
        "Reminder"));
    assertEquals(List.of("ACTIVITY_COMPLETED Remind"), reminded.complete("Remind"));
    assertEquals(List.of("FromRemindToJoin"), reminded.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "ACTIVITY_STARTED After"), reminded.complete(
        "Work"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), reminded.complete(
        "After"));
    assertTrue(reminded.isFinished());
    assertEquals(List.of(), reminded.findings);
    
    final Scenario worked = new Scenario(process);
    worked.start();
    worked.occur("Reminder");
    assertEquals(List.of("ACTIVITY_COMPLETED Work"), worked.complete("Work"));
    assertEquals(List.of("FromWorkToJoin"), worked.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Remind", "ACTIVITY_STARTED After"), worked.complete(
        "Remind"));
    assertEquals(List.of(), worked.tokens());
    assertEquals(List.of(), worked.findings);
    
    // without a reminder there is nothing to wait for
    final Scenario quick = new Scenario(process);
    quick.start();
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "ACTIVITY_STARTED After"), quick.complete(
        "Work"));
    assertEquals(List.of(), quick.findings);
  }
  
  /**
   * An inclusive merge does not wait for a race that can still lead to the flow with the token. It
   * waits for the winner if that one goes on and can only get onto the empty flow.
   */
  @Test
  public void testAnInclusiveMergeBehindARace() {
    final ASTWFProcess process = load(MODELS + "InclusiveRace");
    final List<String> begin = List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED First",
        "ACTIVITY_STARTED TakeCalls", "EVENT_ARMED TooLate");
    
    final Scenario open = new Scenario(process);
    assertEquals(begin, open.start());
    assertEquals(List.of("ACTIVITY_COMPLETED First", "ACTIVITY_STARTED After"), open.complete(
        "First"));
    // the timer sends the token of the race after the first one
    assertEquals(List.of("ACTIVITY_CANCELLED TakeCalls", "EVENT_OCCURRED TooLate"), open.occur(
        "TooLate"));
    assertEquals(List.of("FromJoinToAfter"), open.tokens());
    assertEquals(List.of(), open.findings);
    
    final Scenario decided = new Scenario(process);
    assertEquals(begin, decided.start());
    decided.complete("TakeCalls");
    assertEquals(List.of("First", "TakeCalls"), decided.running());
    assertEquals(List.of("ACTIVITY_COMPLETED First"), decided.complete("First"));
    assertEquals(List.of("FromSharedToJoin"), decided.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED TakeCalls", "ACTIVITY_STARTED After"), decided
        .complete("TakeCalls"));
    assertEquals(List.of(), decided.tokens());
    assertEquals(List.of(), decided.findings);
  }
  
  /** An inclusive merge waits for a race that begins in the step in which its own token arrives. */
  @Test
  public void testAnInclusiveMergeAndARaceThatBegins() {
    final ASTWFProcess process = load(MODELS + "InclusiveAnswer");
    final List<String> begin = List.of("EVENT_OCCURRED Start", "EVENT_ARMED Answer",
        "EVENT_ARMED TooLate");
    
    final Scenario answered = new Scenario(process);
    assertEquals(begin, answered.start());
    assertEquals(List.of("FromAskToJoin"), answered.tokens());
    assertEquals(List.of("EVENT_DISARMED TooLate", "EVENT_OCCURRED Answer",
        "ACTIVITY_STARTED After"), answered.occur("Answer"));
    assertEquals(List.of(), answered.tokens());
    assertEquals(List.of(), answered.findings);
    
    // the timer leads elsewhere, so nothing can arrive at the merge anymore
    final Scenario late = new Scenario(process);
    assertEquals(begin, late.start());
    assertEquals(List.of("EVENT_DISARMED Answer", "EVENT_OCCURRED TooLate",
        "ACTIVITY_STARTED After", "EVENT_OCCURRED Dropped"), late.occur("TooLate"));
    assertEquals(List.of(), late.tokens());
    assertEquals(List.of(), late.findings);
  }
  
  /** Conditions at a parallel split and at a merge are not evaluated. */
  @Test
  public void testConditionsThatAreNotEvaluated() {
    // the data objects of the conditions have no value
    final Scenario scenario = new Scenario(load(MODELS + "ConditionsIgnored"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED A", "ACTIVITY_STARTED B"),
        scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED A"), scenario.complete("A"));
    assertEquals(List.of("ACTIVITY_COMPLETED B", "ACTIVITY_STARTED After"), scenario.complete("B"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** An inclusive merge waits for an event that waits on the way to it. */
  @Test
  public void testAnInclusiveMergeWaitsForAWaitingEvent() {
    final Scenario scenario = new Scenario(load(MODELS + "InclusiveLoop")).set("a", true).set("b",
        true).set("again", false);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED TaskA", "EVENT_ARMED Wait"),
        scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED TaskA"), scenario.complete("TaskA"));
    assertEquals(List.of("Wait"), scenario.enabled());
    assertEquals(List.of("EVENT_OCCURRED Wait", "ACTIVITY_STARTED TaskB"), scenario.occur("Wait"));
    assertEquals(List.of("FromTaskAToJoin"), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED TaskB", "ACTIVITY_STARTED Review"), scenario.complete(
        "TaskB"));
    assertEquals(List.of("ACTIVITY_COMPLETED Review", "EVENT_OCCURRED Done"), scenario.complete(
        "Review"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /**
   * An inclusive merge waits for a running activity that can reach it through a boundary event
   * only, also for a sub-process. It stops waiting when the activity has been completed.
   */
  @Test
  public void testAnInclusiveMergeWaitsBehindABoundaryEvent() {
    final ASTWFProcess process = load(MODELS + "InclusiveBoundary");
    final Scenario scenario = new Scenario(process);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Quick", "ACTIVITY_STARTED Watch",
        "ACTIVITY_STARTED Guard", "EVENT_OCCURRED Guard.In", "ACTIVITY_STARTED Guard.Patrol"),
        scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED Quick"), scenario.complete("Quick"));
    assertEquals(List.of("FromQuickToJoin"), scenario.tokens());
    
    // 'Watch' has ended without its boundary events; the merge still waits for 'Guard'
    assertEquals(List.of("ACTIVITY_COMPLETED Watch", "EVENT_OCCURRED Aside"), scenario.complete(
        "Watch"));
    assertEquals(List.of("FromQuickToJoin"), scenario.tokens());
    
    // the sub-process ends on its own, then nothing can arrive at the merge anymore
    assertEquals(List.of("ACTIVITY_COMPLETED Guard.Patrol", "EVENT_OCCURRED Guard.Out",
        "ACTIVITY_COMPLETED Guard", "ACTIVITY_STARTED After", "EVENT_OCCURRED Safe"), scenario
            .complete("Guard.Patrol"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // the boundary events occur: the merge collects the tokens of all three branches
    final Scenario interrupted = new Scenario(process);
    interrupted.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Watch", "EVENT_OCCURRED Alarm",
        "ACTIVITY_STARTED React"), interrupted.occur("Alarm"));
    assertEquals(List.of("ACTIVITY_CANCELLED Guard.Patrol", "ACTIVITY_CANCELLED Guard",
        "EVENT_OCCURRED Guard.Breach", "ACTIVITY_STARTED Repair"), interrupted.occur(
            "Guard.Breach"));
    assertEquals(List.of("ACTIVITY_COMPLETED Quick"), interrupted.complete("Quick"));
    assertEquals(List.of("ACTIVITY_COMPLETED React"), interrupted.complete("React"));
    assertEquals(List.of("FromQuickToJoin", "FromReactToJoin"), interrupted.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Repair", "ACTIVITY_STARTED After"), interrupted
        .complete("Repair"));
    assertEquals(List.of(), interrupted.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), interrupted.complete(
        "After"));
    assertEquals(List.of(), interrupted.findings);
  }
  
  /**
   * What an inclusive merge waits for in states that an instance does not reach on its own: an
   * activity inside a sub-process cannot leave it, so it does not count; a boundary event that
   * is waiting counts like any waiting event.
   */
  @Test
  public void testAnInclusiveMergeInARestoredInstance() {
    final ASTWFProcess process = load(MODELS + "InclusiveBoundary");
    
    // 'Patrol' is running although its sub-process is not: the merge fires for each token
    final Scenario inside = new Scenario(process).restoreRunning("Guard.Patrol", 0).restoreRunning(
        "Quick", 0).restoreToken("FromQuickToJoin");
    assertEquals(List.of("ACTIVITY_COMPLETED Quick", "ACTIVITY_STARTED After"), inside.complete(
        "Quick"));
    assertEquals(List.of("FromJoinToAfter"), inside.tokens());
    assertEquals(List.of("Guard.Patrol", "After"), inside.running());
    
    // the boundary event 'Alarm' is waiting: from there a token can reach the merge
    final Scenario waiting = new Scenario(process).restoreWaiting("Alarm").restoreRunning("Quick",
        0);
    assertEquals(List.of("ACTIVITY_COMPLETED Quick"), waiting.complete("Quick"));
    assertEquals(List.of("FromQuickToJoin"), waiting.tokens());
    assertEquals(List.of("Alarm"), waiting.waiting());
    assertEquals(List.of(), waiting.findings);
  }
  
  /**
   * An inclusive merge does not wait for a branch that never leads to it, also if that branch
   * splits and joins again.
   */
  @Test
  public void testAnInclusiveMergeNextToAnotherBranch() {
    final ASTWFProcess process = load(MODELS + "InclusiveDiamond");
    final Scenario scenario = new Scenario(process).set("a", false).set("b", true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED TaskB", "ACTIVITY_STARTED Sort"),
        scenario.start());
    // 'Sort' is running, but no way leads from it to the merge
    assertEquals(List.of("ACTIVITY_COMPLETED TaskB", "ACTIVITY_STARTED After"), scenario.complete(
        "TaskB"));
    assertEquals(List.of("ACTIVITY_COMPLETED Sort", "ACTIVITY_STARTED Left",
        "ACTIVITY_STARTED Right"), scenario.complete("Sort"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertEquals(List.of("ACTIVITY_COMPLETED Left"), scenario.complete("Left"));
    assertEquals(List.of("ACTIVITY_COMPLETED Right", "EVENT_OCCURRED Sorted"), scenario.complete(
        "Right"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // both branches of the merge are taken: it waits for 'TaskA', whatever the other branch does
    final Scenario both = new Scenario(process).set("a", true).set("b", true);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED TaskA", "ACTIVITY_STARTED TaskB",
        "ACTIVITY_STARTED Sort"), both.start());
    assertEquals(List.of("ACTIVITY_COMPLETED TaskB"), both.complete("TaskB"));
    assertEquals(List.of("ACTIVITY_COMPLETED Sort", "ACTIVITY_STARTED Left",
        "ACTIVITY_STARTED Right"), both.complete("Sort"));
    assertEquals(List.of("FromTaskBToJoin"), both.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED TaskA", "ACTIVITY_STARTED After"), both.complete(
        "TaskA"));
    assertEquals(List.of(), both.findings);
    
    // no branch of the merge is taken: the default flow leads past it
    final Scenario none = new Scenario(process).set("a", false).set("b", false);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED After", "ACTIVITY_STARTED Sort"),
        none.start());
    assertEquals(List.of(), none.findings);
  }
  
  /** Inclusive and complex gateways that are written into the flows. */
  @Test
  public void testInlineInclusiveAndComplexGateways() {
    final ASTWFProcess process = load(MODELS + "InlineSpecialGateways");
    final Scenario scenario = new Scenario(process).set("a", true).set("b", true).set("both", true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED A", "ACTIVITY_STARTED B"),
        scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED A"), scenario.complete("A"));
    assertEquals(List.of("ACTIVITY_COMPLETED B", "ACTIVITY_STARTED Between"), scenario.complete(
        "B"));
    assertEquals(List.of("ACTIVITY_COMPLETED Between", "ACTIVITY_STARTED D", "ACTIVITY_STARTED E"),
        scenario.complete("Between"));
    assertEquals(List.of("ACTIVITY_COMPLETED D"), scenario.complete("D"));
    assertEquals(List.of("ACTIVITY_COMPLETED E", "EVENT_OCCURRED Done"), scenario.complete("E"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // the inline complex merge waits for all its branches, also for the one that was not taken
    final Scenario stuck = new Scenario(process).set("a", false).set("b", false).set("both", false);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED C"), stuck.start());
    assertEquals(List.of("ACTIVITY_COMPLETED C", "ACTIVITY_STARTED Between"), stuck.complete("C"));
    assertEquals(List.of("ACTIVITY_COMPLETED Between", "ACTIVITY_STARTED D"), stuck.complete(
        "Between"));
    assertEquals(List.of("ACTIVITY_COMPLETED D"), stuck.complete("D"));
    assertEquals(1, stuck.tokens().size());
    assertTrue(stuck.interpreter.isDeadlocked(stuck.instance));
    assertEquals(List.of(), stuck.findings);
  }
  
  /** Inclusive gateways that pass a token in a circle until the interpreter gives up. */
  @Test
  public void testAGatewayLivelockEndsTheStep() {
    final Scenario scenario = new Scenario(load(MODELS + "InclusiveLivelock")).set("again", true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Prepare"), scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED Prepare"), scenario.complete("Prepare"));
    assertEquals(List.of(String.format(LIVELOCK, "InclusiveLivelock")), scenario.findings);
    // the token rests where the last of the 10001 rounds left it
    assertEquals(List.of("FromEnterToRepeat"), scenario.tokens());
    assertFalse(scenario.isFinished());
    assertTrue(scenario.interpreter.isDeadlocked(scenario.instance));
  }
  
  /* ======================================================================
   * Complex gateways
   * ====================================================================== */
  
  /** @return the process of the model ComplexGateway, whose merge waits for that many branches */
  protected ASTWFProcess complexGateway(final String activationCount) {
    final ASTWFProcess process = load(MODELS + "ComplexGateway");
    setActivationCount(process, "Collect", activationCount);
    return process;
  }
  
  /** A complex split takes every flow whose condition holds; its guard is not evaluated. */
  @Test
  public void testAComplexMergeWithoutNumberOfActivationsWaitsForAllBranches() {
    final ASTWFProcess process = load(MODELS + "ComplexGateway");
    // the data object of the guards has no value
    final Scenario scenario = new Scenario(process).set("cheap", true).set("quick", true);
    assertEquals(List.of("0xWFM9229", "0xWFM9229"), scenario.interpreter.getLimitations().stream()
        .map(limitation -> limitation.substring(0, 9)).toList());
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED One", "ACTIVITY_STARTED Two"),
        scenario.start());
    assertEquals(List.of("ACTIVITY_COMPLETED One"), scenario.complete("One"));
    assertEquals(List.of("ACTIVITY_COMPLETED Two"), scenario.complete("Two"));
    // the third branch never gets a token
    assertEquals(List.of("FromOneToCollect", "FromTwoToCollect"), scenario.tokens());
    assertTrue(scenario.interpreter.isDeadlocked(scenario.instance));
    assertEquals(List.of(), scenario.findings);
    
    // no condition holds: the default flow
    final Scenario other = new Scenario(process).set("cheap", false).set("quick", false);
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Other"), other.start());
    assertEquals(List.of(), other.findings);
  }
  
  /** A complex merge fires as soon as its number of branches have arrived. */
  @Test
  public void testAComplexMergeWaitsForItsNumberOfActivations() {
    final Scenario two = new Scenario(complexGateway("2")).set("cheap", true).set("quick", true);
    two.start();
    assertEquals(List.of("ACTIVITY_COMPLETED One"), two.complete("One"));
    assertEquals(List.of("ACTIVITY_COMPLETED Two", "ACTIVITY_STARTED After"), two.complete("Two"));
    assertEquals(List.of(), two.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), two.complete("After"));
    assertTrue(two.isFinished());
    assertEquals(List.of(), two.findings);
    
    // one branch is enough: the merge fires for each branch on its own
    setUp();
    final Scenario one = new Scenario(complexGateway("1")).set("cheap", true).set("quick", true);
    one.start();
    assertEquals(List.of("ACTIVITY_COMPLETED One", "ACTIVITY_STARTED After"), one.complete("One"));
    assertEquals(List.of("ACTIVITY_COMPLETED Two"), one.complete("Two"));
    assertEquals(List.of("FromCollectToAfter"), one.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "ACTIVITY_STARTED After",
        "EVENT_OCCURRED Done"), one.complete("After"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), one.complete("After"));
    assertTrue(one.isFinished());
    assertEquals(List.of(), one.findings);
  }
  
  /** A complex merge that needs no branch at all fires until the interpreter gives up. */
  @Test
  public void testAComplexMergeThatNeedsNoBranchNeverStabilizes() {
    final Scenario scenario = new Scenario(complexGateway("0")).set("cheap", true).set("quick",
        true);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED One", "ACTIVITY_STARTED Two"),
        scenario.start());
    assertEquals(List.of(String.format(LIVELOCK, "ComplexGateway")), scenario.findings);
    // three rounds went to the split and the two tasks, each of the others produced a token
    assertEquals(9998, scenario.tokens().size());
    assertEquals(Set.of("FromCollectToAfter"), Set.copyOf(scenario.tokens()));
    assertEquals(List.of("One", "Two"), scenario.running());
  }
  
  /* ======================================================================
   * Event based gateways
   * ====================================================================== */
  
  /** At an exclusive event based gateway the first event that occurs disarms the other one. */
  @Test
  public void testTheFirstEventWinsTheRace() {
    final ASTWFProcess process = loadExample("Offer");
    final Scenario scenario = new Scenario(process);
    
    assertEquals(List.of("EVENT_OCCURRED Sent", "EVENT_ARMED Paid", "EVENT_ARMED Expired"), scenario
        .start());
    assertEquals(List.of("Paid", "Expired"), scenario.enabled());
    assertEquals(List.of("EVENT_DISARMED Expired", "EVENT_OCCURRED Paid", "ACTIVITY_STARTED Ship"),
        scenario.occur("Paid"));
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.findings);
    
    // the event that lost cannot be triggered anymore
    assertEquals(List.of(), scenario.occur("Expired"));
    assertEquals(List.of("ERROR 0xWFM9205 Event 'Expired' is not enabled in state BPMNState["
        + "tokens=; running=Ship; waiting=]."), scenario.findings);
    assertEquals(List.of("ACTIVITY_COMPLETED Ship", "EVENT_OCCURRED Shipped"), scenario.complete(
        "Ship"));
    
    final Scenario expired = new Scenario(process);
    expired.start();
    assertEquals(List.of("EVENT_DISARMED Paid", "EVENT_OCCURRED Expired",
        "ACTIVITY_STARTED Cancel"), expired.occur("Expired"));
    assertEquals(List.of(), expired.findings);
  }
  
  /**
   * A receive task and two events behind an exclusive event based gateway. The task wins when
   * its first instance is completed; an event that wins cancels the task.
   */
  @Test
  public void testAReceiveTaskAndTwoEventsRace() {
    final ASTWFProcess process = load(MODELS + "EventBasedGateway");
    final Scenario scenario = new Scenario(process).withBehaviors().set("retry", true);
    
    final List<String> begin = List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED GetCall",
        "EVENT_ARMED Alarm", "EVENT_ARMED TooLate");
    assertEquals(begin, scenario.start());
    assertEquals(List.of("GetCall", "Alarm", "TooLate"), scenario.enabled());
    // gateways run their behavior, an event that is armed does not
    assertEquals(List.of("Start", "Entry", "Wait", "GetCall"), scenario.executed);
    
    // the timer wins: the task is cancelled, the other event is disarmed; the loop leads back
    assertEquals(List.of("ACTIVITY_CANCELLED GetCall", "EVENT_DISARMED Alarm",
        "EVENT_OCCURRED TooLate", "ACTIVITY_STARTED GetCall", "EVENT_ARMED Alarm",
        "EVENT_ARMED TooLate"), scenario.occur("TooLate"));
    assertEquals(List.of(), scenario.tokens());
    
    // the task wins with its first instance and repeats; the events are out
    assertEquals(List.of("EVENT_DISARMED Alarm", "EVENT_DISARMED TooLate",
        "ACTIVITY_REPEATED GetCall"), scenario.complete("GetCall"));
    assertEquals(1, scenario.iterations("GetCall"));
    assertEquals(List.of("GetCall"), scenario.enabled());
    assertEquals(List.of("ACTIVITY_COMPLETED GetCall", "ACTIVITY_STARTED Talk"), scenario.complete(
        "GetCall"));
    assertEquals(List.of("ACTIVITY_COMPLETED Talk", "EVENT_OCCURRED Done"), scenario.complete(
        "Talk"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // the timer wins and the loop is left
    final Scenario givenUp = new Scenario(process).set("retry", false);
    givenUp.start();
    assertEquals(List.of("ACTIVITY_CANCELLED GetCall", "EVENT_DISARMED Alarm",
        "EVENT_OCCURRED TooLate", "EVENT_OCCURRED GivenUp"), givenUp.occur("TooLate"));
    assertTrue(givenUp.isFinished());
    assertEquals(List.of(), givenUp.findings);
  }
  
  /**
   * Every token of the gateway is a race of its own: while a race is open, the tokens of the next
   * ones wait in front of the alternatives, and the winner takes away what belongs to its race
   * only. The task wins with its first instance and goes on with its second one while the others
   * race for the next token.
   */
  @Test
  public void testEveryTokenIsARaceOfItsOwn() {
    final Scenario scenario = new Scenario(load(MODELS + "EventBasedGateway"));
    scenario.start();
    // the gateway is reached twice more before the first race is decided
    scenario.restoreToken("FromStartToEntry").restoreToken("FromStartToEntry");
    assertEquals(List.of("EVENT_DISARMED Alarm", "EVENT_DISARMED TooLate",
        "ACTIVITY_REPEATED GetCall", "EVENT_ARMED Alarm", "EVENT_ARMED TooLate"), scenario.complete(
            "GetCall"));
    assertEquals(List.of("FromWaitToGetCall", "FromWaitToGetCall", "FromWaitToAlarm",
        "FromWaitToTooLate"), scenario.tokens());
    
    // the event wins the second race: the task goes on, its token for that race is gone
    assertEquals(List.of("EVENT_DISARMED TooLate", "EVENT_OCCURRED Alarm", "EVENT_ARMED Alarm",
        "EVENT_ARMED TooLate", "ACTIVITY_STARTED Flee"), scenario.occur("Alarm"));
    assertEquals(List.of("FromWaitToGetCall"), scenario.tokens());
    assertEquals(1, scenario.iterations("GetCall"));
    assertEquals(List.of("GetCall", "Flee"), scenario.running());
    
    // the second instance belongs to the first race and decides nothing
    assertEquals(List.of("ACTIVITY_COMPLETED GetCall", "ACTIVITY_STARTED GetCall",
        "ACTIVITY_STARTED Talk"), scenario.complete("GetCall"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("Alarm", "TooLate"), scenario.waiting());
    
    // the task wins the third race
    assertEquals(List.of("EVENT_DISARMED Alarm", "EVENT_DISARMED TooLate",
        "ACTIVITY_REPEATED GetCall"), scenario.complete("GetCall"));
    assertEquals(List.of("ACTIVITY_COMPLETED GetCall"), scenario.complete("GetCall"));
    scenario.complete("Talk");
    scenario.complete("Talk");
    scenario.complete("Flee");
    // three tokens arrived at the gateway, three branches went on
    assertEquals(3, scenario.thrown().stream().filter("Done"::equals).count());
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /**
   * A receive task without a single instance is not started; its branch goes on at once, so it wins
   * the race, whether the events have been armed before or not.
   */
  @Test
  public void testAReceiveTaskWithoutInstancesWinsTheRace() {
    final Scenario scenario = new Scenario(load(MODELS + "EventBasedNoInstance")).set("callers", 0);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Talk"), scenario.start().stream()
        .filter(entry -> !entry.endsWith("Alarm")).toList());
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of("ACTIVITY_COMPLETED Talk", "EVENT_OCCURRED Done"), scenario.complete(
        "Talk"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** An alternative to which two flows of the gateway lead takes part in the race once. */
  @Test
  public void testTwoFlowsToOneAlternative() {
    final ASTWFProcess process = load(MODELS + "EventBasedTwoFlows");
    final List<String> begin = List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED GetCall",
        "EVENT_ARMED Alarm");
    final Scenario called = new Scenario(process);
    assertEquals(begin, called.start());
    assertEquals(List.of(), called.tokens());
    assertEquals(List.of("EVENT_DISARMED Alarm", "ACTIVITY_COMPLETED GetCall",
        "ACTIVITY_STARTED Talk"), called.complete("GetCall"));
    assertEquals(List.of("ACTIVITY_COMPLETED Talk", "EVENT_OCCURRED Done"), called.complete(
        "Talk"));
    assertTrue(called.isFinished());
    assertEquals(List.of(), called.findings);
    
    final Scenario alarmed = new Scenario(process);
    assertEquals(begin, alarmed.start());
    assertEquals(List.of("ACTIVITY_CANCELLED GetCall", "EVENT_OCCURRED Alarm",
        "ACTIVITY_STARTED Flee"), alarmed.occur("Alarm"));
    assertEquals(List.of("ACTIVITY_COMPLETED Flee", "EVENT_OCCURRED Done"), alarmed.complete(
        "Flee"));
    assertTrue(alarmed.isFinished());
    assertEquals(List.of(), alarmed.findings);
  }
  
  /** Event based gateways without incoming flow start on their own in a level without start. */
  @Test
  public void testEventBasedGatewaysStartOnTheirOwn() {
    final ASTWFProcess process = load(MODELS + "EventBasedNoStart");
    final Scenario scenario = new Scenario(process).withBehaviors();
    
    assertEquals(List.of("ACTIVITY_STARTED Hear", "EVENT_ARMED Bored", "ACTIVITY_STARTED T1",
        "ACTIVITY_STARTED T2"), scenario.start());
    assertEquals(List.of("Race", "Both", "Hear", "T1", "T2"), scenario.executed);
    
    // behind the parallel gateway nobody loses
    assertEquals(List.of("ACTIVITY_COMPLETED T2"), scenario.complete("T2"));
    assertEquals(List.of("Hear", "T1"), scenario.running());
    // behind the exclusive gateway the task wins
    assertEquals(List.of("EVENT_DISARMED Bored", "ACTIVITY_COMPLETED Hear",
        "ACTIVITY_STARTED Answer"), scenario.complete("Hear"));
    assertEquals(List.of("ACTIVITY_COMPLETED T1", "ACTIVITY_STARTED After"), scenario.complete(
        "T1"));
    assertEquals(List.of(), scenario.findings);
    
    final Scenario bored = new Scenario(process);
    bored.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Hear", "EVENT_OCCURRED Bored",
        "ACTIVITY_STARTED Leave"), bored.occur("Bored"));
    assertEquals(List.of("T1", "T2", "Leave"), bored.running());
    assertEquals(List.of(), bored.findings);
  }
  
  /**
   * A task that follows two exclusive event based gateways takes part in both races. The CoCos
   * reject such a model; the interpreter executes it.
   */
  @Test
  public void testATaskBehindTwoEventBasedGateways() {
    final ASTWFProcess process = loadModel(MODELS + "EventBasedTwoGateways").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().startsWith(
        "0xWFM5011")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Scenario scenario = new Scenario(process);
    
    final List<String> begin = List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Hear",
        "EVENT_ARMED Bored", "EVENT_ARMED Tired");
    assertEquals(begin, scenario.start());
    // the task took the token of the first gateway, the one of the second gateway waits
    assertEquals(List.of("FromSecondToHear"), scenario.tokens());
    // the task wins at both gateways; the token that waited for it starts it once more
    assertEquals(List.of("EVENT_DISARMED Bored", "EVENT_DISARMED Tired", "ACTIVITY_COMPLETED Hear",
        "ACTIVITY_STARTED Hear", "ACTIVITY_STARTED Answer"), scenario.complete("Hear"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Hear"), scenario.complete("Hear"));
    assertEquals(List.of("ACTIVITY_COMPLETED Answer", "ACTIVITY_STARTED Answer",
        "EVENT_OCCURRED Done"), scenario.complete("Answer"));
    assertEquals(List.of("ACTIVITY_COMPLETED Answer", "EVENT_OCCURRED Done"), scenario.complete(
        "Answer"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    // an event wins at the first gateway: the task is cancelled, the waiting token starts it anew
    final Scenario bored = new Scenario(process);
    assertEquals(begin, bored.start());
    assertEquals(List.of("ACTIVITY_CANCELLED Hear", "EVENT_OCCURRED Bored", "ACTIVITY_STARTED Hear",
        "ACTIVITY_STARTED Leave"), bored.occur("Bored"));
    assertEquals(List.of("Hear", "Leave"), bored.running());
    assertEquals(List.of("Tired"), bored.waiting());
    // then the other event wins at the second gateway
    assertEquals(List.of("ACTIVITY_CANCELLED Hear", "EVENT_OCCURRED Tired"), bored.occur("Tired"));
    assertEquals(List.of("FromTiredToLeave"), bored.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED Leave", "ACTIVITY_STARTED Leave",
        "EVENT_OCCURRED Done"), bored.complete("Leave"));
    assertEquals(List.of(), bored.findings);
    
    // the event of the second gateway wins first: the race at the first gateway is still open, so
    // the task is started anew and is cancelled when the other event occurs
    final Scenario tired = new Scenario(process);
    tired.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Hear", "EVENT_OCCURRED Tired", "ACTIVITY_STARTED Hear",
        "ACTIVITY_STARTED Leave"), tired.occur("Tired"));
    assertEquals(List.of(), tired.tokens());
    assertEquals(List.of("ACTIVITY_CANCELLED Hear", "EVENT_OCCURRED Bored"), tired.occur("Bored"));
    assertEquals(List.of("FromBoredToLeave"), tired.tokens());
    assertEquals(List.of(), tired.findings);
  }
  
  /**
   * Merges that pass every token on fire once per token, also if two branches arrive in the same
   * step: the exclusive merge and the event based merge of the type 'receive first'.
   */
  @Test
  public void testMergesThatPassEveryTokenOn() {
    final Scenario scenario = new Scenario(load(MODELS + "MergeConsumption"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_OCCURRED E1", "EVENT_OCCURRED E2",
        "EVENT_OCCURRED E3", "EVENT_OCCURRED E4", "ACTIVITY_STARTED AfterEither",
        "ACTIVITY_STARTED AfterFirst"), scenario.start());
    // each merge fired twice: one token started the task behind it, the other one waits
    assertEquals(2, scenario.tokens().size());
    assertEquals("FromEitherToAfterEither", scenario.tokens().get(0));
    
    assertEquals(List.of("ACTIVITY_COMPLETED AfterEither", "ACTIVITY_STARTED AfterEither",
        "EVENT_OCCURRED Done"), scenario.complete("AfterEither"));
    assertEquals(1, scenario.tokens().size());
    // behind the event based merge as well: a merge decides nothing, its second token waits
    assertEquals(List.of("ACTIVITY_COMPLETED AfterFirst", "ACTIVITY_STARTED AfterFirst",
        "EVENT_OCCURRED Done"), scenario.complete("AfterFirst"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED AfterEither", "EVENT_OCCURRED Done"), scenario
        .complete("AfterEither"));
    assertEquals(List.of("ACTIVITY_COMPLETED AfterFirst", "EVENT_OCCURRED Done"), scenario.complete(
        "AfterFirst"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /** Behind a parallel event based gateway both events occur, the merge waits for both. */
  @Test
  public void testParallelEventBasedGateways() {
    final Scenario scenario = new Scenario(load(MODELS + "EventBasedParallel"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_ARMED Ping", "EVENT_ARMED Pong"), scenario
        .start());
    assertEquals(List.of("EVENT_OCCURRED Pong"), scenario.occur("Pong"));
    assertEquals(List.of("Ping"), scenario.waiting());
    assertEquals(1, scenario.tokens().size());
    assertEquals(List.of("EVENT_OCCURRED Ping", "ACTIVITY_STARTED After"), scenario.occur("Ping"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /**
   * Event based gateways that are written into the flows: whatever follows the exclusive split
   * takes part in the race; behind a merge of that type there is no race.
   */
  @Test
  public void testInlineEventBasedGateways() {
    final Scenario scenario = new Scenario(load(MODELS + "InlineEventGateways"));
    
    // the event without a trigger just occurs, its token goes on to 'A' and 'B'
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_ARMED Paid", "EVENT_OCCURRED Noted",
        "ACTIVITY_STARTED Call", "ACTIVITY_STARTED Mail", "ACTIVITY_STARTED Visit",
        "EVENT_OCCURRED Visit.Arrive", "ACTIVITY_STARTED Visit.Talk", "EVENT_ARMED Visit.Stay",
        "ACTIVITY_STARTED A", "ACTIVITY_STARTED B"), scenario.start());
    
    // the merge of the type 'receive all' waits for both branches
    assertEquals(List.of("ACTIVITY_COMPLETED A"), scenario.complete("A"));
    assertEquals(List.of("ACTIVITY_COMPLETED B", "ACTIVITY_STARTED Between"), scenario.complete(
        "B"));
    assertEquals(List.of("ACTIVITY_COMPLETED Between", "ACTIVITY_STARTED C", "ACTIVITY_STARTED D"),
        scenario.complete("Between"));
    // the merge of the type 'receive first' passes every token on
    assertEquals(List.of("ACTIVITY_COMPLETED C", "ACTIVITY_STARTED After"), scenario.complete("C"));
    assertEquals(List.of("ACTIVITY_COMPLETED D"), scenario.complete("D"));
    assertEquals(1, scenario.tokens().size());
    // the task behind that merge runs once per token
    assertEquals(List.of("ACTIVITY_COMPLETED After", "ACTIVITY_STARTED After",
        "EVENT_OCCURRED Done"), scenario.complete("After"));
    assertEquals(List.of(), scenario.tokens());
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertEquals(List.of("Call", "Mail", "Visit", "Visit.Talk"), scenario.running());
    
    // a plain task wins the race: the others are cancelled in the order of the flows of the split
    final List<String> trace = scenario.complete("Mail");
    assertEquals(8, trace.size(), trace.toString());
    final List<String> losers = trace.subList(0, 5);
    assertEquals(Set.of("EVENT_DISARMED Paid", "ACTIVITY_CANCELLED Call",
        "ACTIVITY_CANCELLED Visit.Talk", "EVENT_DISARMED Visit.Stay", "ACTIVITY_CANCELLED Visit"),
        Set.copyOf(losers));
    // what is inside the sub-process goes first: its activities, its events, then itself
    final int inside = losers.indexOf("ACTIVITY_CANCELLED Visit.Talk");
    assertEquals(List.of("ACTIVITY_CANCELLED Visit.Talk", "EVENT_DISARMED Visit.Stay",
        "ACTIVITY_CANCELLED Visit"), losers.subList(inside, inside + 3));
    assertEquals(List.of("ACTIVITY_COMPLETED Mail", "ACTIVITY_STARTED A", "ACTIVITY_STARTED B"),
        trace.subList(5, 8));
    assertEquals(0, scenario.iterations("Call"));
    assertEquals(List.of("A", "B"), scenario.running());
    assertEquals(List.of(), scenario.waiting());
    assertEquals(List.of(), scenario.findings);
  }
  
  /* ======================================================================
   * Events
   * ====================================================================== */
  
  /**
   * Events of every kind: an event that catches waits for the environment, whatever its trigger;
   * any other event just occurs. No condition is evaluated and nothing is thrown.
   */
  @Test
  public void testEventsOfEveryKind() {
    final ASTWFProcess process = load(MODELS + "EventKinds");
    // the data object of the conditions has no value
    final Scenario scenario = new Scenario(process).withBehaviors();
    assertEquals(List.of("0xWFM9227", "0xWFM9228", "0xWFM9227", "0xWFM9228", "0xWFM9228",
        "0xWFM9228", "0xWFM9225", "0xWFM9225", "0xWFM9228"), scenario.interpreter.getLimitations()
            .stream().map(limitation -> limitation.substring(0, 9)).toList());
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Book"), scenario.start());
    assertEquals(List.of("Book", "Limit", "Mixed"), scenario.enabled());
    assertEquals(List.of("EVENT_OCCURRED Mixed", "ACTIVITY_STARTED Note"), scenario.occur("Mixed"));
    assertEquals(List.of("ACTIVITY_COMPLETED Book", "EVENT_ARMED Go"), scenario.complete("Book"));
    assertEquals(List.of("EVENT_OCCURRED Go", "EVENT_ARMED Heard"), scenario.occur("Go"));
    assertEquals(List.of("EVENT_OCCURRED Heard", "EVENT_ARMED Enough"), scenario.occur("Heard"));
    assertEquals(List.of("EVENT_OCCURRED Enough", "EVENT_ARMED Later"), scenario.occur("Enough"));
    assertEquals(List.of("EVENT_OCCURRED Later", "EVENT_ARMED Any"), scenario.occur("Later"));
    assertEquals(List.of("EVENT_OCCURRED Any", "EVENT_ARMED Each"), scenario.occur("Any"));
    // the throwing events and the end events occur on their own; 'terminate' among several
    // triggers does not terminate
    assertEquals(List.of("EVENT_OCCURRED Each", "EVENT_OCCURRED Tell", "EVENT_OCCURRED Raise",
        "EVENT_OCCURRED Both", "EVENT_OCCURRED Reached", "EVENT_OCCURRED Undo",
        "ACTIVITY_STARTED Last", "EVENT_OCCURRED Escalated", "EVENT_OCCURRED Undone",
        "EVENT_OCCURRED Several"), scenario.occur("Each"));
    assertFalse(scenario.interpreter.isTerminated(scenario.instance));
    assertEquals(List.of("Note", "Last"), scenario.running());
    assertEquals(List.of("ACTIVITY_COMPLETED Last", "EVENT_OCCURRED Sent"), scenario.complete(
        "Last"));
    assertEquals(List.of("ACTIVITY_COMPLETED Note", "EVENT_OCCURRED Noted"), scenario.complete(
        "Note"));
    assertTrue(scenario.isFinished());
    // an event runs its behavior when it occurs, not when it begins to wait
    assertEquals(List.of("Start", "Book", "Mixed", "Note", "Go", "Heard", "Enough", "Later", "Any",
        "Each", "Tell", "Raise", "Both", "Reached", "Undo", "Fork", "Last", "Escalated", "Undone",
        "Several", "Sent", "Noted"), scenario.executed);
    assertEquals(List.of(), scenario.findings);
    
    // the boundary event with a condition interrupts the task when the environment triggers it
    final Scenario limit = new Scenario(process);
    limit.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Book", "EVENT_OCCURRED Limit",
        "EVENT_OCCURRED Stopped"), limit.occur("Limit"));
    assertTrue(limit.isFinished());
    assertEquals(List.of(), limit.findings);
  }
  
  /**
   * A start event that occurs disarms the other start events of its own level only: not those of
   * another sub-process that is running, and no other event that is waiting.
   */
  @Test
  public void testStartEventsOfDifferentLevels() {
    final Scenario scenario = new Scenario(load(MODELS + "StartEventScopes"));
    
    assertEquals(List.of("EVENT_OCCURRED Start", "EVENT_ARMED Hold", "ACTIVITY_STARTED First",
        "EVENT_ARMED First.ByA", "EVENT_ARMED First.ByB", "ACTIVITY_STARTED Second",
        "EVENT_ARMED Second.OnA", "EVENT_ARMED Second.OnB"), scenario.start());
    
    assertEquals(List.of("EVENT_DISARMED Second.OnA", "EVENT_OCCURRED Second.OnB",
        "ACTIVITY_STARTED Second.Job"), scenario.occur("Second.OnB"));
    assertEquals(List.of("Hold", "First.ByA", "First.ByB"), scenario.waiting());
    assertEquals(List.of("EVENT_DISARMED First.ByB", "EVENT_OCCURRED First.ByA",
        "ACTIVITY_STARTED First.Work"), scenario.occur("First.ByA"));
    assertEquals(List.of("Hold"), scenario.waiting());
    
    assertEquals(List.of("EVENT_OCCURRED Hold", "EVENT_OCCURRED Done"), scenario.occur("Hold"));
    assertEquals(List.of("ACTIVITY_COMPLETED First.Work", "EVENT_OCCURRED First.WorkDone",
        "ACTIVITY_COMPLETED First", "ACTIVITY_STARTED After"), scenario.complete("First.Work"));
    assertEquals(List.of("ACTIVITY_COMPLETED Second.Job", "EVENT_OCCURRED Second.JobDone",
        "ACTIVITY_COMPLETED Second", "EVENT_OCCURRED Done"), scenario.complete("Second.Job"));
    assertEquals(List.of("ACTIVITY_COMPLETED After", "EVENT_OCCURRED Done"), scenario.complete(
        "After"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
  }
  
  /**
   * Events that the CoCos reject: a boundary event without a trigger and an end event that is
   * marked as catching. The interpreter executes them like any boundary event resp. end event.
   */
  @Test
  public void testEventsThatTheCoCosReject() {
    final ASTWFProcess process = loadModel(MODELS + "RejectedEvents").getWFProcess();
    assertFalse(Log.getFindings().isEmpty());
    assertTrue(Log.getFindings().stream().allMatch(finding -> finding.getMsg().matches(
        "0xWFM20\\d\\d .*")), Log.getFindings().toString());
    Log.getFindings().clear();
    final Scenario scenario = new Scenario(process);
    
    assertEquals(List.of("EVENT_OCCURRED Start", "ACTIVITY_STARTED Work"), scenario.start());
    assertEquals(List.of("Work", "Bare"), scenario.enabled());
    // the end event does not wait for its message
    assertEquals(List.of("ACTIVITY_COMPLETED Work", "EVENT_OCCURRED Caught"), scenario.complete(
        "Work"));
    assertTrue(scenario.isFinished());
    assertEquals(List.of(), scenario.findings);
    
    final Scenario interrupted = new Scenario(process);
    interrupted.start();
    assertEquals(List.of("ACTIVITY_CANCELLED Work", "EVENT_OCCURRED Bare", "EVENT_OCCURRED Out"),
        interrupted.occur("Bare"));
    assertTrue(interrupted.isFinished());
    assertEquals(List.of(), interrupted.findings);
  }
  
}
