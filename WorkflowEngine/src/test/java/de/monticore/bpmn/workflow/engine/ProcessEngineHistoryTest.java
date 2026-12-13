/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * The log of an instance records every execution of an activity. The scenarios of {@code
 * HistoryTest} of the existing engine; its history log is the log of the instance here.
 */
public class ProcessEngineHistoryTest extends AbstractProcessEngineTest {
  
  protected long count(final List<String> trail, final String entry) {
    return trail.stream().filter(entry::equals).count();
  }
  
  @Test
  public void testEveryIterationOfALoopIsRecorded() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Polishing {
          data shiny : boolean;
          start event Start;
          task Polish until [shiny] max 5;
          end event Done;
          Start -> Polish -> Done;
        }
        """);
    
    BPMNInstance instance = engine.start("Polishing", Map.of("shiny", false));
    instance = engine.completeTask(instance.getInstanceId(), "Polish");
    instance = engine.completeTask(instance.getInstanceId(), "Polish");
    instance = engine.completeTask(instance.getInstanceId(), "Polish", Map.of("shiny", true));
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    
    final List<String> trail = trail(engine, instance.getInstanceId());
    assertEquals(3, count(trail, "ACTIVITY_STARTED Polish"));
    assertEquals(3, count(trail, "ACTIVITY_ENDED Polish"));
  }
  
  @Test
  public void testAnActivityThatIsReachedAgainInTheSameStepIsRecordedAgain() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Retry {
          data ok : boolean;
          start event Start;
          task Try;
          split xor Ok;
          end event Done;
          Start -> Try -> Ok;
          Ok -> [ok] Done;
          Ok -> [_] Try;
        }
        """);
    
    BPMNInstance instance = engine.start("Retry");
    instance = engine.completeTask(instance.getInstanceId(), "Try", Map.of("ok", false));
    instance = engine.completeTask(instance.getInstanceId(), "Try", Map.of("ok", true));
    assertEquals(BPMNStatus.COMPLETED, instance.getStatus());
    
    // the existing engine calls the kind EVENT_THROWN; the class diagram calls it EVENT_OCCURRED
    assertEquals(List.of("INSTANCE_STARTED ", "EVENT_OCCURRED Start", "ACTIVITY_STARTED Try",
        "ACTIVITY_ENDED Try", "ACTIVITY_STARTED Try", "ACTIVITY_ENDED Try", "EVENT_OCCURRED Done",
        "INSTANCE_COMPLETED "), trail(engine, instance.getInstanceId()));
  }
  
  @Test
  public void testAnInterruptedActivityIsRecordedAsCancelled() {
    final ProcessEngine engine = new ProcessEngine();
    engine.deploy("""
        process Stop {
          message stop : String;
          start event Start;
          split and Fork;
          task Work {
            boundary event Stopped catch message stop;
          }
          task Watch;
          end event Done;
          end event Killed terminate;
          Start -> Fork;
          Fork -> Work -> Done;
          Fork -> Watch -> Done;
          Stopped -> Killed;
        }
        """);
    
    BPMNInstance instance = engine.start("Stop");
    instance = engine.triggerEvent(instance.getInstanceId(), "Stopped");
    assertEquals(BPMNStatus.TERMINATED, instance.getStatus());
    
    final List<String> trail = trail(engine, instance.getInstanceId());
    assertTrue(trail.contains("ACTIVITY_CANCELLED Work"));
    assertTrue(trail.contains("ACTIVITY_CANCELLED Watch"));
    assertEquals("INSTANCE_TERMINATED ", trail.get(trail.size() - 1));
    assertEquals(0, count(trail, "ACTIVITY_ENDED Work"));
  }
  
  /**
   * Replaces {@code testTheHistoryCanBeReadWhileItIsWritten}: there is no history log of its own
   * anymore, the log is a part of the instance and the store holds it. So the store is read while
   * instances with growing logs are saved to it. The same number of events is written; a new
   * instance begins with every tenth event, so that the store gets new instances all the time and
   * not only at the beginning.
   */
  @Test
  public void testTheLogCanBeReadWhileItIsWritten() throws InterruptedException {
    final InMemoryBPMNStateStore store = new InMemoryBPMNStateStore();
    final BPMNDefinition definition = new BPMNDefinition("Work", 1, "", utc(Instant.EPOCH));
    store.saveDefinition(definition);
    final int events = 20000;
    final int eventsPerInstance = 10;
    final AtomicInteger written = new AtomicInteger();
    final Thread writer = new Thread(() -> {
      BPMNInstance instance = null;
      for (int i = 0; i < events; i++) {
        if (i % eventsPerInstance == 0) {
          instance = new BPMNInstance("instance" + i / eventsPerInstance, definition,
              BPMNStatus.ACTIVE, utc(Instant.EPOCH));
        }
        instance.getLog().add(new BPMNLogEntry(i % eventsPerInstance + 1,
            BPMNLogKind.ACTIVITY_STARTED, "Work", "", utc(Instant.EPOCH)));
        store.saveInstance(instance);
        written.incrementAndGet();
      }
    });
    
    writer.start();
    final List<RuntimeException> failures = new ArrayList<>();
    int read = 0;
    while (writer.isAlive() && failures.isEmpty()) {
      // reading again at once would keep the writer waiting for the lock
      if (written.get() < read + 100) {
        Thread.yield();
        continue;
      }
      read = written.get();
      try {
        store.findInstance("instance1").ifPresent(instance -> trail(instance));
        store.findInstances().forEach(instance -> trail(instance));
      }
      catch (RuntimeException e) {
        failures.add(e);
      }
    }
    writer.join();
    
    assertTrue(failures.isEmpty(), "Reading the log failed: " + failures);
    assertEquals(events / eventsPerInstance, store.findInstances().size());
    assertEquals(events, store.findInstances().stream().mapToInt(instance -> instance.getLog()
        .size()).sum());
  }
  
}
