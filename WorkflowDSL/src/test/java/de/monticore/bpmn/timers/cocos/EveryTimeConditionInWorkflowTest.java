/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.timers.cocos;

import org.junit.jupiter.api.Test;
import de.monticore.temporal.timetriggerconditions._cocos.EveryTimeConditionHasValidRepetitions;
import de.monticore.bpmn.workflow._cocos.WorkflowCoCoChecker;

import java.io.IOException;

public class EveryTimeConditionInWorkflowTest extends AbstractWorkflowTimerCoCoTest {
  
  @Test
  public void testPositiveRepetitionsPass() throws IOException {
    checkValid("every 10s 3 times");
  }
  
  @Test
  public void testZeroRepetitionsAreRejected() throws IOException {
    checkInvalid("every 10s 0 times",
        EveryTimeConditionHasValidRepetitions.NON_POSITIVE_REPETITIONS);
  }
  
  @Override
  protected WorkflowCoCoChecker checker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new EveryTimeConditionHasValidRepetitions());
    return checker;
  }
  
}
