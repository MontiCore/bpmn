/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.timers.cocos;

import de.monticore.bpmn.cocos.WorkflowCoCos;
import de.monticore.bpmn.workflow._cocos.WorkflowCoCoChecker;
import de.monticore.temporal.timetriggerconditions._cocos.AfterConditionHasValidDuration;
import org.junit.jupiter.api.Test;
import java.io.IOException;

/** Ensures the standard BPMN validation pipeline checks shared timer conditions. */
public class WorkflowTimerCheckerIntegrationTest extends AbstractWorkflowTimerCoCoTest {
  @Test
  public void testBasicCheckerRejectsInvalidDuration() throws IOException {
    checkInvalid("after 10m", AfterConditionHasValidDuration.UNSUPPORTED_UNIT);
  }

  @Test
  public void testBasicCheckerAcceptsOneShotTimer() throws IOException {
    checkValid("after PT10S");
  }

  @Override
  protected WorkflowCoCoChecker checker() {
    return WorkflowCoCos.getBasicChecker();
  }

  @Override
  protected de.monticore.bpmn.workflow._ast.ASTWorkflowCompilationUnit parse(String model)
      throws IOException {
    var ast = super.parse(model);
    de.monticore.bpmn.workflow.WorkflowMill.scopesGenitorDelegator().createFromAST(ast);
    new de.monticore.bpmn.trafos.AddNameToInlineFlowNodes().transform(ast);
    new de.monticore.bpmn.trafos.AddSequenceFlowToFlowNodes().transform(ast);
    return ast;
  }
}
