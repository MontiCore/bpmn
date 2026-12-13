<!-- (c) https://github.com/MontiCore/monticore -->

# Examples for the Process Engine

Each example is a process model (`.wfm`) that the
[process engine](../src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
executes. The test
[ProcessEngineExamplesTest](../src/test/java/de/monticore/bpmn/workflow/engine/ProcessEngineExamplesTest.java)
plays one or more scenarios per example: it drives one instance of the model
step by step and states what it expects, so a scenario documents the behavior
and checks it at the same time. The scenarios run with every build.

## Running an example

The engine is a library, an application calls it. The scenario `testOrder` of
the example `Order`, for instance, comes down to these calls:

```java
ProcessEngine engine = new ProcessEngine();
engine.deployFile(Path.of("WorkflowEngine/examples/Order.wfm"));

BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
String id = instance.getInstanceId();
engine.getEnabledSignals(id);                    // [Check]
engine.completeTask(id, "Check");
engine.getEnabledSignals(id);                    // [Approve], because amount > 100
instance = engine.completeTask(id, "Approve");
instance.getStatus();                            // COMPLETED
```

The scenarios of the examples run alone with

```
gradle :WorkflowEngine:test --tests "de.monticore.bpmn.workflow.engine.ProcessEngineExamplesTest"
```

## The examples

| Model | Shows | Scenarios |
|---|---|---|
| [Order](Order.wfm) | a decision that depends on data, default flow, values that come with a task | `testOrder`, `testOrderDefault` |
| [Shipment](Shipment.wfm) | parallel split and merge, inclusive split and merge | `testShipment` |
| [Approval](Approval.wfm) | boundary timers: a reminder that does not interrupt, a timeout that does | `testApproval`, `testApprovalInTime` |
| [Offer](Offer.wfm) | event-based gateway: a message races a timer | `testOffer`, `testOfferExpired` |
| [Validation](Validation.wfm) | embedded sub-process, error end event and error boundary event, multi-instance activity | `testValidation`, `testValidationInvalid` |
| [MonthlyTimesheet](MonthlyTimesheet.wfm) | lanes, loops back, a deadline reminder, a message that withdraws a review | `testMonthlyTimesheet`, `testMonthlyTimesheetReminder`, `testMonthlyTimesheetAbsence` |
| [OrderToDeliveryWorkflow](OrderToDeliveryWorkflow.wfm) | the example of the project README: data objects with types of a class diagram, conditions over their attributes | `testOrderToDeliveryWorkflow`, `testOrderToDeliveryWorkflowUnavailable` |
| [Deadlock](Deadlock.wfm) | a model that is not sound: the engine detects that the instance is stuck | `testDeadlock` |

`OrderToDeliveryWorkflow` imports the class diagram
[OrderToDelivery](de/monticore/bpmn/cds/OrderToDelivery.cd). The engine finds
its symbol file via its symbol path
(`engine.withSymbolPath(Path.of("WorkflowEngine/examples"))`). The scenarios
give the objects of its data objects as plain data: a map from the names of the
attributes to their values.

## Time

An example with timers needs a clock that the scenario moves. The scenarios
start on `2026-01-01T08:00:00Z`, and time only passes when a scenario says so:
it sets the clock of the engine (`withClock`) to the due date of the deadline
that is due first and has the engine execute what is due
(`executeDueDeadlines`), until nothing is due anymore in the period that
passes. So a scenario gives the same result on every run.

## Further tests on the examples

`ProcessEngineRandomRunsTest` and `ProcessInterpreterRandomRunsTest` drive the
examples through random runs, see "Tests" in the descriptions of the
[process engine](../src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
and of the
[interpreter](../../WorkflowDSL/src/main/java/de/monticore/bpmn/workflow/interpreter/ProcessInterpreter.md).
