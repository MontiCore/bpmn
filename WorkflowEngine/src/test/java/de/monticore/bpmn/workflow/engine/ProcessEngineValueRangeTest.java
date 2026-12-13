/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStateStore;
import de.monticore.bpmn.workflow.interpreter.ProcessFrame;
import de.monticore.bpmn.workflow.interpreter.ProcessInterpreter;
import de.monticore.bpmn.workflow.interpreter.ProcessTraceEntry;
import de.monticore.symbols.basicsymbols._symboltable.VariableSymbol;
import de.monticore.values.MCValueObject;
import de.se_rwth.commons.logging.Log;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The state holds a whole number in the range of {@code int} and a {@code double}. A value comes
 * back as the number it was given, or it is refused; no number is stored as another number.
 */
public class ProcessEngineValueRangeTest extends AbstractProcessEngineTest {
  
  /** One data object of every primitive type of the language and a text. */
  protected static final String KINDS = """
      process Kinds {
        data flag : boolean;
        data tiny : byte;
        data small : short;
        data count : int;
        data big : long;
        data letter : char;
        data single : float;
        data ratio : double;
        data text : String;
        start event Start;
        task Work;
        task Finish;
        end event Done;
        Start -> Work -> Finish -> Done;
      }
      """;
  
  protected static final long BEYOND_INT = 5_000_000_000L;
  
  /** The first whole number that a double does not hold: 2^53 + 1. */
  protected static final long BEYOND_DOUBLE = 9_007_199_254_740_993L;
  
  /** A refused value with the data object it was given to and the type of that data object. */
  protected record Refused(String dataObject, String type, Object value) {
  }
  
  protected static final List<Refused> REFUSED = List.of(
      // whole numbers beyond the range of int, in every form
      new Refused("count", "int", BEYOND_INT), new Refused("count", "int", 1.0e12), new Refused(
          "count", "int", 2147483648.0), new Refused("count", "int", -2147483649L), new Refused(
              "count", "int", Long.MIN_VALUE), new Refused("count", "int", BigInteger.TWO.pow(40)),
      new Refused("count", "int", new BigDecimal("1E+12")), new Refused("count", "int", 3.0e9f),
      // what is no number of an int at all
      new Refused("count", "int", Double.NaN), new Refused("count", "int",
          Double.POSITIVE_INFINITY), new Refused("count", "int", Double.NEGATIVE_INFINITY),
      new Refused("count", "int", Float.NaN), new Refused("count", "int", 2.5f), new Refused(
          "count", "int", new BigDecimal("7.5")),
      // a long holds what the state holds: a whole number in the range of int
      new Refused("big", "long", BEYOND_INT), new Refused("big", "long", Long.MAX_VALUE),
      new Refused("big", "long", -2147483649L), new Refused("tiny", "byte", BEYOND_INT),
      new Refused("small", "short", BEYOND_INT), new Refused("letter", "char", BEYOND_INT),
      // a double does not hold every whole number
      new Refused("ratio", "double", BEYOND_DOUBLE), new Refused("ratio", "double", Long.MAX_VALUE),
      new Refused("ratio", "double", new BigDecimal("0.1")), new Refused("single", "float",
          BEYOND_DOUBLE),
      // a number given to a data object that holds an object or a text
      new Refused("text", "String", BEYOND_INT), new Refused("text", "String", new BigDecimal(
          "0.1")),
      // a number of a class of which it is not known how it converts
      new Refused("count", "int", new AtomicInteger(7)), new Refused("ratio", "double",
          new AtomicInteger(7)), new Refused("text", "String", new AtomicInteger(7)));
  
  protected static Map<String, Object> given() {
    final Map<String, Object> values = new LinkedHashMap<>();
    values.put("flag", true);
    values.put("tiny", (byte) -7);
    values.put("small", (short) 300);
    values.put("count", 150);
    values.put("big", 2_000_000_000L);
    values.put("letter", 'A');
    values.put("single", 1.5f);
    values.put("ratio", 0.1);
    values.put("text", "abc");
    return values;
  }
  
  /**
   * What comes back for {@link #given()}: the same value. A whole number comes back as an
   * {@code Integer}, every other number as a {@code Double} and a character of a {@code char} as
   * its code, because that is how the interpreter and the state hold them.
   */
  protected static Map<String, Object> held() {
    final Map<String, Object> values = new LinkedHashMap<>();
    values.put("flag", true);
    values.put("tiny", -7);
    values.put("small", 300);
    values.put("count", 150);
    values.put("big", 2_000_000_000);
    values.put("letter", 65);
    values.put("single", 1.5);
    values.put("ratio", 0.1);
    values.put("text", "abc");
    return values;
  }
  
  protected static long failedSteps(final BPMNInstance instance) {
    return instance.getLog().stream().filter(entry -> entry.getKind() == BPMNLogKind.STEP_FAILED)
        .count();
  }
  
