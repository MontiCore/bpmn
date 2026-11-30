/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.timers.parser;

import de.se_rwth.commons.logging.Log;
import de.se_rwth.commons.logging.LogStub;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import de.monticore.temporal.timetriggerconditions._ast.ASTOnCondition;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._parser.WorkflowParser;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class OnConditionInWorkflowTest {
  
  @BeforeEach
  public void setUp() {
    WorkflowMill.reset();
    WorkflowMill.init();
    LogStub.init();
    Log.enableFailQuick(false);
    Log.getFindings().clear();
  }
  
  @Test
  public void testStructuredOnConditionParsesInWorkflow() throws IOException {
    WorkflowParser parser = WorkflowMill.parser();
    var result = parser.parse(
        "src/test/resources/de/monticore/bpmn/timers/parser/OnWorkflow.wfm");
    
    assertFalse(parser.hasErrors());
    assertTrue(result.isPresent());
    
    List<ASTOnCondition> conditions = new ArrayList<>();
    var traverser = WorkflowMill.inheritanceTraverser();
    traverser.add4TimeTriggerConditions(
        new de.monticore.temporal.timetriggerconditions._visitor.TimeTriggerConditionsVisitor2() {
          
          @Override
          public void visit(ASTOnCondition node) {
            conditions.add(node);
          }
          
        });
    result.get().accept(traverser);
    
    assertEquals(1, conditions.size());
    assertEquals("2026-07-20T12:00:00Z", conditions.getFirst().getIsoDateTime().toRawString());
  }
  
}
