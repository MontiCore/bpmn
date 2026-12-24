/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit;
import de.monticore.bpmn.workflow._parser.WorkflowParser;
import de.monticore.values.MCValue;
import de.monticore.values.MCValueFactory;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Tests which conditions of a process hold. A test generates a process whose inclusive gateway has
 * one flow per condition, starts it and looks at the tasks that run. What a condition should yield
 * is mostly calculated by Java: the test states the same expression a second time, as Java code.
 */
public class ProcessInterpreterExpressionsTest extends AbstractProcessInterpreterTest {
  
  /** What an application may use for the enumeration of the class diagram {@code Shop}. */
  public enum OrderStatus {
    OPEN, PAID
  }
  
  /** What an application may use for the class {@code Order} of the class diagram. */
  public record Order(OrderStatus status, String state, char grade, int count, long number,
      double price, long total) {
    
    public boolean hasStatus(final OrderStatus other) { return status == other; }
    
  }
  
  protected static final Order ORDER = new Order(OrderStatus.PAID, textFromElsewhere("approved"),
      'B', 3, 7, 0.25, 7);
  
  /** The conditions of the next process and what they should yield. */
  protected final Map<String, Boolean> expected = new LinkedHashMap<>();
  
  protected final Map<String, Object> values = new HashMap<>(Map.of("a", 100, "b", 80, "c", 30, "x",
      2.5, "p", true, "q", false, "r", false, "n", 5L, "s", textFromElsewhere("approved"), "order",
      ORDER));
  
  /** A text that is not the Java object of the literal, like one that was read from a database. */
  protected static String textFromElsewhere(final String text) {
    return new String(text.toCharArray());
  }
  
  /* ======================================================================
   * Operators of the same priority
   * ====================================================================== */
  
  @Test
  public void testOperatorsOfTheSamePriority() {
    final int a = 100;
    final int b = 80;
    final int c = 30;
    final double x = 2.5;
    expected.put("a - b + c > 0", a - b + c > 0);
    expected.put("a - (b + c) > 0", a - (b + c) > 0);
    expected.put("a - b + c - a + b == c", a - b + c - a + b == c);
    expected.put("a / c * c == 90", a / c * c == 90);
    expected.put("a % c * 2 == 20", a % c * 2 == 20);
    expected.put("a % c / 3 == 3", a % c / 3 == 3);
    // the type changes within the chain: 100 / 80 is calculated as int, the rest as double
    expected.put("a / b * x == 2.5", a / b * x == 2.5);
    expected.put("x * a / b == 3.125", x * a / b == 3.125);
    expected.put("a - x + b / c - 1 == 98.5", a - x + b / c - 1 == 98.5);
    checkExpected();
  }
  
  /** All chains of three operators on whole numbers. */
  @Test
  public void testChainsOfThreeOperators() {
    final int[] numbers = { 97, 7, 5, 3 };
    final String[] operators = { "+", "-", "*", "/", "%" };
    for (String first : operators) {
      for (String second : operators) {
        for (String third : operators) {
          final int result = calculate(numbers, first, second, third);
          expected.put("97 " + first + " 7 " + second + " 5 " + third + " 3 == " + result, true);
        }
      }
    }
    assertEquals(125, expected.size());
    checkExpected();
  }
  
  /** Calculates products before sums and operators of the same priority from left to right. */
  protected static int calculate(final int[] numbers, final String... operators) {
    int sum = 0;
    String openSum = "+";
    int product = numbers[0];
    for (int i = 0; i < operators.length; i++) {
      if ("*/%".contains(operators[i])) {
        product = apply(operators[i], product, numbers[i + 1]);
      }
      else {
        sum = apply(openSum, sum, product);
        openSum = operators[i];
        product = numbers[i + 1];
      }
    }
    return apply(openSum, sum, product);
  }
  
  protected static int apply(final String operator, final int left, final int right) {
    return switch (operator) {
      case "+" -> left + right;
      case "-" -> left - right;
      case "*" -> left * right;
      case "/" -> left / right;
      default -> left % right;
    };
  }
  
  @Test
  public void testConditionalExpressionsInARow() {
    for (int i = 0; i < 8; i++) {
      final boolean p = (i & 1) != 0;
      final boolean q = (i & 2) != 0;
      final boolean r = (i & 4) != 0;
      values.putAll(Map.of("p", p, "q", q, "r", r));
      expected.clear();
      expected.put("(p ? q : r ? false : true) == true", p ? q : r ? false : true);
      expected.put("((p ? q : r) ? false : true) == true", (p ? q : r) ? false : true);
      expected.put("(p ? r : q ? false : r ? p : true) == true", p ? r : q ? false : r ? p : true);
      checkExpected();
    }
  }
  