  protected static BPMNLogEntry lastEntry(final BPMNInstance instance) {
    return instance.getLog().stream().max(Comparator.comparingInt(BPMNLogEntry::getNumber))
        .orElseThrow();
  }
  
  @Test
  public void testAValueOfEveryPrimitiveTypeAndATextComesBackAsItWasGiven() {
    for (BPMNStateStore store : newStores()) {
      final ProcessEngine engine = new ProcessEngine(store);
      engine.deploy(KINDS);
      
      final String id = engine.start("Kinds", given()).getInstanceId();
      
      assertEquals(held(), engine.getVariables(id));
      held().forEach((name, value) -> assertSame(value.getClass(), engine.getVariables(id).get(name)
          .getClass(), name));
      // the same after a call that restored and stored the values, and for another engine
      engine.completeTask(id, "Work");
      assertEquals(held(), engine.getVariables(id));
      final ProcessEngine other = new ProcessEngine(store);
      other.setVariables(id, Map.of());
      assertEquals(held(), other.getVariables(id));
      // what comes back can be given again and stays what it is
      other.setVariables(id, held());
      assertEquals(held(), other.getVariables(id));
    }
  }
  
  @Test
  public void testTheLimitsOfTheRangesAreHeld() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(KINDS);
    final String id = engine.start("Kinds").getInstanceId();
    
