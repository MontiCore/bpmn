/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.timers.parser;

import de.monticore.temporal.isotemporals._ast.ASTFullPeriod;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Timeout;
import de.monticore.temporal.timetriggerconditions._ast.ASTAfterCondition;
import de.monticore.temporal.timetriggerconditions._ast.ASTEveryTimeCondition;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._parser.WorkflowParser;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class WorkflowTimerParserTest {
  
  @BeforeEach
  public void setUp() {
    de.se_rwth.commons.logging.LogStub.init();
    de.se_rwth.commons.logging.Log.enableFailQuick(false);
    WorkflowMill.reset();
    WorkflowMill.init();
  }
  
  @Test
  public void testAfterTimerWorkflowParses() throws IOException {
    WorkflowParser parser = WorkflowMill.parser();
    var result = parser.parse(
        "src/test/resources/de/monticore/bpmn/timers/parser/AfterTimerWorkflow.wfm");
    
    assertFalse(parser.hasErrors());
    assertTrue(result.isPresent());
    
    List<ASTAfterCondition> conditions = new ArrayList<>();
    var traverser = WorkflowMill.inheritanceTraverser();
    traverser.add4TimeTriggerConditions(
        new de.monticore.temporal.timetriggerconditions._visitor.TimeTriggerConditionsVisitor2() {
          
          @Override
          public void visit(ASTAfterCondition node) {
            if (node.isPresentDuration()) {
              conditions.add(node);
            }
          }
          
        });
    result.get().accept(traverser);
    
    assertEquals(1, conditions.size());
  }
  
  @Test
  @Timeout(5)
  public void testIsoTimerWorkflowUsesStructuredPeriod() throws IOException {
    WorkflowParser parser = WorkflowMill.parser();
    var result = parser.parse(
        "src/test/resources/de/monticore/bpmn/timers/parser/TimerWorkflow.wfm");
    
    assertFalse(parser.hasErrors());
    assertTrue(result.isPresent());
    
    List<ASTAfterCondition> conditions = new ArrayList<>();
    var traverser = WorkflowMill.inheritanceTraverser();
    traverser.add4TimeTriggerConditions(
        new de.monticore.temporal.timetriggerconditions._visitor.TimeTriggerConditionsVisitor2() {
          
          @Override
          public void visit(ASTAfterCondition node) {
            if (node.isPresentPeriod()) {
              conditions.add(node);
            }
          }
          
        });
    result.get().accept(traverser);
    
    assertEquals(1, conditions.size());
    ASTFullPeriod period = assertInstanceOf(ASTFullPeriod.class, conditions.get(0).getPeriod());
    assertTrue(period.isPresentSeconds());
    assertEquals(10, period.getSeconds());
  }
  
  @ParameterizedTest(name = "malformed after in a workflow: {0}")
  @ValueSource(strings = { "after P1W2D", "after -PT1S", "after PX", "after foo" })
  public void testMalformedIsoPeriodsAreRejected(String condition) throws IOException {
    WorkflowParser parser = WorkflowMill.parser();
    var result = parser.parse_StringWorkflowCompilationUnit(workflow(condition));
    
    assertTrue(parser.hasErrors() || result.isEmpty(), condition);
  }
  
  @ParameterizedTest(name = "recurring condition in a workflow: {0}")
  @ValueSource(strings = { "every 10s", "every 5min 3 times", "from 2026-07-20T12:00:00Z every 10s",
      "from 2026-07-20T12:00:00+02:00 every 10s 5 times" })
  public void testEveryTimeConditionParsesInWorkflow(String condition) throws IOException {
    WorkflowParser parser = WorkflowMill.parser();
    var result = parser.parse_StringWorkflowCompilationUnit(workflow(condition));
    
    assertFalse(parser.hasErrors(), condition);
    assertTrue(result.isPresent(), condition);
    
    List<ASTEveryTimeCondition> conditions = new ArrayList<>();
    var traverser = WorkflowMill.inheritanceTraverser();
    traverser.add4TimeTriggerConditions(
        new de.monticore.temporal.timetriggerconditions._visitor.TimeTriggerConditionsVisitor2() {
          
          @Override
          public void visit(ASTEveryTimeCondition node) {
            conditions.add(node);
          }
          
        });
    result.get().accept(traverser);
    
    assertEquals(1, conditions.size(), condition);
  }
  
  @ParameterizedTest
  @ValueSource(strings = { "after PT10S", "after P3M", "after 10s",
      "on 2026-07-20", "on 12:00:00-05:30", "on 2026-07-20T12:00:00Z",
      "every 5min 3 times", "from 2026-07-20T12:00:00Z every 10s 5 times",
      "cron [*/15 9 * * MON-FRI]" })
  public void testTimerPrettyPrintRoundTrip(String condition) throws IOException {
    var parser = WorkflowMill.parser();
    var original = parser.parse_StringWorkflowCompilationUnit(workflow(condition)
        .replace("start event Start;", "start event Start catch;")
        .replace("end event Done;", "end event Done throw;")).orElseThrow();
    assertFalse(parser.hasErrors());
    String printed = WorkflowMill.prettyPrint(original, false);
    var result = parser.parse_StringWorkflowCompilationUnit(printed);
    assertTrue(result.isPresent(), printed);
    var reparsed = result.orElseThrow();
    assertFalse(parser.hasErrors());
    assertTrue(original.deepEquals(reparsed), printed);
  }

  protected String workflow(String condition) {
    return """
        process TimerWorkflow {
          start event Start;
          event Timeout catch timer [%s];
          end event Done;
        
          Start -> Timeout -> Done;
        }
        """.formatted(condition);
  }
  
}
