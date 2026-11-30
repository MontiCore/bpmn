/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.cocos;

import de.monticore.bpmn.cocos.activities.*;
import de.monticore.bpmn.cocos.analysis.*;
import de.monticore.bpmn.cocos.events.*;
import de.monticore.bpmn.cocos.events.triggers.*;
import de.monticore.bpmn.cocos.conditions.*;
import de.monticore.bpmn.cocos.flow.*;
import de.monticore.bpmn.cocos.gateways.*;
import de.monticore.bpmn.types3.WorkflowTypeCheck3;
import de.monticore.temporal.timetriggerconditions._cocos.*;
import de.monticore.bpmn.workflow._cocos.*;

/** Factory for CoCo checkers. */
public class WorkflowCoCos {
  
  private WorkflowCoCos() {}
  
  /**
   * Returns the full CoCo checker.
   *
   * <p>Checks basic CoCos, then structural CoCos, then behavioral CoCos
   *
   * @return the CoCo checker
   */
  public static WorkflowCoCoChecker getFullChecker() {
    final WorkflowCoCoChecker checker = getBasicChecker();
    checker.addChecker(getStructuralChecker());
    checker.addChecker(getBehavioralChecker());
    
    return checker;
  }
  
  /**
   * Returns the basic CoCo checker
   *
   * <p>Checks basic (syntax-based) CoCos
   *
   * @return the CoCo checker
   */
  public static WorkflowCoCoChecker getBasicChecker() {
    final WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addChecker(getActivityChecker());
    checker.addChecker(getGatewayChecker());
    checker.addChecker(getEventChecker()); // includes the event trigger checker
    checker.addChecker(getSequenceFlowChecker());
    checker.addChecker(getTypesChecker());
    checker.addChecker(getTimeExpressionsChecker());
    
    return checker;
  }
  