    for (Object value : List.of(Integer.MAX_VALUE, Integer.MIN_VALUE, 2147483647L, -2147483648L,
        2147483647.0, -2147483648.0, new BigDecimal("2147483647"), BigInteger.valueOf(
            Integer.MIN_VALUE), new BigDecimal("2.147483647E+9"))) {
      engine.setVariables(id, Map.of("count", value, "big", value));
      final int expected = ((Number) value).intValue();
      assertEquals(expected, engine.getVariables(id).get("count"), value.getClass() + " " + value);
      assertEquals(expected, engine.getVariables(id).get("big"), value.getClass() + " " + value);
      assertEquals(new BigDecimal(value.toString()).compareTo(BigDecimal.valueOf(expected)), 0);
    }
    // 2^53 is the last whole number in a row that a double holds
    engine.setVariables(id, Map.of("ratio", BEYOND_DOUBLE - 1, "single", 0.1f));
    assertEquals(9.007199254740992E15, engine.getVariables(id).get("ratio"));
    assertEquals((double) 0.1f, engine.getVariables(id).get("single"));
    // what is no number and the infinities are values of a double
    for (double special : new double[] { Double.NaN, Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY }) {
      engine.setVariables(id, Map.of("ratio", special));
      assertEquals(special, engine.getVariables(id).get("ratio"));
    }
    assertEquals(0, failedSteps(engine.findInstance(id).orElseThrow()));
  }
  
  @Test
  public void testANumberThatTheStateCannotHoldIsRefusedAndNothingIsStoredInItsPlace() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(KINDS);
    final String id = engine.start("Kinds", given()).getInstanceId();
    final String before = describe(engine.findInstance(id).orElseThrow());
    
    for (Refused refused : REFUSED) {
      final Map<String, Object> values = Map.of(refused.dataObject(), refused.value());
      final String what = refused.value().getClass().getSimpleName() + " " + refused.value()
          + " for " + refused.dataObject();
      final List<IllegalArgumentException> thrown = new ArrayList<>();
      thrown.add(assertThrows(IllegalArgumentException.class, () -> engine.setVariables(id, values),
          what));
      thrown.add(assertThrows(IllegalArgumentException.class, () -> engine.completeTask(id, "Work",
          values), what));
      thrown.add(assertThrows(IllegalArgumentException.class, () -> engine.signal(id, "Work",
          values), what));
      thrown.add(assertThrows(IllegalArgumentException.class, () -> engine.start("Kinds", values),
          what));
      for (IllegalArgumentException e : thrown) {
        // a mistake of the caller, reported as it is, with the data object, its type and the value
        assertSame(IllegalArgumentException.class, e.getClass(), what);
        assertTrue(e.getMessage().startsWith("The value '" + refused.value()
            + "' does not fit the data object '" + refused.dataObject() + "' of the type '"
            + refused.type() + "'"), e.getMessage());
      }
      assertEquals(before, describe(engine.findInstance(id).orElseThrow()), what);
    }
    assertEquals(held(), engine.getVariables(id));
    assertEquals(1, engine.getStore().findInstances().size());
    assertTrue(Log.getFindings().stream().noneMatch(finding -> finding.isError()), Log.getFindings()
        .toString());
  }
  
  @Test
  public void testAValueOfATaskHandlerThatTheStateCannotHoldFailsTheCall() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(KINDS);
    final String id = engine.start("Kinds", given()).getInstanceId();
    engine.withTaskHandler("Kinds", "Finish", context -> context.setVariable("big", BEYOND_INT));
    final String before = describe(engine.findInstance(id).orElseThrow());
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Work"));
    
    assertTrue(e.getMessage().contains("0xWFE0206"), e.getMessage());
    assertTrue(e.getMessage().contains("The value '5000000000' does not fit the data object 'big'"
        + " of the type 'long'"), e.getMessage());
    final BPMNInstance after = engine.findInstance(id).orElseThrow();
    assertEquals(List.of("Work"), engine.getEnabledSignals(id));
    assertEquals(held(), engine.getVariables(id));
    assertEquals(BPMNLogKind.STEP_FAILED, lastEntry(after).getKind());
    after.getLog().remove(lastEntry(after));
    assertEquals(before, describe(after));
  }
  
  /**
   * A value that only arises during a step, here a whole number beyond the range of {@code int}
   * in a data object that holds an object: the step fails like any other step that cannot be
   * stored, and the instance stays as it was.
   */
  @Test
  public void testAValueOfAStepThatTheStateCannotHoldFailsTheCall() {
    final ProcessEngine engine = new ProcessEngine() {
      
      @Override
      protected void performTasks(final DeployedProcess process, final BPMNInstance instance,
          final ProcessFrame frame, final List<ProcessTraceEntry> trace, final int findings) {
        super.performTasks(process, instance, frame, trace, findings);
        final ProcessInterpreter interpreter = process.getInterpreter();
        final VariableSymbol text = interpreter.getVariableSymbols().stream().filter(
            variable -> variable.getName().equals("text")).findFirst().orElseThrow();
        if (interpreter.isAssigned(frame, text) && "overflow".equals(ProcessStateMapper
            .toJavaObject(interpreter.getVariable(frame, text)))) {
          interpreter.setVariable(frame, text, new MCValueObject(BEYOND_INT));
        }
      }
      
    };
    engine.deploy(KINDS);
    final String id = engine.start("Kinds", given()).getInstanceId();
    final String before = describe(engine.findInstance(id).orElseThrow());
    
    final ProcessExecutionException e = assertThrows(ProcessExecutionException.class, () -> engine
        .completeTask(id, "Work", Map.of("text", "overflow")));
    
    assertTrue(e.getMessage().contains("0xWFE0210 The value '5000000000' of the data object 'text'"
        + " of the type 'String' cannot be stored"), e.getMessage());
    final BPMNInstance after = engine.findInstance(id).orElseThrow();
    assertEquals(List.of("Work"), engine.getEnabledSignals(id));
    assertEquals(held(), engine.getVariables(id));
    assertEquals(BPMNLogKind.STEP_FAILED, lastEntry(after).getKind());
    assertTrue(lastEntry(after).getDetail().contains("0xWFE0210"), lastEntry(after).getDetail());
    after.getLog().remove(lastEntry(after));
    assertEquals(before, describe(after));
    // the engine works on
    engine.completeTask(id, "Work", Map.of("text", "fine"));
    assertEquals("fine", engine.getVariables(id).get("text"));
  }
  
  @Test
  public void testTheStoredFormRefusesANumberItCannotHold() {
    for (Object value : List.of(BEYOND_INT, Long.MIN_VALUE, new BigDecimal("0.1"), BigInteger.TWO
        .pow(70).add(BigInteger.ONE))) {
      final IllegalStateException e = assertThrows(IllegalStateException.class,
          () -> ProcessStateMapper.toStateValue("v", value), String.valueOf(value));
      assertTrue(e.getMessage().startsWith("0xWFE0210 The value '" + value
          + "' of the data object 'v' cannot be stored"), e.getMessage());
    }
    assertEquals(Integer.MAX_VALUE, ProcessStateMapper.toStateValue("v", 2147483647L).getIntVal()
        .orElseThrow());
    assertEquals(0.5, ProcessStateMapper.toStateValue("v", new BigDecimal("0.5")).getDoubleVal()
        .orElseThrow());
  }
  
  @Test
  public void testADataObjectOfTheTypeLongIsReportedAsALimitation() {
    final ProcessEngine engine = new ProcessEngine();
    
    engine.deploy(KINDS);
    
    final List<String> limitations = engine.getLimitations("Kinds:1");
    assertEquals(1, limitations.size(), limitations.toString());
    assertTrue(limitations.get(0).startsWith("0xWFE0211 Data object 'big' of the type 'long'"),
        limitations.toString());
    // as the other limitations of a model it is a warning of the deployment
    assertEquals(1, Log.getFindings().stream().filter(finding -> finding.isWarning() && finding
        .getMsg().startsWith("0xWFE0211")).count(), Log.getFindings().toString());
    engine.deploy(ORDER_V1);
    assertTrue(engine.getLimitations("Order:1").isEmpty());
  }
  
}