  /**
   * The parser groups it as {@code (p ? q : r) ? 1 : 2}, so the type check has nothing to complain,
   * but it means {@code p ? q : (r ? 1 : 2)}.
   */
  @Test
  public void testConditionalExpressionsInARowWithDifferentResults() {
    checkFails("(p ? q : r ? 1 : 2) == 1", "Brackets are missing.");
    expected.put("((p ? q : r) ? 1 : 2) == 2", true);
    checkExpected();
  }
  
  /* ======================================================================
   * Texts, characters and constants of enumerations
   * ====================================================================== */
  
  @Test
  public void testTexts() {
    final String s = values.get("s").toString();
    expected.put("s == \"approved\"", true);
    expected.put("s != \"approved\"", false);
    expected.put("s == \"open\"", false);
    expected.put("order.state == \"approved\"", true);
    expected.put("s + 1 + 2 == \"approved12\"", (s + 1 + 2).equals("approved12"));
    expected.put("1 + 2 + s == \"3approved\"", (1 + 2 + s).equals("3approved"));
    expected.put("s + (1 + 2) == \"approved3\"", (s + (1 + 2)).equals("approved3"));
    checkExpected();
  }
  
  @Test
  public void testCharacters() {
    expected.put("order.grade == 'B'", true);
    expected.put("order.grade + 1 == 'C'", 'B' + 1 == 'C');
    expected.put("\"grade \" + order.grade == \"grade B\"", ("grade " + 'B').equals("grade B"));
    expected.put("'a' + 'b' + \"c\" == \"195c\"", ('a' + 'b' + "c").equals("195c"));
    expected.put("\"c\" + 'a' + 'b' == \"cab\"", ("c" + 'a' + 'b').equals("cab"));
    checkExpected();
  }
  
  /** A constant is represented by a Java constant or by a text of its name. */
  @Test
  public void testConstantsOfAnEnumeration() {
    values.put("other", Map.of("status", textFromElsewhere("PAID")));
    for (String object : List.of("order", "other")) {
      expected.put(object + ".status == OrderStatus.PAID", true);
      expected.put("OrderStatus.PAID == " + object + ".status", true);
      expected.put(object + ".status != OrderStatus.PAID", false);
      expected.put(object + ".status == OrderStatus.OPEN", false);
      expected.put(object + ".status != OrderStatus.OPEN", true);
    }
    expected.put("order.status == PAID", true);
    expected.put("OPEN == order.status", false);
    expected.put("order.status == other.status", true);
    expected.put("OrderStatus.PAID == OrderStatus.OPEN", false);
    expected.put("order.hasStatus(OrderStatus.PAID)", true);
    expected.put("order.hasStatus(OrderStatus.OPEN)", false);
    expected.put("(wanted = OrderStatus.PAID) == order.status", true);
    checkExpected();
  }
  
  /**
   * Whether the elements of a list are Java constants or texts is not known from its method, and
   * the wrong one would never be found.
   */
  @Test
  public void testAConstantForAParameterOfAnyType() {
    final MCValue[] arguments = { new EnumerationConstant("PAID") };
    final IllegalStateException e = assertThrows(IllegalStateException.class,
        () -> new ModelObjectAccessHandler.MethodOfObject(List.of(OrderStatus.PAID), "contains")
            .execute(arguments));
    assertTrue(e.getMessage().contains("'contains'"), e.getMessage());
    assertEquals("un-PAID", new ModelObjectAccessHandler.MethodOfObject("un-", "concat").execute(
        arguments).asString());
  }
  
  /* ======================================================================
   * Whole numbers
   * ====================================================================== */
  
  @Test
  public void testWholeNumbersInTheRangeOfInt() {
    final int max = Integer.MAX_VALUE;
    values.put("a", max);
    values.put("order", new Order(OrderStatus.OPEN, "", 'A', max, max, 0, Integer.MIN_VALUE));
    expected.put("order.number == 2147483647", true);
    expected.put("order.number == 2147483647L", true);
    expected.put("order.total() < 0", true);
    expected.put("order.number - order.number + 1 == 1", true);
    expected.put("order.number / 2 * 2 == 2147483646", true);
    // the type int wraps around as in Java
    expected.put("a + 1 < 0", max + 1 < 0);
    expected.put("order.count + 1 < 0", max + 1 < 0);
    checkExpected();
  }
  
