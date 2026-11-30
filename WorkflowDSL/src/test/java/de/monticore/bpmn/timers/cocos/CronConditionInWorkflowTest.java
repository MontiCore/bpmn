/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.timers.cocos;

import org.junit.jupiter.api.Test;
import de.monticore.temporal.timetriggerconditions._cocos.CronScheduleIsValid;
import de.monticore.bpmn.workflow._cocos.WorkflowCoCoChecker;

import java.io.IOException;

public class CronConditionInWorkflowTest extends AbstractWorkflowTimerCoCoTest {
  
  @Test
  public void testValidCronConditionPasses() throws IOException {
    checkValid("cron [*/15 9 * JAN-MAR MON-FRI]");
  }
  
  @Test
  public void testInvalidCronConditionIsRejected() throws IOException {
    checkInvalid("cron [60 3 * * 1-5]", CronScheduleIsValid.INVALID_FIELD_VALUE);
  }
  
  @Test
  public void testInvalidStepIsRejected() throws IOException {
    checkInvalid("cron [*/0 * * * *]", CronScheduleIsValid.INVALID_STEP);
  }
  
  @Test
  public void testCalendarImpossibleScheduleProducesWarning() throws IOException {
    checkWarning("cron [0 0 31 2 *]", CronScheduleIsValid.IMPOSSIBLE_DATE);
  }
  
  @Override
  protected WorkflowCoCoChecker checker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new CronScheduleIsValid());
    return checker;
  }
  
}
