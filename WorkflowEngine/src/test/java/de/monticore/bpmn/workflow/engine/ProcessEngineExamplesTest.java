/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import de.monticore.bpmn.workflow.engine.state.BPMNDeadline;
import de.monticore.bpmn.workflow.engine.state.BPMNDefinition;
import de.monticore.bpmn.workflow.engine.state.BPMNInstance;
import de.monticore.bpmn.workflow.engine.state.BPMNLogEntry;
import de.monticore.bpmn.workflow.engine.state.BPMNLogKind;
import de.monticore.bpmn.workflow.engine.state.BPMNStatus;
import de.monticore.bpmn.workflow.engine.state.InMemoryBPMNStateStore;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The examples in the folder {@code examples} as tests of the engine. The existing engine runs
 * them with scripts ({@code Order.script}, {@code Order.default.script}, ...) that a runner reads;
 * this engine has neither. Every test here is one of those scenarios, step by step and with the
 * same expectations, written in Java. The models are read from the folder {@code examples}; they
 * are the ones the existing engine runs.
 *
 * <p>As with the runner, the clock of an example starts on 2026-01-01 at 08:00 UTC, time passes
 * only when the scenario says so, and the timers that become due meanwhile occur one after the
 * other at their due dates.
 */
public class ProcessEngineExamplesTest extends AbstractProcessEngineTest {
  
  protected static final Path EXAMPLES = Path.of("examples");
  
  /** When an example starts. */
  protected static final Instant START = Instant.parse("2026-01-01T08:00:00Z");
  
  /* ======================================================================
   * Approval
   * ====================================================================== */
  