  /** A whole number that the interpreter cannot hold does not become a different number. */
  @Test
  public void testWholeNumbersBeyondTheRangeOfInt() {
    final long large = 5_000_000_000L;
    final int min = Integer.MIN_VALUE;
    values.put("order", new Order(OrderStatus.OPEN, "", 'A', 0, large, 0, large));
    values.put("other", Map.of("count", 2.5, "number", min));
    values.put("n", (long) Integer.MAX_VALUE);
    
    checkFails("order.number == 705032704", "The attribute 'number' should be a whole number in"
        + " the range of int, from -2147483648 to 2147483647 but is '5000000000'.");
    checkFails("order.total() == 705032704", "The value 5000000000 is not in the range of int");
    checkFails("n < 3000000000L", "The value 3000000000 is not in the range of int");
    checkFails("other.count == 2", "The attribute 'count' should be a whole number");
    for (String tooLarge : List.of("n + 1", "n * 2", "0 - n - 2", "-other.number", "other.number"
        + " / -1", "(n += 1)")) {
      checkFails(tooLarge + " != 0", "integer overflow");
    }
  }
  
  /* ======================================================================
   * Running the conditions
   * ====================================================================== */
  
  /** Checks that exactly those conditions hold that should hold. */
  protected void checkExpected() {
    final List<String> conditions = List.copyOf(expected.keySet());
    final ProcessInterpreter interpreter = interpreterFor(conditions);
    final ProcessFrame instance = start(interpreter);
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    
    final List<String> running = names(interpreter.getRunning(instance));
    final List<String> wrong = new ArrayList<>();
    for (int i = 0; i < conditions.size(); i++) {
      final String condition = conditions.get(i);
      if (running.contains("T" + i) != expected.get(condition)) {
        wrong.add(condition + " should be " + expected.get(condition));
      }
    }
    assertEquals(List.of(), wrong);
    assertEquals(!expected.containsValue(true), running.contains("Otherwise"));
  }
  
  /** Checks that a condition that the front end accepts cannot be evaluated. */
  protected void checkFails(final String condition, final String reason) {
    final ProcessInterpreter interpreter = interpreterFor(List.of(condition));
    final ProcessFrame instance = start(interpreter);
    
    final List<String> findings = Log.getFindings().stream().map(Finding::getMsg).toList();
    Log.getFindings().clear();
    assertEquals(1, findings.size(), condition + ": " + findings);
    assertTrue(findings.get(0).startsWith("0xWFM9201 Evaluation of an expression failed: ")
        && findings.get(0).contains(reason), condition + ": " + findings);
    assertTrue(interpreter.getRunning(instance).isEmpty(), condition);
  }
  
  protected ProcessInterpreter interpreterFor(final List<String> conditions) {
    final StringBuilder model = new StringBuilder("""
        import de.monticore.bpmn.cds.Shop.*;
        import de.monticore.bpmn.cds.Shop.OrderStatus.*;
        
        process Conditions {
          data a : int;
          data b : int;
          data c : int;
          data x : double;
          data p : boolean;
          data q : boolean;
          data r : boolean;
          data n : long;
          data s : String;
          data order : Order;
          data other : Order;
          data wanted : OrderStatus;
          start event Start;
          split ior Each;
          task Otherwise;
          end event Done;
          Start -> Each;
          Each -> [_] Otherwise -> Done;
        """);
    for (int i = 0; i < conditions.size(); i++) {
      model.append("  task T").append(i).append(";\n  Each -> [").append(conditions.get(i)).append(
          "] T").append(i).append(" -> Done;\n");
    }
    final WorkflowParser parser = WorkflowMill.parser();
    final Optional<ASTWorkflowCompilationUnit> ast;
    try {
      ast = parser.parse_String(model.append("}\n").toString());
    }
    catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    assertTrue(ast.isPresent(), conditions.toString());
    assertFalse(parser.hasErrors(), conditions.toString());
    completeModel(ast.get());
    assertTrue(Log.getFindings().isEmpty(), Log.getFindings().toString());
    return ProcessInterpreterBuilder.buildDefault(ast.get().getWFProcess());
  }
  
  protected ProcessFrame start(final ProcessInterpreter interpreter) {
    final ProcessFrame instance = interpreter.newInstance();
    values.forEach((name, value) -> interpreter.setVariable(instance, variable(interpreter, name),
        MCValueFactory.createMIValueOfNativeObject(value)));
    interpreter.start(instance);
    return instance;
  }
  
}
