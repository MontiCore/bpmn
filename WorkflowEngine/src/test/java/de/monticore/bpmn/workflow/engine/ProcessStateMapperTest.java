/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow._ast.ASTFlowElement;
import de.monticore.bpmn.workflow._ast.ASTWFActivity;
import de.monticore.bpmn.workflow._ast.ASTWFEvent;
import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNToken;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import de.monticore.bpmn.workflow.engine.state.BPMNValue;
import de.monticore.bpmn.workflow.interpreter.ProcessFrame;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreterBuilder;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.se_rwth.commons.logging.Log;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** The mapping between the frame of an instance and the objects of the class diagram. */
public class ProcessStateMapperTest extends AbstractProcessEngineTest {
  
  protected static final LocalDateTime START = LocalDateTime.parse("2026-01-01T08:00:00");
  
  protected ProcessStateMapper mapperOf(final String source) {
    return new ProcessStateMapper(ProcessInterpreterBuilder.buildDefault(new ProcessModelLoader()
        .load(source).orElseThrow().getWFProcess()));
  }
  
  /** @return an instance without anything, as a mapper fills it */
  protected BPMNInstance emptyInstance(final ProcessStateMapper mapper) {
    return new BPMNInstance("i-1", new BPMNDefinition(mapper.getInterpreter().getProcess()
        .getName(), 1, "", START), BPMNStatus.ACTIVE, START);
  }
  
  protected BPMNLogEntry occurred(final int number, final String event) {
    return new BPMNLogEntry(number, BPMNLogKind.EVENT_OCCURRED, event, "", START);
  }
  
  protected List<String> names(final ProcessStateMapper mapper,
      final Iterable<? extends ASTFlowElement> elements) {
    final List<String> names = new ArrayList<>();
    elements.forEach(element -> names.add(mapper.nameOf(element)));
    return names;
  }
  
  protected List<String> rows(final BPMNInstance instance) {
    return instance.getTokens().stream().map(token -> token.getKind() + " " + token.getElement()
        + " " + token.getNumber() + " " + token.getIterations()).collect(Collectors.toList());
  }
  
  protected List<String> parts(final BPMNValue value) {
    return List.of(String.valueOf(value.getBooleanVal().orElse(null)), String.valueOf(value
        .getIntVal().orElse(null)), String.valueOf(value.getDoubleVal().orElse(null)), String
            .valueOf(value.getStringVal().orElse(null)), String.valueOf(value.getObjectVal().orElse(
                null)));
  }
  
  /* ======================================================================
   * Values
   * ====================================================================== */
  
  @Test
  public void testAValueGoesToThePartOfItsKind() {
    assertEquals(List.of("true", "null", "null", "null", "null"), parts(ProcessStateMapper
        .toStateValue("v", true)));
    // integral numbers
    for (Object number : List.of(7, 7L, (short) 7, (byte) 7)) {
      assertEquals(List.of("null", "7", "null", "null", "null"), parts(ProcessStateMapper
          .toStateValue("v", number)), number.getClass().getName());
    }
    // every other number
    for (Object number : List.of(7.5, 7.5f, new BigDecimal("7.5"))) {
      assertEquals(List.of("null", "null", "7.5", "null", "null"), parts(ProcessStateMapper
          .toStateValue("v", number)), number.getClass().getName());
    }
    // texts and single characters
    assertEquals(List.of("null", "null", "null", "abc", "null"), parts(ProcessStateMapper
        .toStateValue("v", "abc")));
    assertEquals(List.of("null", "null", "null", "a", "null"), parts(ProcessStateMapper
        .toStateValue("v", 'a')));
    
    // every other object is an object of the application: the value refers to it
    final Object object = new ArrayList<>(List.of(1, 2));
    final BPMNValue reference = ProcessStateMapper.toStateValue("v", object);
    assertSame(object, reference.getObjectVal().orElseThrow());
    assertTrue(reference.getBooleanVal().isEmpty() && reference.getIntVal().isEmpty() && reference
        .getDoubleVal().isEmpty() && reference.getStringVal().isEmpty());
    assertEquals("v", reference.getName());
    
    // a data object that counts as assigned but holds nothing: a value without a part
    assertEquals(List.of("null", "null", "null", "null", "null"), parts(ProcessStateMapper
        .toStateValue("v", null)));
  }
  