  /**
   * Returns the structural CoCo checker
   *
   * @return the CoCo checker
   */
  public static WorkflowCoCoChecker getStructuralChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    //checker.addCoCo(new ProcessHasNoDisconnectedComponents());
    checker.addCoCo(new ProcessHasNoDeadNodes());
    checker.addCoCo(new ProcessHasNoInfiniteLoop());
    //checker.addCoCo(new ProcessHasNoSyncDeadlock());
    //checker.addCoCo(new ProcessHasNoLackOfSync());
    return checker;
  }
  
  /**
   * Returns the behavioral CoCo checker
   *
   * @return the CoCo checker
   */
  public static WorkflowCoCoChecker getBehavioralChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    // checker.addCoCo(new ProcessNetIsSound());
    return checker;
  }
  
  public static WorkflowCoCoChecker getSequenceFlowChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    //checker.addCoCo(new SequenceFlowDoesNotCrossSubProcessBoundaries());
    checker.addCoCo(new SequenceFlowNodeReferencesExist());
    checker.addCoCo(new BoundaryEventHasNoIncomingFlow());
    checker.addCoCo(new EndEventHasNoOutgoingFlow());
    checker.addCoCo(new EndEventHasOneOrMoreIncomingFlows());
    checker.addCoCo(new IntermediateEventHasOneOrMoreIncomingFlows());
    checker.addCoCo(new IntermediateEventHasOneOrMoreOutgoingFlows());
    checker.addCoCo(new StartEventHasNoIncomingFlow());
    checker.addCoCo(new StartEventHasOneOrMoreOutgoingFlows());
    checker.addCoCo(new SplitGatewayHasAtMostOneIncomingFlow());
    checker.addCoCo(new SplitGatewayHasMultipleOutgoingFlow());
    checker.addCoCo(new MergeGatewayHasAtMostOneOutgoingFlow());
    checker.addCoCo(new MergeGatewayHasMultipleIncomingFlow());
    checker.addCoCo(new DefaultFlowHasValidSource());
    checker.addCoCo(new AtMostOneOutgoingFlowIsDefault());
    checker.addCoCo(new FlowBlockMinTwo());
    return checker;
  }
  
  public static WorkflowCoCoChecker getGatewayChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new EventGatewayDoesNotMixMessageEventsAndReceiveTasks());
    checker.addCoCo(new EventGatewayHasTwoOrMoreOutgoingFlows());
    checker.addCoCo(new EventGatewayIsSplit());
    checker.addCoCo(new EventGatewayOutgoingFlowHasNoCondition());
    checker.addCoCo(new EventGatewayHasValidTarget());
    checker.addCoCo(new EventGatewayTargetHasNoAdditionalIncomingFlow());
    checker.addCoCo(new EventGatewayTargetReceiveTaskHasNoBoundaryEvents());
    checker.addCoCo(new ParallelEventGatewayHasNoIncomingFlow());
    return checker;
  }
  
  public static WorkflowCoCoChecker getActivityChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new CompensationActivityHasNoIncomingOrOutgoingFlow());
    checker.addCoCo(new EventSubProcessHasOnlyOneStartEvent());
    checker.addCoCo(new AdHocSubProcessContainsAtLeastOneActivity());
    checker.addCoCo(new AdHocSubProcessHasNoStartAndEndEvent());
    checker.addCoCo(new LoopCountExpressionReturnsIntegerNumber());
    checker.addCoCo(new TaskTypeAttributesAreSet());
    checker.addCoCo(new AdHocSubProcessHasAdHocCharacteristics());
    return checker;
  }
  
  public static WorkflowCoCoChecker getEventChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new AtLeastOneEndEventIfStartEventIsUsed());
    checker.addCoCo(new AtLeastOneStartEventIfEndEventIsUsed());
    checker.addCoCo(new BoundaryEventIsContainedByActivity());
    checker.addCoCo(new BoundaryEventIsNotThrowing());
    checker.addCoCo(new CompensatedActivityExists());
    checker.addCoCo(new EndEventIsNotCatching());
    checker.addCoCo(new IntermediateEventIsEitherThrowOrCatch());
    checker.addCoCo(new StartEventIsNotThrowing());
    checker.addCoCo(new StartEventOutgoingFlowHasNoCondition());
    checker.addChecker(getEventTriggerChecker());
    return checker;
  }
  
  public static WorkflowCoCoChecker getEventTriggerChecker() {
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(
        (WorkflowASTWFSubProcessCoCo) new CancelIntermediateEventIsAttachedToTransaction());
    checker.addCoCo((WorkflowASTWFSubProcessCoCo) new CancelEndEventIsContainedWithinTransaction());
    checker.addCoCo(new StartEventTopLevelProcessHasValidTrigger());
    checker.addCoCo(new StartEventSubProcessHasValidTrigger());
    checker.addCoCo(new IntermediateCatchEventHasValidTrigger());
    checker.addCoCo(new IntermediateThrowEventHasValidTrigger());
    checker.addCoCo(new BoundaryEventHasValidTrigger());
    checker.addCoCo(new EndEventHasValidTrigger());
    checker.addCoCo(new NonInterruptingEventHasValidTrigger());
    checker.addCoCo(
        (WorkflowASTWFSubProcessCoCo) new NonInterruptingEventIsSubProcessStartOrBoundary());
    checker.addCoCo(new CompensateCatchEventIsNotPartOfNormalFlow());
    checker.addCoCo(new EventTriggerNotificationExists());
    return checker;
  }
  
  public static WorkflowCoCoChecker getTimeExpressionsChecker() {
    WorkflowTypeCheck3.init();
    final WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new AfterConditionHasValidDuration());
    checker.addCoCo(new AfterConditionHasValidPeriod());
    checker.addCoCo(new OnConditionHasValidValue());
    checker.addCoCo(new EveryTimeConditionHasValidRepetitions());
    checker.addCoCo(new CronScheduleIsValid());
    WorkflowTimerPlacementIsSupported placement = new WorkflowTimerPlacementIsSupported();
    checker.addCoCo((WorkflowASTWFEventCoCo) placement);
    checker.addCoCo((WorkflowASTWFProcessCoCo) placement);
    checker.addCoCo((WorkflowASTWFLaneCoCo) placement);
    checker.addCoCo((WorkflowASTWFTaskCoCo) placement);
    checker.addCoCo((WorkflowASTWFSubProcessCoCo) placement);
    checker.addCoCo((WorkflowASTWFCallActivityCoCo) placement);
    
    return checker;
  }
  
  public static WorkflowCoCoChecker getTypesChecker() {
    WorkflowTypeCheck3.init();
    WorkflowCoCoChecker checker = new WorkflowCoCoChecker();
    checker.addCoCo(new CompletionConditionIsBoolean());
    checker.addCoCo(new StandardLoopConditionIsBoolean());
    checker.addCoCo(new MILoopCompletionConditionIsBoolean());
    checker.addCoCo(new ComplexConditionOfImplicitEventBehaviorIsBoolean());
    checker.addCoCo(new LoopCardinalityExpressionIsBoolean());
    checker.addCoCo(new GuardOfComplexGatewayIsBoolean());
    checker.addCoCo(new ExpressionOfEventTriggerConditionalIsBoolean());
    checker.addCoCo(new FlowConditionIsBoolean());
    
    checker.addCoCo(new CalledElementDoesExist());
    //checker.addChecker(OCLCoCos.createChecker());
    
    return checker;
  }
  
}