  /** {@code Approval.script}: the reminder occurs once, then the timeout cancels the approval. */
  @Test
  public void testApproval() {
    final Example example = new Example("Approval");
    example.start();
    example.expectOpen("Approve", "Reminder", "Timeout");
    // after one day the reminder occurs once; the approval stays open
    example.letTimePass(Duration.ofDays(1));
    // the reminder was a one-off timer, but its event stays open as long as the approval runs
    example.expectOpen("Approve", "Reminder", "SendReminder", "Timeout");
    example.complete("SendReminder");
    // two more days later the timeout cancels the approval
    example.letTimePass(Duration.ofDays(2));
    example.expectOpen("Escalate");
    example.complete("Escalate");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /** {@code Approval.intime.script}: the approval is given in time, both timers are dropped. */
  @Test
  public void testApprovalInTime() {
    final Example example = new Example("Approval");
    example.start();
    example.letTimePass(Duration.ofHours(4));
    example.complete("Approve");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * Deadlock
   * ====================================================================== */
  
  /** {@code Deadlock.script}: the instance cannot continue and is marked as failed. */
  @Test
  public void testDeadlock() {
    final Example example = new Example("Deadlock");
    example.set("fast", true);
    example.start();
    example.complete("A");
    example.expectStatus(BPMNStatus.FAILED);
  }
  
  /* ======================================================================
   * MonthlyTimesheet
   * ====================================================================== */
  
  /**
   * {@code MonthlyTimesheet.script}: the regular case: submitted in time, no violations, released
   * by the reviewer.
   */
  @Test
  public void testMonthlyTimesheet() {
    final Example example = new Example("MonthlyTimesheet");
    example.start();
    example.expectOpen("RecordHours", "SubmissionDeadline");
    example.complete("RecordHours");
    example.complete("SubmitTimesheet");
    example.complete("CheckWorkingTime", Map.of("hasViolations", false));
    example.complete("RegisterSubmission");
    example.complete("AnnounceSubmission");
    example.expectOpen("Review", "AbsenceEntered");
    example.complete("Review", Map.of("correct", true));
    example.complete("Release");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /**
   * {@code MonthlyTimesheet.absence.script}: an absence is entered during the review: the review
   * is withdrawn and recording starts again.
   */
  @Test
  public void testMonthlyTimesheetAbsence() {
    final Example example = new Example("MonthlyTimesheet");
    example.start();
    example.complete("RecordHours");
    example.complete("SubmitTimesheet");
    example.complete("CheckWorkingTime", Map.of("hasViolations", false));
    example.complete("RegisterSubmission");
    example.complete("AnnounceSubmission");
    example.trigger("AbsenceEntered");
    example.expectOpen("ResetAfterAbsence");
    example.complete("ResetAfterAbsence");
    example.complete("AnnounceReset");
    // second round; the deadline timer runs anew for the new recording
    example.expectOpen("RecordHours", "SubmissionDeadline");
    example.complete("RecordHours");
    example.complete("SubmitTimesheet");
    example.complete("CheckWorkingTime", Map.of("hasViolations", false));
    example.complete("RegisterSubmission");
    example.complete("AnnounceSubmission");
    example.complete("Review", Map.of("correct", true));
    example.complete("Release");
    example.expectStatus(BPMNStatus.COMPLETED);
    // the script ends with the command that prints the history; here the log is read instead
    final List<BPMNLogEntry> log = example.log();
    assertEquals(BPMNLogKind.INSTANCE_STARTED, log.get(0).getKind());
    assertEquals(BPMNLogKind.INSTANCE_COMPLETED, log.get(log.size() - 1).getKind());
    assertEquals(List.of("AbsenceEntered"), log.stream().filter(entry -> entry.getKind()
        == BPMNLogKind.EVENT_OCCURRED && entry.getElement().equals("AbsenceEntered")).map(
            BPMNLogEntry::getElement).collect(Collectors.toList()));
    assertEquals(2, log.stream().filter(entry -> entry.getKind() == BPMNLogKind.ACTIVITY_ENDED
        && entry.getElement().equals("RecordHours")).count());
  }
  
  /**
   * {@code MonthlyTimesheet.reminder.script}: the employee is late: the reminder is sent once,
   * recording stays possible.
   */
  @Test
  public void testMonthlyTimesheetReminder() {
    final Example example = new Example("MonthlyTimesheet");
    example.start();
    example.letTimePass(Duration.ofDays(14));
    example.expectOpen("RecordHours", "SendReminder", "SubmissionDeadline");
    example.complete("SendReminder");
    // another two weeks later nothing happens, the reminder was a one-off
    example.letTimePass(Duration.ofDays(14));
    example.expectOpen("RecordHours", "SubmissionDeadline");
    example.complete("RecordHours");
    example.complete("SubmitTimesheet");
    example.complete("CheckWorkingTime", Map.of("hasViolations", false));
    example.complete("RegisterSubmission");
    example.complete("AnnounceSubmission");
    example.complete("Review", Map.of("correct", true));
    example.complete("Release");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * Offer
   * ====================================================================== */
  
  /** {@code Offer.script}: the payment arrives in time, so the timer is dropped. */
  @Test
  public void testOffer() {
    final Example example = new Example("Offer");
    example.start();
    example.expectOpen("Paid", "Expired");
    // the payment arrives in time, so the timer is dropped
    example.letTimePass(Duration.ofDays(2));
    example.trigger("Paid");
    example.expectOpen("Ship");
    example.complete("Ship");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /** {@code Offer.expired.script}: nobody pays: after seven days the timer wins the race. */
  @Test
  public void testOfferExpired() {
    final Example example = new Example("Offer");
    example.start();
    example.letTimePass(Duration.ofDays(7));
    example.expectOpen("Cancel");
    example.complete("Cancel");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * Order
   * ====================================================================== */
  
  /** {@code Order.script}: the order is above 100, so the conditional branch is taken. */
  @Test
  public void testOrder() {
    final Example example = new Example("Order");
    example.set("amount", 150);
    example.start();
    example.expectOpen("Check");
    example.complete("Check");
    example.expectOpen("Approve");
    example.complete("Approve");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /**
   * {@code Order.default.script}: the amount is set when the check is completed; 20 takes the
   * default branch.
   */
  @Test
  public void testOrderDefault() {
    final Example example = new Example("Order");
    example.start();
    example.complete("Check", Map.of("amount", 20));
    example.expectOpen("Reject");
    example.expectVariable("amount", 20);
    example.complete("Reject");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * OrderToDeliveryWorkflow
   * ====================================================================== */
  
  /**
   * {@code OrderToDeliveryWorkflow.script}: the example of the README. Its data objects have types
   * of a class diagram; here their objects are given as plain data. The conditions of the process
   * read their attributes.
   */
  @Test
  public void testOrderToDeliveryWorkflow() {
    final Example example = new Example("OrderToDeliveryWorkflow");
    example.set("order", data("orderID", "O-1", "customerID", "C-7", "numberOfOrderedProducts", 2L,
        "totalCost", 99.5));
    example.set("checker", data("allProductsAvailable", true));
    example.set("agreement", data("customerID", "C-7", "isOrderPickedUp", false));
    example.start();
    example.expectOpen("ProcessOrder");
    example.complete("ProcessOrder");
    // one instance of the check per ordered product
    example.complete("CheckProductAvailability");
    example.expectOpen("CheckProductAvailability");
    example.complete("CheckProductAvailability");
    // all products are available
    example.expectOpen("PrepareAndPackProducts");
    example.complete("PrepareAndPackProducts");
    // the customer does not pick the order up, so the sub-process ShipOrder runs
    example.expectOpen("ShipOrder.SecurePackageWithTape");
    example.complete("SecurePackageWithTape");
    example.complete("SelectShippingCarrier");
    example.complete("PrintShippingLabel");
    example.complete("AttachLabelToPacket");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /**
   * {@code OrderToDeliveryWorkflow.unavailable.script}: a product is not available: the order is
   * cancelled.
   */
  @Test
  public void testOrderToDeliveryWorkflowUnavailable() {
    final Example example = new Example("OrderToDeliveryWorkflow");
    example.set("order", data("orderID", "O-2", "customerID", "C-7", "numberOfOrderedProducts",
        1L));
    example.set("checker", data("allProductsAvailable", false));
    example.set("agreement", data("customerID", "C-7", "isOrderPickedUp", false));
    example.start();
    example.complete("ProcessOrder");
    example.complete("CheckProductAvailability");
    example.expectOpen("SendCancellationMessage");
    example.complete("SendCancellationMessage");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * Shipment
   * ====================================================================== */
  
  /** {@code Shipment.script}: a parallel split and an inclusive split with both extras chosen. */
  @Test
  public void testShipment() {
    final Example example = new Example("Shipment");
    example.set("express", true);
    example.set("fragile", true);
    example.start();
    // both branches of the parallel split are open at the same time
    example.expectOpen("Pack", "Invoice");
    example.complete("Invoice");
    example.expectOpen("Pack");
    example.complete("Pack");
    // both extras were chosen, the default branch was not
    example.expectOpen("BookCourier", "AddPadding");
    example.complete("BookCourier");
    // the inclusive merge still waits for the other extra
    example.expectOpen("AddPadding");
    example.complete("AddPadding");
    example.expectOpen("HandOver");
    example.complete("HandOver");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * Validation
   * ====================================================================== */
  
  /** {@code Validation.script}: a sub-process that ends on its own, and a review done twice. */
  @Test
  public void testValidation() {
    final Example example = new Example("Validation");
    example.start();
    // the sub-process runs its inner flow; it cannot be completed from outside
    example.expectOpen("Validate.CheckData", "Validate.OnInvalid");
    example.complete("CheckData", Map.of("valid", true));
    // the sub-process ended on its own; the review needs two completions
    example.expectOpen("Review");
    example.complete("Review");
    example.expectOpen("Review");
    example.complete("Review");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /**
   * {@code Validation.invalid.script}: the data is invalid: the error leaves the sub-process via
   * its boundary event.
   */
  @Test
  public void testValidationInvalid() {
    final Example example = new Example("Validation");
    example.start();
    example.complete("CheckData", Map.of("valid", false));
    example.expectOpen("Fix");
    example.complete("Fix");
    example.expectStatus(BPMNStatus.COMPLETED);
  }
  
  /* ======================================================================
   * What an example does
   * ====================================================================== */
  
  /**
   * @param content names and values in turns
   * @return an object as plain data, as the scripts give it: a map from the names of the
   * attributes to their values, whole numbers as {@code Long}
   */
  protected static Map<String, Object> data(final Object... content) {
    final Map<String, Object> data = new LinkedHashMap<>();
    for (int i = 0; i < content.length; i += 2) {
      data.put((String) content[i], content[i + 1]);
    }
    return data;
  }
  
  /**
   * One run of an example: an engine with the model of the example deployed, a clock that the
   * scenario moves, and at most one instance. Every step fails the test if the engine refuses it.
   */
  protected class Example {
    
    protected final MovableClock clock = new MovableClock(START);
    
    protected final ProcessEngine engine = new ProcessEngine(new ProcessModelLoader(),
        new InMemoryBPMNStateStore(), new TimerCalculator(ZoneOffset.UTC)).withClock(clock)
        .withSymbolPath(EXAMPLES);
    
    protected final BPMNDefinition definition;
    
    /** The values the instance starts with. */
    protected final Map<String, Object> initialValues = new LinkedHashMap<>();
    
    protected String instanceId;
    
    /** @param model the name of the model in the folder of the examples */
    protected Example(final String model) {
      definition = engine.deployFile(EXAMPLES.resolve(model + ".wfm"));
      assertEquals(model, definition.getProcessName());
      assertEquals(1, definition.getVersion());
    }
    
    /** Gives a data object a value: before the start for the start, afterwards right away. */
    protected void set(final String name, final Object value) {
      if (instanceId == null) {
        initialValues.put(name, value);
      }
      else {
        engine.setVariables(instanceId, Map.of(name, value));
      }
      noErrors();
    }
    
    protected void start() {
      assertTrue(instanceId == null, "the example has been started already");
      instanceId = engine.start(definition.getProcessName(), initialValues).getInstanceId();
      noErrors();
    }
    
    protected void complete(final String activity) {
      complete(activity, Map.of());
    }
    
    protected void complete(final String activity, final Map<String, Object> values) {
      engine.completeTask(instanceId, activity, values);
      noErrors();
    }
    
    protected void trigger(final String event) {
      engine.triggerEvent(instanceId, event, Map.of());
      noErrors();
    }
    
    /**
     * Lets time pass and executes the timers that become due, one after the other: the clock is
     * set to the due date of the deadline that is due first, the engine executes what is due, and
     * so on until no deadline is due until the end of the period. A deadline that is due and
     * cannot be executed fails the example.
     */
    protected void letTimePass(final Duration period) {
      final Instant target = clock.now.plus(period);
      Optional<BPMNDeadline> next = nextDeadline(target);
      while (next.isPresent()) {
        clock.now = StateTime.toInstant(next.get().getDueAt());
        final List<BPMNInstance> executed = engine.executeDueDeadlines(clock.now);
        if (executed.isEmpty()) {
          final String event = next.get().getEvent();
          fail("The timer '" + event + "' could not occur: " + instance().getDeadlines().stream()
              .filter(deadline -> deadline.getEvent().equals(event)).findFirst().flatMap(
                  BPMNDeadline::getFailure).orElse("unknown reason"));
        }
        noErrors();
        next = nextDeadline(target);
      }
      clock.now = target;
    }
    
    /** @return the executable deadline of the instance that is due first, if it is due by then */
    protected Optional<BPMNDeadline> nextDeadline(final Instant until) {
      return instance().getDeadlines().stream().filter(deadline -> deadline.isExecutable()
          && !StateTime.toInstant(deadline.getDueAt()).isAfter(until)).min(Comparator.comparing(
              BPMNDeadline::getDueAt));
    }
    
    /** Expects exactly these activities and events to be open, in whatever order. */
    protected void expectOpen(final String... names) {
      assertEquals(new TreeSet<>(Set.of(names)), new TreeSet<>(engine.getEnabledSignals(
          instanceId)));
      noErrors();
    }
    
    protected void expectStatus(final BPMNStatus status) {
      assertEquals(status, instance().getStatus(), instance().getFailure().orElse(""));
    }
    
    /** Expects a data object to have a value that reads like the given one. */
    protected void expectVariable(final String name, final Object value) {
      assertEquals(String.valueOf(value), String.valueOf(engine.getVariables(instanceId).get(
          name)));
      noErrors();
    }
    
    /** @return the log of the instance in the order of its entries */
    protected List<BPMNLogEntry> log() {
      final List<BPMNLogEntry> log = new ArrayList<>(instance().getLog());
      log.sort(Comparator.comparingInt(BPMNLogEntry::getNumber));
      return log;
    }
    
    protected BPMNInstance instance() {
      return engine.findInstance(instanceId).orElseThrow();
    }
    
    /** A step of an example leaves no error behind. */
    protected void noErrors() {
      assertFalse(Log.getFindings().stream().anyMatch(Finding::isError), Log.getFindings()
          .toString());
    }
    
  }
  
}
