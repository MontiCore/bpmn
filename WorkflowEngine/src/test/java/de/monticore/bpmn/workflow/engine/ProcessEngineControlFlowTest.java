/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.BPMNTokenKind;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The constructs of the Workflow language beyond sequences and exclusive gateways: the scenarios of
 * {@code ControlFlowTest} of the existing engine.
 */
public class ProcessEngineControlFlowTest extends AbstractProcessEngineTest {
  
  @Test
  public void testAStartEventInALaneStartsTheProcess() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Leave {
          lane Office {
            start event Requested;
            task Approve {
              boundary event Timeout catch timer [after PT2H];
            }
            task Escalate;
            end event Granted;
            end event Escalated;
            Requested -> Approve -> Granted;
            Timeout -> Escalate -> Escalated;
          }
        }
        """);
    
    BPMNInstance instance = engine.start("Leave");
    // only the start event fired; the boundary event does not wait on its own
    assertEquals(List.of("Approve", "Timeout"), engine.getEnabledSignals(instance.getInstanceId()));
    assertEquals(List.of("Approve"), tokens(instance, BPMNTokenKind.ACTIVITY));
    assertTrue(tokens(instance, BPMNTokenKind.EVENT).isEmpty());
    
    instance = engine.completeTask(instance.getInstanceId(), "Approve");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    assertTrue(deadlines(engine).isEmpty());
  }
  
  @Test
  public void testAStartEventWithATriggerWaitsAndIsAnAlternative() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Intake {
          message letter : String;
          message call : String;
          lane Desk {
            start event ByLetter catch message letter;
            start event ByCall catch message call;
            task Register;
            end event Done;
            ByLetter -> Register;
            ByCall -> Register;
            Register -> Done;
          }
        }
        """);
    
    BPMNInstance instance = engine.start("Intake");
    assertEquals(List.of("ByLetter", "ByCall"), engine.getEnabledSignals(instance.getInstanceId()));
    
    // the first start event that occurs starts the instance, the other one is dropped
    instance = engine.triggerEvent(instance.getInstanceId(), "ByCall");
    assertEquals(List.of("Register"), engine.getEnabledSignals(instance.getInstanceId()));
    
    instance = engine.completeTask(instance.getInstanceId(), "Register");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
  }
  
  protected static final String VALIDATION = """
      process Validation {
        data valid : boolean;
        error invalidInput : String;
      
        start event Submitted;
        subprocess Validate {
          start event Begin;
          task CheckData;
          split xor Result;
          end event Passed;
          end event Invalid throw error invalidInput;
          Begin -> CheckData -> Result;
          Result -> [valid] Passed;
          Result -> [_] Invalid;
          boundary event OnInvalid catch error invalidInput;
        }
        task Persist;
        task Fix;
        end event Accepted;
        end event Rejected;
      
        Submitted -> Validate -> Persist -> Accepted;
        Validate.OnInvalid -> Fix -> Rejected;
      }
      """;
  
  @Test
  public void testASubProcessRunsItsInnerFlowAndCompletesOnItsOwn() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(VALIDATION);
    
    BPMNInstance instance = engine.start("Validation");
    // the inner task is open, the sub-process itself cannot be completed from outside
    assertEquals(List.of("Validate.CheckData"), engine.getOpenActivities(instance.getInstanceId()));
    assertEquals(List.of("Validate", "Validate.CheckData"), tokens(instance,
        BPMNTokenKind.ACTIVITY));
    final String id = instance.getInstanceId();
    assertThrows(ProcessExecutionException.class, () -> engine.completeTask(id, "Validate"));
    
    // a plain name is enough as long as it is unique in the process
    instance = engine.completeTask(id, "CheckData", Map.of("valid", true));
    assertEquals(List.of("Persist"), engine.getEnabledSignals(id));
    assertTrue(trail(engine, id).containsAll(List.of("ACTIVITY_STARTED Validate",
        "EVENT_OCCURRED Validate.Begin", "ACTIVITY_ENDED Validate.CheckData",
        "EVENT_OCCURRED Validate.Passed", "ACTIVITY_ENDED Validate")));
    
    instance = engine.completeTask(id, "Persist");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
  }
  
  @Test
  public void testAnErrorEndEventIsCaughtByTheBoundaryEventOfItsSubProcess() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy(VALIDATION);
    
    BPMNInstance instance = engine.start("Validation");
    instance = engine.completeTask(instance.getInstanceId(), "Validate.CheckData", Map.of("valid",
        false));
    
    // the error interrupted the sub-process and left it via the boundary event
    assertEquals(List.of("Fix"), engine.getEnabledSignals(instance.getInstanceId()));
    final List<String> trail = trail(engine, instance.getInstanceId());
    assertTrue(trail.contains("EVENT_OCCURRED Validate.Invalid"));
    assertTrue(trail.contains("ACTIVITY_CANCELLED Validate"));
    assertTrue(trail.contains("EVENT_OCCURRED Validate.OnInvalid"));
    
    instance = engine.completeTask(instance.getInstanceId(), "Fix");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
  }
  
  @Test
  public void testAnErrorThatNobodyCatchesFailsTheInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Import {
          error broken : String;
          start event Start;
          subprocess Read {
            start event Begin;
            task Parse;
            end event Broken throw error broken;
            Begin -> Parse -> Broken;
          }
          task Store;
          task Watch;
          split and Fork;
          end event Done;
          Start -> Fork;
          Fork -> Read -> Store -> Done;
          Fork -> Watch -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Import");
    instance = engine.completeTask(instance.getInstanceId(), "Parse");
    
    assertEquals(BPMNStatus.FAILED, instance.getStatus());
    assertTrue(instance.getFailure().orElse("").contains("broken"));
    assertTrue(engine.getEnabledSignals(instance.getInstanceId()).isEmpty());
    final List<BPMNLogEntry> log = engine.findInstance(instance.getInstanceId()).orElseThrow()
        .getLog();
    assertEquals(BPMNLogKind.INSTANCE_FAILED, log.get(log.size() - 1).getKind());
    // everything that was still active has been cancelled
    assertTrue(trail(engine, instance.getInstanceId()).contains("ACTIVITY_CANCELLED Watch"));
  }
  
  @Test
  public void testATerminateEventInASubProcessOnlyEndsThatSubProcess() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Search {
          start event Start;
          subprocess Lookup {
            start event Begin;
            split and Both;
            task AskArchive;
            task AskLibrary;
            end event Found terminate;
            Begin -> Both;
            Both -> AskArchive -> Found;
            Both -> AskLibrary -> Found;
          }
          task Report;
          end event Done;
          Start -> Lookup -> Report -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Search");
    assertEquals(List.of("Lookup.AskArchive", "Lookup.AskLibrary"), engine.getOpenActivities(
        instance.getInstanceId()));
    
    // the first answer ends the sub-process, the other request is cancelled
    instance = engine.completeTask(instance.getInstanceId(), "AskLibrary");
    assertEquals(BPMNStatus.ACTIVE, instance.getStatus());
    assertEquals(List.of("Report"), engine.getEnabledSignals(instance.getInstanceId()));
    assertTrue(trail(engine, instance.getInstanceId()).contains(
        "ACTIVITY_CANCELLED Lookup.AskArchive"));
  }
  
  @Test
  public void testAMultiInstanceActivityNeedsOneCompletionPerInstance() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Reviewing {
          data reviewers : int;
          start event Start;
          task Review count [reviewers] parallel;
          end event Done;
          Start -> Review -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Reviewing", Map.of("reviewers", 3));
    instance = engine.completeTask(instance.getInstanceId(), "Review");
    instance = engine.completeTask(instance.getInstanceId(), "Review");
    assertEquals(List.of("Review"), engine.getEnabledSignals(instance.getInstanceId()));
    
    instance = engine.completeTask(instance.getInstanceId(), "Review");
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    
    // without any instance the activity is skipped
    final BPMNInstance none = engine.start("Reviewing", Map.of("reviewers", 0));
    assertEquals(BPMNStatus.COMPLETED, none.getStatus());
  }
  
  @Test
  public void testAnInclusiveMergeWaitsForAllBranchesThatWereTaken() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Extras {
          data express : boolean;
          data fragile : boolean;
          start event Start;
          split ior Choose;
          task BookCourier;
          task AddPadding;
          task Standard;
          merge ior Chosen;
          task HandOver;
          end event Done;
          Start -> Choose;
          Choose -> [express] BookCourier -> Chosen;
          Choose -> [fragile] AddPadding -> Chosen;
          Choose -> [_] Standard -> Chosen;
          Chosen -> HandOver -> Done;
        }
        """);
    
    BPMNInstance both = engine.start("Extras", Map.of("express", true, "fragile", true));
    assertEquals(List.of("BookCourier", "AddPadding"), engine.getEnabledSignals(both
        .getInstanceId()));
    both = engine.completeTask(both.getInstanceId(), "BookCourier");
    // the merge does not pass the first token on, the other branch is still on its way
    assertEquals(List.of("AddPadding"), engine.getEnabledSignals(both.getInstanceId()));
    both = engine.completeTask(both.getInstanceId(), "AddPadding");
    assertEquals(List.of("HandOver"), engine.getEnabledSignals(both.getInstanceId()));
    both = engine.completeTask(both.getInstanceId(), "HandOver");
    assertEquals(BPMNStatus.COMPLETED, both.getStatus());
    assertEquals(1, trail(engine, both.getInstanceId()).stream().filter(
        "ACTIVITY_STARTED HandOver"::equals).count());
    
    // with one branch only there is nothing to wait for
    BPMNInstance one = engine.start("Extras", Map.of("express", false, "fragile", true));
    one = engine.completeTask(one.getInstanceId(), "AddPadding");
    assertEquals(List.of("HandOver"), engine.getEnabledSignals(one.getInstanceId()));
  }
  
  @Test
  public void testTheFirstReceiveTaskAfterAnEventBasedGatewayCancelsTheOthers() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Answer {
          message call : String;
          operation takeCall(in call);
          start event Asked;
          split receive first Wait;
          receive task GetCall {
            webservice = ##unspecified;
            operation = takeCall;
            message = call;
          }
          event TooLate catch timer [after P1D];
          task Note;
          end event Done;
          Asked -> Wait;
          Wait -> GetCall -> Note;
          Wait -> TooLate -> Note;
          Note -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Answer");
    assertEquals(List.of("GetCall", "TooLate"), engine.getEnabledSignals(instance.getInstanceId()));
    
    instance = engine.completeTask(instance.getInstanceId(), "GetCall");
    // the timer is not awaited anymore and has lost its deadline
    assertEquals(List.of("Note"), engine.getEnabledSignals(instance.getInstanceId()));
    assertTrue(deadlines(engine, instance.getInstanceId()).isEmpty());
    
    final BPMNInstance other = engine.start("Answer");
    engine.triggerEvent(other.getInstanceId(), "TooLate");
    assertEquals(List.of("Note"), engine.getEnabledSignals(other.getInstanceId()));
    assertTrue(trail(engine, other.getInstanceId()).contains("ACTIVITY_CANCELLED GetCall"));
  }
  
  @Test
  public void testConditionalFlowsOfAnActivityAreEvaluated() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Delivery {
          data pickedUp : boolean;
          start event Start;
          task Pack;
          task HandOver;
          task Ship;
          end event Done;
          Start -> Pack -> { [pickedUp] HandOver; [_] Ship; } -> Done;
        }
        """);
    
    final BPMNInstance shipped = engine.start("Delivery", Map.of("pickedUp", false));
    engine.completeTask(shipped.getInstanceId(), "Pack");
    assertEquals(List.of("Ship"), engine.getEnabledSignals(shipped.getInstanceId()));
    
    final BPMNInstance collected = engine.start("Delivery", Map.of("pickedUp", true));
    engine.completeTask(collected.getInstanceId(), "Pack");
    assertEquals(List.of("HandOver"), engine.getEnabledSignals(collected.getInstanceId()));
  }
  
  @Test
  public void testSignalCompletesAnActivityOrTriggersAnEvent() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Mixed {
          message go : String;
          start event Start;
          task Prepare;
          event Go catch message go;
          end event Done;
          Start -> Prepare -> Go -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Mixed");
    instance = engine.signal(instance.getInstanceId(), "Prepare", Map.of());
    assertEquals(List.of("Go"), engine.getOpenEvents(instance.getInstanceId()));
    instance = engine.signal(instance.getInstanceId(), "Go", Map.of());
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
  }
  
}