  @Test
  public void testAValueIsReadFromItsOnePart() {
    final Object object = new Object();
    for (Object value : List.of(false, 7, 7.5, "abc", object)) {
      final Object read = ProcessStateMapper.toJavaObject(ProcessStateMapper.toStateValue("v",
          value));
      assertEquals(value, read);
      assertSame(value.getClass(), read.getClass());
    }
    assertSame(object, ProcessStateMapper.toJavaObject(ProcessStateMapper.toStateValue("v",
        object)));
    assertEquals(null, ProcessStateMapper.toJavaObject(new BPMNValue("v")));
    
    final BPMNValue twoParts = new BPMNValue("v");
    twoParts.setIntVal(Optional.of(1));
    twoParts.setStringVal(Optional.of("one"));
    final IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> ProcessStateMapper.toJavaObject(twoParts));
    assertTrue(e.getMessage().startsWith("0xWFE0205"), e.getMessage());
  }
  
  @Test
  public void testAValueOfTheApplicationIsConvertedToTheTypeOfItsDataObject() {
    final ProcessStateMapper mapper = mapperOf(corpus("K22DataTypes"));
    final ProcessFrame frame = mapper.getInterpreter().newInstance();
    
    // a whole number in any form fits an int, also a character
    for (Object seven : List.of(7, 7L, (short) 7, 7.0, new BigDecimal("7"))) {
      mapper.setVariable(frame, "amount", seven);
      assertEquals(7, mapper.readVariables(frame).get("amount"), seven.getClass().getName());
    }
    mapper.setVariable(frame, "amount", 'A');
    assertEquals(65, mapper.readVariables(frame).get("amount"));
    // any number fits a double
    mapper.setVariable(frame, "ratio", 3);
    assertEquals(3.0, mapper.readVariables(frame).get("ratio"));
    mapper.setVariable(frame, "approved", true);
    mapper.setVariable(frame, "code", "abc");
    assertEquals(Map.of("amount", 65, "approved", true, "ratio", 3.0, "code", "abc"), mapper
        .readVariables(frame));
    
    // what does not fit is refused with the text of the existing engine
    assertEquals("The value '7.5' does not fit the data object 'amount' of the type 'int'.",
        assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame, "amount", 7.5))
            .getMessage());
    assertEquals("The value 'a lot' does not fit the data object 'amount' of the type 'int'.",
        assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame, "amount",
            "a lot")).getMessage());
    assertEquals("The value 'yes' does not fit the data object 'approved' of the type 'boolean'.",
        assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame, "approved",
            "yes")).getMessage());
    assertEquals("The value 'half' does not fit the data object 'ratio' of the type 'double'.",
        assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame, "ratio",
            "half")).getMessage());
    assertEquals("The value 'null' does not fit the data object 'code' of the type 'String'.",
        assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame, "code", null))
            .getMessage());
    assertTrue(assertThrows(IllegalArgumentException.class, () -> mapper.setVariable(frame,
        "unknown", 1)).getMessage().startsWith(
            "The process 'K22DataTypes' has no data object 'unknown'; it has ["));
    // a refused value changes nothing
    assertEquals(Map.of("amount", 65, "approved", true, "ratio", 3.0, "code", "abc"), mapper
        .readVariables(frame));
  }
  
  @Test
  public void testValuesAreStoredAndComeBack() {
    final ProcessStateMapper mapper = mapperOf(corpus("K22DataTypes"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final ProcessFrame frame = interpreter.newInstance();
    mapper.setVariable(frame, "amount", 150);
    mapper.setVariable(frame, "approved", false);
    mapper.setVariable(frame, "ratio", 0.25);
    mapper.setVariable(frame, "code", "abc");
    final BPMNInstance stored = emptyInstance(mapper);
    
    mapper.capture(frame, stored);
    
    // one value per data object that has one, each with its one part; the store has no value
    assertEquals(List.of("amount", "approved", "ratio", "code"), stored.getValues().stream().map(
        BPMNValue::getName).collect(Collectors.toList()));
    assertEquals(List.of("null", "150", "null", "null", "null"), parts(value(stored, "amount")));
    assertEquals(List.of("false", "null", "null", "null", "null"), parts(value(stored,
        "approved")));
    assertEquals(List.of("null", "null", "0.25", "null", "null"), parts(value(stored, "ratio")));
    assertEquals(List.of("null", "null", "null", "abc", "null"), parts(value(stored, "code")));
    
    final ProcessFrame restored = mapper.restore(stored);
    assertNotSame(frame, restored);
    assertEquals(mapper.readVariables(frame), mapper.readVariables(restored));
    assertEquals(Map.of("amount", 150, "approved", false, "ratio", 0.25, "code", "abc"), mapper
        .readVariables(restored));
  }
  
  @Test
  public void testAStoredValueWithoutAPartIsNotWrittenBack() {
    final ProcessStateMapper mapper = mapperOf(corpus("K22DataTypes"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final BPMNInstance stored = emptyInstance(mapper);
    stored.getValues().add(new BPMNValue("amount"));
    stored.getValues().add(ProcessStateMapper.toStateValue("approved", true));
    
    final ProcessFrame frame = mapper.restore(stored);
    
    // the data object holds nothing, and no value says so better than none
    final VariableSymbol amount = interpreter.getVariableSymbols().stream().filter(symbol -> symbol
        .getName().equals("amount")).findFirst().orElseThrow();
    assertFalse(interpreter.isAssigned(frame, amount));
    assertEquals(Map.of("approved", true), mapper.readVariables(frame));
  }
  
  /* ======================================================================
   * Tokens
   * ====================================================================== */
  
  @Test
  public void testTokensAreStoredInTheirOrderAndComeBack() {
    final ProcessStateMapper mapper = mapperOf(corpus("K17TerminateProcess"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final ProcessFrame frame = interpreter.newInstance();
    interpreter.start(frame);
    interpreter.occur(frame, mapper.findEvent("Gate").orElseThrow());
    final BPMNInstance stored = emptyInstance(mapper);
    
    mapper.capture(frame, stored);
    
    // numbered per kind, in the order of the interpreter, which is not the order of the model
    assertEquals(List.of("ACTIVITY Earlier 1 0", "ACTIVITY Kill 2 0", "ACTIVITY Later 3 0",
        "EVENT FastTimer 1 0", "EVENT SlowTimer 2 0"), rows(stored));
    
    // a store need not keep the order of its rows: the numbers carry it
    Collections.reverse(stored.getTokens());
    final ProcessFrame restored = mapper.restoreControlFlow(stored);
    assertEquals(List.of("Earlier", "Kill", "Later"), names(mapper, interpreter.getRunning(
        restored)));
    assertEquals(List.of("FastTimer", "SlowTimer"), names(mapper, interpreter.getWaiting(
        restored)));
    assertEquals(names(mapper, interpreter.getEnabledSignals(frame)), names(mapper, interpreter
        .getEnabledSignals(restored)));
  }
  
  @Test
  public void testSeveralTokensOnOneFlowAreSeveralRows() {
    final ProcessStateMapper mapper = mapperOf(corpus("K04TwoTokensOnOneFlow"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final ProcessFrame frame = interpreter.newInstance();
    interpreter.start(frame);
    final BPMNInstance stored = emptyInstance(mapper);
    
    mapper.capture(frame, stored);
    
    assertEquals(List.of("FLOW Join->Gate 1 0", "FLOW Join->Gate 2 0", "EVENT Gate 1 0"), rows(
        stored));
    final ProcessFrame restored = mapper.restoreControlFlow(stored);
    final SequenceFlow flow = mapper.resolveFlow("Join->Gate").orElseThrow();
    assertEquals(2, interpreter.countTokens(restored, flow));
    assertEquals(interpreter.getTokens(frame), interpreter.getTokens(restored));
  }
  
  @Test
  public void testOnlyARunningActivityIsStoredWithIterations() {
    final ProcessStateMapper mapper = mapperOf(corpus("K18LoopUntilMax"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final ASTWFActivity polish = mapper.findActivity("Polish").orElseThrow();
    
    // a running activity keeps its iterations with its token
    final ProcessFrame running = interpreter.newInstance();
    interpreter.addRunning(running, polish);
    interpreter.setIterations(running, polish, 2);
    final BPMNInstance stored = emptyInstance(mapper);
    mapper.capture(running, stored);
    assertEquals(List.of("ACTIVITY Polish 1 2"), rows(stored));
    assertEquals(2, interpreter.getIterations(mapper.restoreControlFlow(stored), polish));
    
    // iterations of an activity that does not run have no place in the stored form
    final ProcessFrame notRunning = interpreter.newInstance();
    interpreter.setIterations(notRunning, polish, 2);
    final BPMNInstance untouched = emptyInstance(mapper);
    final IllegalStateException e = assertThrows(IllegalStateException.class, () -> mapper.capture(
        notRunning, untouched));
    assertTrue(e.getMessage().startsWith("0xWFE0204"), e.getMessage());
    assertTrue(untouched.getTokens().isEmpty());
  }
  
  /* ======================================================================
   * The events that occurred
   * ====================================================================== */
  
  @Test
  public void testTheEventsThatOccurredComeFromTheLogInItsOrder() {
    final ProcessStateMapper mapper = mapperOf(corpus("K17TerminateProcess"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final BPMNInstance stored = emptyInstance(mapper);
    stored.getLog().add(occurred(5, "FastTimer"));
    stored.getLog().add(new BPMNLogEntry(4, BPMNLogKind.ACTIVITY_STARTED, "Later", "", START));
    stored.getLog().add(occurred(3, "Gate"));
    stored.getLog().add(new BPMNLogEntry(2, BPMNLogKind.STEP_FAILED, "Gate", "", START));
    stored.getLog().add(occurred(1, "Start"));
    
    final ProcessFrame frame = mapper.restoreControlFlow(stored);
    
    // only the entries about events, by their numbers
    assertEquals(List.of("Start", "Gate", "FastTimer"), names(mapper, interpreter.getThrown(
        frame)));
    mapper.checkEvents(frame, stored);
  }
  
  @Test
  public void testTheLogMustYieldTheEventsOfTheFrame() {
    final ProcessStateMapper mapper = mapperOf(corpus("K17TerminateProcess"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final ProcessFrame frame = interpreter.newInstance();
    interpreter.start(frame);
    interpreter.occur(frame, mapper.findEvent("Gate").orElseThrow());
    assertEquals(List.of("Start", "Gate"), names(mapper, interpreter.getThrown(frame)));
    
    // the log of the calls so far yields them
    final BPMNInstance stored = emptyInstance(mapper);
    stored.getLog().add(occurred(1, "Start"));
    stored.getLog().add(occurred(2, "Gate"));
    mapper.checkEvents(frame, stored);
    
    // an entry is missing
    final BPMNInstance missing = emptyInstance(mapper);
    missing.getLog().add(occurred(1, "Start"));
    final IllegalStateException e = assertThrows(IllegalStateException.class, () -> mapper
        .checkEvents(frame, missing));
    assertTrue(e.getMessage().startsWith("0xWFE0203"), e.getMessage());
    assertTrue(e.getMessage().contains("the log yields [Start], the interpreter holds "
        + "[Start, Gate]"), e.getMessage());
    
    // the order differs
    final BPMNInstance swapped = emptyInstance(mapper);
    swapped.getLog().add(occurred(1, "Gate"));
    swapped.getLog().add(occurred(2, "Start"));
    assertThrows(IllegalStateException.class, () -> mapper.checkEvents(frame, swapped));
    
    // an entry too many
    final BPMNInstance more = emptyInstance(mapper);
    more.getLog().add(occurred(1, "Start"));
    more.getLog().add(occurred(2, "Gate"));
    more.getLog().add(occurred(3, "Gate"));
    assertThrows(IllegalStateException.class, () -> mapper.checkEvents(frame, more));
  }
  
  /* ======================================================================
   * Ended instances
   * ====================================================================== */
  
  @Test
  public void testAnEndedInstanceComesBackAsEnded() {
    final ProcessStateMapper mapper = mapperOf(corpus("K17TerminateProcess"));
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    
    final BPMNInstance terminated = emptyInstance(mapper);
    terminated.setStatus(BPMNStatus.TERMINATED);
    terminated.getLog().add(occurred(1, "Start"));
    ProcessFrame frame = mapper.restoreControlFlow(terminated);
    assertTrue(interpreter.isTerminated(frame));
    assertFalse(interpreter.isFailed(frame));
    assertTrue(interpreter.getEnabledSignals(frame).isEmpty());
    // what occurred in it is kept
    assertEquals(List.of("Start"), names(mapper, interpreter.getThrown(frame)));
    
    final BPMNInstance failed = emptyInstance(mapper);
    failed.setStatus(BPMNStatus.FAILED);
    failed.setFailure(Optional.of("the reason"));
    frame = mapper.restoreControlFlow(failed);
    assertTrue(interpreter.isFailed(frame));
    assertEquals(Optional.of("the reason"), interpreter.getFailure(frame));
    assertTrue(interpreter.getEnabledSignals(frame).isEmpty());
  }
  
  /* ======================================================================
   * Names
   * ====================================================================== */
  
  @Test
  public void testAnElementInASubProcessHasAQualifiedName() {
    final ProcessStateMapper mapper = mapperOf("""
        process Twice {
          start event Start;
          subprocess One {
            start event Begin;
            task Work;
            task OnlyHere;
            end event Finished;
            Begin -> Work -> OnlyHere -> Finished;
          }
          subprocess Two {
            start event Begin;
            task Work;
            end event Finished;
            Begin -> Work -> Finished;
          }
          end event Done;
          Start -> One -> Two -> Done;
        }
        """);
    
    final ASTWFActivity workInOne = mapper.findActivity("One.Work").orElseThrow();
    final ASTWFActivity workInTwo = mapper.findActivity("Two.Work").orElseThrow();
    assertNotSame(workInOne, workInTwo);
    assertEquals("One.Work", mapper.nameOf(workInOne));
    assertEquals("Two.Work", mapper.nameOf(workInTwo));
    // a plain name is accepted where it is unique, and only there
    assertTrue(mapper.findActivity("Work").isEmpty());
    assertTrue(mapper.findEvent("Begin").isEmpty());
    assertSame(mapper.findActivity("One.OnlyHere").orElseThrow(), mapper.findActivity("OnlyHere")
        .orElseThrow());
    assertEquals("One.OnlyHere", mapper.nameOf(mapper.findActivity("OnlyHere").orElseThrow()));
    final ASTWFEvent begin = mapper.findEvent("Two.Begin").orElseThrow();
    assertEquals("Two.Begin", mapper.nameOf(begin));
    assertEquals("Start", mapper.nameOf(mapper.findEvent("Start").orElseThrow()));
    // a flow is named by the names of its ends
    assertEquals("Two.Begin->Two.Work", mapper.flowKeyOf(begin.getOutgoingsList().get(0)));
    assertSame(begin.getOutgoingsList().get(0), mapper.resolveFlow("Two.Begin->Two.Work")
        .orElseThrow());
    assertTrue(mapper.resolveFlow("One->Two").isPresent());
  }
  
  @Test
  public void testParallelFlowsAreToldApartByAnOrdinal() {
    final ProcessStateMapper mapper = mapperOf(corpus("K04ParallelDuplicateFlow"));
    
    final SequenceFlow first = mapper.resolveFlow("A->B").orElseThrow();
    final SequenceFlow second = mapper.resolveFlow("A->B#1").orElseThrow();
    assertNotSame(first, second);
    assertEquals("A->B", mapper.flowKeyOf(first));
    assertEquals("A->B#1", mapper.flowKeyOf(second));
    assertTrue(mapper.resolveFlow("A->B#2").isEmpty());
    assertEquals("A->Sync", mapper.flowKeyOf(mapper.resolveFlow("A->Sync").orElseThrow()));
  }
  
  @Test
  public void testWhatTheProcessDoesNotHaveIsNotLeftOut() {
    final ProcessStateMapper mapper = mapperOf(ORDER_V1);
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    final BPMNInstance stored = emptyInstance(mapper);
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Check", 1, 0));
    stored.getLog().add(occurred(1, "Received"));
    stored.getValues().add(ProcessStateMapper.toStateValue("amount", 150));
    Log.getFindings().clear();
    
    // one row that names something the process does not have, of every kind of row
    final Map<String, Consumer<BPMNInstance>> rows = new LinkedHashMap<>();
    rows.put("activity 'Archive'", instance -> instance.getTokens().add(new BPMNToken(
        BPMNTokenKind.ACTIVITY, "Archive", 2, 0)));
    rows.put("sequence flow 'Join->Archive'", instance -> instance.getTokens().add(new BPMNToken(
        BPMNTokenKind.FLOW, "Join->Archive", 1, 0)));
    rows.put("event 'Paid'", instance -> instance.getTokens().add(new BPMNToken(BPMNTokenKind.EVENT,
        "Paid", 1, 0)));
    rows.put("event 'Sent'", instance -> instance.getLog().add(occurred(2, "Sent")));
    rows.put("data object 'discount'", instance -> instance.getValues().add(ProcessStateMapper
        .toStateValue("discount", 5)));
    rows.put("event 'Gone'", instance -> instance.getDeadlines().add(new BPMNDeadline("Gone", START,
        1, 3, Optional.empty())));
    rows.forEach((named, row) -> {
      final BPMNInstance damaged = stored.copy();
      row.accept(damaged);
      final String message = "0xWFE0209 The stored state of the instance 'i-1' names the " + named
          + ", which version 1 of the process 'Order' (Order:1) does not have. The instance is"
          + " not continued with a state that does not fit its model.";
      assertEquals(message, assertThrows(IllegalStateException.class, () -> mapper.restore(damaged))
          .getMessage());
      assertEquals(message, assertThrows(IllegalStateException.class, () -> mapper.check(damaged))
          .getMessage());
    });
    // a log entry of another kind is not needed to restore the instance and is not looked at
    stored.getLog().add(new BPMNLogEntry(2, BPMNLogKind.ACTIVITY_STARTED, "Archive", "", START));
    
    final ProcessFrame frame = mapper.restore(stored);
    
    assertTrue(Log.getFindings().isEmpty(), String.valueOf(Log.getFindings()));
    assertEquals(List.of("Check"), names(mapper, interpreter.getRunning(frame)));
    assertEquals(List.of("Received"), names(mapper, interpreter.getThrown(frame)));
    assertEquals(Map.of("amount", 150), mapper.readVariables(frame));
  }
  
  /* ======================================================================
   * Order of the stored rows
   * ====================================================================== */
  
  /** @return what a frame holds, as a text */
  protected String contentOf(final ProcessStateMapper mapper, final ProcessFrame frame) {
    final ProcessInterpreter interpreter = mapper.getInterpreter();
    return "flows " + interpreter.getTokens(frame).stream().map(mapper::flowKeyOf).collect(
        Collectors.toList()) + " running " + names(mapper, interpreter.getRunning(frame))
        + " waiting " + names(mapper, interpreter.getWaiting(frame)) + " occurred " + names(mapper,
            interpreter.getThrown(frame)) + " values " + mapper.readVariables(frame);
  }
  
  protected List<String> findings() {
    return Log.getFindings().stream().map(finding -> finding.getMsg()).collect(Collectors.toList());
  }
  
  @Test
  public void testTheOrderOfTheStoredRowsHasNoInfluenceOnWhatIsRestored() {
    final ProcessStateMapper mapper = mapperOf(ORDER_V1);
    final BPMNInstance stored = emptyInstance(mapper);
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Reject", 1, 0));
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Approve", 3, 0));
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Check", 5, 0));
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.FLOW, "Join->Done", 1, 0));
    stored.getTokens().add(new BPMNToken(BPMNTokenKind.FLOW, "Check->Decision", 3, 0));
    stored.getLog().add(occurred(1, "Received"));
    stored.getLog().add(new BPMNLogEntry(2, BPMNLogKind.ACTIVITY_STARTED, "Check", "", START));
    stored.getLog().add(occurred(4, "Done"));
    stored.getLog().add(occurred(5, "Received"));
    stored.getValues().add(ProcessStateMapper.toStateValue("amount", 150));
    Log.getFindings().clear();
    
    final String content = contentOf(mapper, mapper.restore(stored));
    
    // by their numbers and names: three activities in their order, two flows, three events
    assertEquals("flows [Join->Done, Check->Decision] running [Reject, Approve, Check] waiting [] "
        + "occurred [Received, Done, Received] values {amount=150}", content);
    assertTrue(findings().isEmpty(), String.valueOf(findings()));
    
    // rows that name what the process does not have: the first one by kind, number and name
    final BPMNInstance damaged = stored.copy();
    damaged.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Zeta", 2, 0));
    damaged.getTokens().add(new BPMNToken(BPMNTokenKind.ACTIVITY, "Archive", 4, 0));
    damaged.getLog().add(occurred(3, "Paid"));
    damaged.getValues().add(ProcessStateMapper.toStateValue("zeta", 1));
    damaged.getValues().add(ProcessStateMapper.toStateValue("alpha", 2));
    final String reported = assertThrows(IllegalStateException.class, () -> mapper.restore(damaged))
        .getMessage();
    assertTrue(reported.contains("names the activity 'Zeta'"), reported);
    final BPMNInstance withoutTokens = damaged.copy();
    withoutTokens.getTokens().removeIf(token -> token.getElement().equals("Zeta") || token
        .getElement().equals("Archive"));
    final String reportedNext = assertThrows(IllegalStateException.class, () -> mapper.restore(
        withoutTokens)).getMessage();
    assertTrue(reportedNext.contains("names the event 'Paid'"), reportedNext);
    final BPMNInstance withoutEvent = withoutTokens.copy();
    withoutEvent.getLog().removeIf(entry -> entry.getElement().equals("Paid"));
    final String reportedLast = assertThrows(IllegalStateException.class, () -> mapper.restore(
        withoutEvent)).getMessage();
    assertTrue(reportedLast.contains("names the data object 'alpha'"), reportedLast);
    
    for (long seed = 1; seed <= 8; seed++) {
      final Random random = new Random(seed);
      final BPMNInstance shuffled = stored.copy();
      Collections.shuffle(shuffled.getTokens(), random);
      Collections.shuffle(shuffled.getLog(), random);
      Collections.shuffle(shuffled.getValues(), random);
      Log.getFindings().clear();
      
      assertEquals(content, contentOf(mapper, mapper.restore(shuffled)), "seed " + seed);
      assertTrue(findings().isEmpty(), "seed " + seed);
      
      // and what is reported of a state that does not fit does not depend on the order either
      for (BPMNInstance original : List.of(damaged, withoutTokens, withoutEvent)) {
        final BPMNInstance shuffledDamage = original.copy();
        Collections.shuffle(shuffledDamage.getTokens(), random);
        Collections.shuffle(shuffledDamage.getLog(), random);
        Collections.shuffle(shuffledDamage.getValues(), random);
        assertEquals(assertThrows(IllegalStateException.class, () -> mapper.restore(original))
            .getMessage(), assertThrows(IllegalStateException.class, () -> mapper.restore(
                shuffledDamage)).getMessage(), "seed " + seed);
      }
    }
  }
  
}
