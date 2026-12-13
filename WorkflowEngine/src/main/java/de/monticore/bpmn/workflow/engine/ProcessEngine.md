<!-- (c) https://github.com/MontiCore/monticore -->

# Process Engine

<!-- Alpha-version: This is intended to become a stable part of the BPMN project. -->

The process engine executes models of the
[Workflow language](../../../../../../../../../WorkflowDSL/src/main/grammars/de/monticore/bpmn/Workflow.mc4)
inside the application that embeds it. A deployed model can be instantiated,
and every instance is driven forward by the application: it completes tasks,
triggers events and says when time has passed.

The engine does not execute the model itself, it delegates that to the
[ProcessInterpreter](../../../../../../../../../WorkflowDSL/src/main/java/de/monticore/bpmn/workflow/interpreter/ProcessInterpreter.md),
the interpreter of the language on the MontiCore interpreter framework. The
interpreter knows BPMN semantics and holds the state of an instance in a frame
in memory. The engine adds what is needed to run many instances over a long
time: deployment, versioning, durable state, deadlines, a log, and tasks that
the application lets the engine perform.

Everything the engine remembers is an object of one class diagram,
[BPMNState](../../../../../../resources/de/monticore/bpmn/workflow/engine/state/BPMNState.cd).
An application that generates its persistence from class diagrams adds this
diagram to its own and gets the tables of the engine the same way it gets its
own.

It is the second engine of the language. The first one is the
[Workflow engine](../../engine/WorkflowEngine.md) on `BPMNInterpreter`. Both
offer the same operations and behave alike; the tests of this package compare
them call by call, see [Differences to the Workflow engine](#differences-to-the-workflow-engine).

## Architecture

The engine is a **library**: it runs inside the application, it is not a server.
It starts no threads and opens no connections.

| Class | Role |
|---|---|
| `ProcessEngine` | the API: deployment, starting, signals, deadlines, queries |
| `ProcessModelLoader` | the front end of the language: parser, symbol table, context conditions |
| `ProcessStateMapper` | between the frame of an instance (`ProcessFrame`) and the state classes; names of the model to AST nodes and back |
| `TaskHandler`, `TaskContext` | what the application does when an instance reaches a task |
| `TimerCalculator` | the due date of a timer from the `TimerCondition` of the model |
| `StateTime` | the one place that converts between `Instant` and the points in time of the state |
| `ProcessDeploymentException`, `ProcessExecutionException` | a model that cannot be deployed, a call that cannot be performed |
| `state.BPMNDefinition`, `BPMNInstance`, `BPMNToken`, `BPMNValue`, `BPMNLogEntry`, `BPMNDeadline`, `BPMNStatus`, `BPMNTokenKind`, `BPMNLogKind` | the classes of the class diagram |
| `state.BPMNStateStore`, `state.InMemoryBPMNStateStore` | where the state is kept, and its implementation in memory |

The engine may be called from several threads. It performs one call at a time,
because MontiCore keeps its symbol table and its log in static fields.

## The state

```
classdiagram BPMNState {
  class BPMNDefinition { String processName; int version; String source; LocalDateTime deployedAt; }
  class BPMNInstance   { String instanceId; BPMNStatus status; Optional<String> failure;
                         LocalDateTime createdAt; LocalDateTime updatedAt; }
  class BPMNToken      { BPMNTokenKind kind; String element; int number; int iterations; }
  class BPMNValue      { String name; Optional<Boolean> booleanVal; Optional<Integer> intVal;
                         Optional<Double> doubleVal; Optional<String> stringVal; }
  class BPMNLogEntry   { int number; BPMNLogKind kind; String element; String detail;
                         LocalDateTime occurredAt; }
  class BPMNDeadline   { String event; LocalDateTime dueAt; int occurrence; int retries;
                         Optional<String> failure; }

  association BPMNInstance -> (definition) BPMNDefinition [1];
  composition BPMNInstance -> (tokens) BPMNToken [*];
  composition BPMNInstance -> (values) BPMNValue [*];
  composition BPMNInstance -> (log) BPMNLogEntry [*];
  composition BPMNInstance -> (deadlines) BPMNDeadline [*];
}
```

The listing is shortened; the diagram itself is in
[BPMNState.cd](../../../../../../resources/de/monticore/bpmn/workflow/engine/state/BPMNState.cd).

| Class | One object per | How the engine uses it |
|---|---|---|
| `BPMNDefinition` | deployed **version** of a model | holds the source of the model; the id of a version is `<process name>:<version>` |
| `BPMNInstance` | running or finished **instance** | status (`ACTIVE`, `COMPLETED`, `TERMINATED`, `FAILED`), the reason of a failure, the version it was started with |
| `BPMNToken` | place where an instance stands | `FLOW`: a token on a sequence flow (`source->target`); `ACTIVITY`: a running activity with its completed iterations; `EVENT`: a catching event that waits for its trigger |
| `BPMNValue` | data object that has a value | the value in the part for its type, see [Data](#data) |
| `BPMNLogEntry` | occurrence in an instance | the audit trail; the events that occurred are restored from it |
| `BPMNDeadline` | **timer** an instance waits for | due date, the number of the occurrence, the retries that are left and the reason of the last failure |

An element inside a sub-process is stored under its qualified name, e.g.,
`Shipping.Pack`. A stored instance is therefore readable without the engine.
A stored name stands for exactly one element of the model; a model for which
that does not hold is not deployed, see
[Deployment and versioning](#deployment-and-versioning).

The classes carry no order in their lists. What has an order has a number:
the tokens of a kind are numbered 1, 2, 3 in the order in which the instance
got them, the log entries in the order in which they were written. A store may
return the rows of an instance in any order.

Points in time are `LocalDateTime` values in UTC, cut to microseconds, which is
what a database column keeps. The API of the engine speaks `Instant` and
`Clock`; `StateTime` converts.

`BPMNStateStore` has seven operations: save and find a definition (one version,
the latest version, all), save and find an instance (one, all). An instance is
saved as a whole, with its tokens, values, log and deadlines, once per call.
`InMemoryBPMNStateStore` keeps everything in memory, which is enough for tests.
To persist, implement the interface against the classes that the application
generates from the class diagram; nothing else changes.

## How one call works

The engine holds **no state between two calls** besides the interpreters of the
deployed versions, which it builds once per version and uses for all instances.
Every call does the same things:

1. load the instance from the store,
2. get the interpreter of its version; after a restart the model is parsed
   again from the stored source,
3. check that the stored state fits the model, and build the frame of the
   instance from it (`ProcessStateMapper`),
4. let the interpreter perform the step; then, as long as an open task has a
   handler, execute the handler and complete the task,
5. read the new state from the frame, determine the status, write the log,
   update the deadlines and save the instance once.

This is what makes the state durable: the engine can be replaced by a new one
over the same store between any two calls and the instances continue where they
were.

A call is **atomic**. If it cannot be performed, nothing of it is stored, the
engine throws a `ProcessExecutionException` and the instance is exactly where it
was. Typical causes are a condition that reads a data object without a value, a
gateway without an enabled outgoing flow, and a signal the instance does not
wait for. The caller can remove the cause and try again. The failed attempt is
recorded in the log of the instance as an entry of the kind `STEP_FAILED`. An
error never ends the JVM, although the log of MontiCore does that by default.

What that means if the store itself fails: if saving the result of a call
fails, the call fails with a `ProcessExecutionException`, and the engine then
saves the instance as it was with the `STEP_FAILED` entry. If that fails as
well, the caller gets the first failure with the second one as a suppressed
exception, and whether anything was written is up to the store; the engine
holds nothing of the call and works on with what the store returns. A store
that persists should save an instance in one transaction. A start that cannot
be saved leaves no instance.

Mistakes of the caller are reported as they are and leave no entry: an unknown
instance, a name the process does not have and a value that does not fit its
data object are an `IllegalArgumentException`, a signal for an instance that
has ended is an `IllegalStateException`.

**Stored state that does not fit the model.** The engine writes only names of
the model into the state, so a token, an event that occurred, a value or a
deadline that names something the version of the instance does not have means
that a row was changed outside the engine or belongs to another model. The
engine does not leave such a row out and go on with the rest; an instance
whose only token could not be read would be completed that way. Every call for
the instance fails with a `ProcessExecutionException` whose reason has the code
`0xWFE0209` and names the instance, the element and the version of the model,
and the attempt is recorded as `STEP_FAILED`; the stored state stays as it is.
Every attempt adds such an entry, as every call that fails does, so the log of
the instance grows with the attempts until the row is corrected; the engine
sets no bound.
The check comes first, before the name the caller gave is looked up. A deadline
of such an instance fails the same way when it is due and loses a retry.
`getEnabledSignals`, `getOpenActivities` and `getOpenEvents` are answered from
the tokens and the events that occurred; if one of those rows does not fit,
they throw the same exception and store nothing. `getVariables` and
`findInstance` read the store without the model and show what is stored. The
instance goes on once the row is corrected in the store.

**The log of MontiCore.** The front end and the interpreter report through the
global log of MontiCore (`Log`). During a call the engine switches off that the
log ends the JVM, and restores the setting afterwards. The errors that a call
logged are taken out of `Log.getFindings()` again when the call ends; the
caller has them in the exception. Warnings stay in the list, and so does
everything that was in it before the call. The engine never empties the list:
it is global, and other users of MontiCore in the same JVM may read it. An
application that runs for a long time has to empty it itself from time to time
(`Log.getFindings().clear()`), otherwise the list grows with every warning,
e.g., with those of every deployment and of every model that is parsed again
after a restart.

## Deployment and versioning

`deploy` runs the front end of the language: parser, symbol table and context
conditions. A model with errors is not deployed, the engine throws a
`ProcessDeploymentException` that lists them.

The engine refuses one kind of model that the front end accepts: a model in
which the name under which the state stores an activity, an event or a sequence
flow stands for more than one element. The name of an element is its qualified
name as the interpreter gives it, and a boundary event of a task gets the plain
name at the level of the task. So two tasks of one level with a boundary event
of the same name each (`Late` at `Alpha` and at `Beta`) give one name for two
events, and the instance could hold only one deadline for both. Such a model is
not deployed; the `ProcessDeploymentException` has one message with the code
`0xWFE0208` per name, which names the elements with their positions in the
model. Give the elements different names. A model with such names that is
already in the store, written there by something else, is not executed either.

Every deployment of a process gets the next version; the id of a definition is
`<process name>:<version>`, e.g., `Order:2`. An instance refers to the version
it was started with, so a new deployment never changes the behavior of
instances that are already running. New instances use the latest version unless
`startVersion` names another one.

`getLimitations` lists the constructs of a deployed version that are executed
in a simplified way, `getProcess` gives its model.

## Data

The `data` objects of a process are its variables. They get their values when
the instance is started, when a task is completed, when an event is triggered or
with `setVariables`:

```java
engine.start("Order", Map.of("amount", 150));
engine.completeTask(id, "Review", Map.of("approved", true));
```

A value has to fit the type of the data object. A `BPMNValue` has one part per
kind of value and at most one of them is set:

| Value | Part |
|---|---|
| `boolean` | `booleanVal` |
| `int` | `intVal` |
| `double` | `doubleVal` |
| text | `stringVal` |
| an object | a **reference** to the object |

**No number is stored as another number.** The interpreter framework holds a
data object of every integral type in an `int` and one of the types `float` and
`double` in a `double`, and the state has the parts of the table. What the
engine can hold per declared type, and what `getVariables` gives back:

| Type of the data object | Held | Comes back as | Refused |
|---|---|---|---|
| `boolean` | the truth value | `Boolean` | everything else |
| `byte`, `short`, `int`, `long` | a whole number in the range of `int`, -2147483648 to 2147483647 | `Integer` | a whole number beyond that range, a number with a fraction, `NaN`, the infinities |
| `char` | a character, as its code, or a whole number in the range of `int` | `Integer` | as above |
| `float`, `double` | a number that a `double` holds exactly; `NaN` and the infinities | `Double` | a whole number that a `double` would round, e.g., 2^53 + 1 as a `long`; a `BigDecimal` that is no `double`, e.g., 0.1 |
| `String` or a class | a text, an object | a text as `String` and an object of the application as it was given; a truth value as `Boolean`, a number as the same number in the class of its part of the state (`Integer` for `Byte`, `Short`, `Integer` and `Long`, `Double` for the others), a `Character` as a `String` | a number of the classes below that its part of the state cannot hold unchanged |

A number may be given as `Byte`, `Short`, `Integer`, `Long`, `Float`, `Double`,
`BigInteger` or `BigDecimal`; a number of another class is refused, because it
is not known how it converts. The declared range of `byte`, `short` and `char`
is not enforced: such a data object holds any `int`, as it does in the
interpreter. A `Float` is widened to the `double` of the same value.

A value that cannot be held is refused, not converted: on the way in
(`start`, `completeTask`, `triggerEvent`, `signal`, `setVariables`) with an
`IllegalArgumentException` that names the data object, its type and the value,
and nothing is stored; a value that a task handler sets fails the call like any
failing handler. On the way out, when the result of a step is written to the
state, a value that the state cannot hold fails the call with the code
`0xWFE0210`, like any step that cannot be performed. The arithmetic of the
interpreter itself is the one of Java: a sum that overflows an `int` inside an
expression is not seen by the engine.

`getLimitations` reports every data object of the type `long` (code
`0xWFE0211`), because it holds the range of `int` only.

A data object whose type is a class of a class diagram holds an object. The
conditions of the process read its attributes, e.g.,
`[order.totalCost > 1000.0]`, via getters (`getX()`, `isX()`, `x()`), public
fields or, for plain data, the keys of a map.

The engine does not copy an object and does not turn it into text. The instance
refers to it, and the application remains the owner of its data: the process
always reads the object as it is now. How a reference is kept is up to the
store. In its general form it is the attribute `objectVal` of the diagram
[BPMNObjectValue](../../../../../../resources/de/monticore/bpmn/workflow/engine/state/BPMNObjectValue.cd),
which the store in memory uses. An application that generates its persistence
replaces that diagram by one of its own, with one association from `BPMNValue`
to every class whose objects a process refers to, and its store translates
between those associations and `objectVal`.

`getVariables` gives the values of an instance by the names of the data
objects, in the order of the names. A condition that reads a data object
without a value fails the step; the engine does not assume a default value.

## Task handlers

What a task does is not part of the Workflow language. By default all tasks,
whatever their type, are started by the engine and completed by the application
with `completeTask`. The application can leave a task to the engine instead:

```java
engine.withTaskHandler("Order", "Check", context -> {
  int amount = (Integer) context.getVariable("amount");
  context.setVariable("approved", amount <= 100);
});
```

Whenever a call leaves such a task open, the engine executes the handler and
completes the task with the values the handler set, and goes on like that until
no open task has a handler anymore. All of it belongs to the call that reached
the task: if a handler throws, the call fails as a whole and nothing of it is
stored. A handler therefore should not have effects that cannot be repeated,
and it must not signal the instance that executes it. A call completes at most
1,000 tasks this way.

A call that would advance the instance that is being advanced (`completeTask`,
`triggerEvent`, `signal`, `setVariables`) is refused with an
`IllegalStateException` (code `0xWFE0207`). That holds for the JVM, not for one
engine: a handler cannot reach its own instance through a second engine over
the same store either, because all engines of a JVM execute one call at a time
and share what is being advanced. What is being advanced is known by the id of
the instance alone: two stores that hold an instance under the same id, e.g., a
store and a copy of it, count as one instance here, and a handler of the one is
refused when it signals the other. A handler may start and signal other
instances. Engines in several JVMs over one store are not protected against
each other, see [What is executed](#what-is-executed).

A handler is registered for the name of a process and the name of an activity
and holds for all versions of the process. An activity inside a sub-process is
named by its qualified name, or by its plain name if that is unique.

## Deadlines

An instance that waits for a timer does not occupy a thread, it has a
`BPMNDeadline`. The engine computes the due date from the `TimerCondition` of
the model (`TimerCalculator`) at the moment the timer starts to run: when a
catching event gets its token and when the activity of a boundary event starts.
The deadline is removed as soon as the event is not armed anymore.

Something outside the engine has to say when time passes:

```java
// in a scheduled thread, a cron job, a message from a queue, ...
engine.executeDueDeadlines();
```

A deadline is executed once. A timer that occurs repeatedly (`every`, `cron`)
gets a new deadline for every occurrence. A deadline whose step fails is kept
and tried again with the next calls; after three failed attempts it stays with
the instance, with the reason, and is not tried again.

The order in which the deadlines of one call are executed is defined by what is
stored: by due date; deadlines that are due at the same time by their instance,
the one that was started first comes first; inside an instance first those of
the events that wait for their trigger, in the order in which the events were
armed, then those of the boundary events in the order of the model.

A call considers the deadlines that are due when it begins, and executing one
of them can change the others: an interrupting boundary timer cancels the
activity of a second boundary timer, a timer behind an event based gateway
withdraws the other events of the gateway, and the flow can lead back and arm
the same event again. So when the turn of a deadline comes, the engine looks at
the instance as it is stored then and executes the deadline only if the
instance is still active and still has that very deadline: for the same event,
due at the same point in time, for the same occurrence. Otherwise the deadline
is skipped: the event does not occur, nothing is written to the log, no retry
is taken, and the instance is not in the result for it. A deadline that a call
arms is executed by the next call at the earliest, even if it is due already.

A deadline is recognised by these three attributes and by nothing else. A timer
that is armed again with the due time and the occurrence it had is therefore
executed in the same call. That happens if the point in time a call executes
for is given and lies after what the clock says, for a timer on a fixed date
that has passed (`on ...`), and for the first occurrence of a repeating timer
with a start date (`every ... start ...`): the due time of these two does not
depend on when the timer is armed.

## Usage

```java
ProcessEngine engine = new ProcessEngine();          // or new ProcessEngine(store)
engine.deploy(Files.readString(Path.of("Order.wfm")));

BPMNInstance instance = engine.start("Order", Map.of("amount", 150));
String id = instance.getInstanceId();
engine.getEnabledSignals(id);                        // what may happen next
instance = engine.completeTask(id, "Check");
instance = engine.triggerEvent(id, "PaymentReceived");
engine.executeDueDeadlines();

engine.getVariables(id);
engine.findInstance(id).orElseThrow().getLog();
```

Every call returns the instance as it is stored after the call.
`getOpenActivities` lists the activities that wait for `completeTask`,
`getOpenEvents` the events that may be triggered, including the boundary events
of running activities. `signal` completes the activity of a name, or triggers
the event of that name if the process has no such activity.

An instance ends in one of three ways: `COMPLETED` when all tokens reached the
end of their path, `TERMINATED` by a terminate event, and `FAILED` when it
cannot continue: an error end event was not caught, or the instance is stuck in
a deadlock, e.g., a parallel merge waits for a branch that was never activated.
`BPMNInstance#getFailure` tells why.

Messages and signals are not correlated by the engine: a throwing event passes
its token on, a catching event waits for `triggerEvent`.

There is no command line tool and no script language for this engine. The
[examples](../../../../../../../../examples/README.md) of the Workflow engine are
executed as tests, see [Tests](#tests).

## What is executed

What the `ProcessInterpreter` executes, see "What is executed" and
"Differences to BPMNInterpreter" in its
[description](../../../../../../../../../WorkflowDSL/src/main/java/de/monticore/bpmn/workflow/interpreter/ProcessInterpreter.md)
and the table of constructs in the description of the
[Workflow engine](../../engine/WorkflowEngine.md). The constructs that are
executed in a simplified way are the same; `getLimitations` lists those of a
deployed version.

Not implemented: data flow along the `in`/`out` sets of activities and the
items of a multi-instance activity over a collection, optimistic locking of
instances in a store that several engines share, and the migration of running
instances to another version.

## Differences to the Workflow engine

| Workflow engine | Process engine |
|---|---|
| executes with `BPMNInterpreter`, built anew for every call | executes with `ProcessInterpreter`, built once per version |
| four repositories: definitions, instances, jobs, history | one store for the classes of `BPMNState`; deadlines and log belong to the instance |
| the state of an instance is a `PersistentProcessState`, e.g., as JSON | objects of `BPMNToken` and `BPMNValue` |
| a map or a list is stored as JSON and comes back as what was read from there | the instance refers to the object it was given |
| an object of the application needs a `DataObjectResolver`; any other object is refused | every object is referred to; no resolver |
| `executeDueJobs` returns the jobs that were executed | `executeDueDeadlines` returns the instances after their timer events, one entry per executed deadline |
| `EVENT_THROWN` in the history | `EVENT_OCCURRED` in the log |
| points in time as the clock gives them | UTC, cut to microseconds |
| `getVariables` in the order of the model | `getVariables` in the order of the names |
| `ProcessDefinition#getLimitations` | `ProcessEngine#getLimitations(definitionId)` |
| the application completes every task | additionally `TaskHandler` |
| `WorkflowRunner`, scripts, `-x` of the command line tool | none; the scenarios of the scripts are tests |

Timers that are due at the same time: the Workflow engine executes them in the
order in which its job repository returns them. With the repository in memory
that is the order in which the jobs were stored; a job that was stored again
keeps its place. The process engine has the rule of the section
[Deadlines](#deadlines). Both orders are the same for the timers of one
instance that one call armed. They can differ for timers that different calls
armed and for timers of several instances.

A timer that an earlier timer of the same call disarmed or armed again: the
Workflow engine executes the list of jobs it read at the beginning of the call
to its end. For an event that is not armed anymore it writes a failed step
into its history and stores the job again, with one retry less and the reason;
an event that has been armed again occurs at once, before its new due time,
and the job of the new due time is lost with the old one, because a job is
found by the instance and the name of its event. The process
engine skips such a deadline, see [Deadlines](#deadlines).

Three more points in which the process engine refuses what the Workflow engine
accepts:

* a number that its data object cannot hold unchanged: the Workflow engine
  converts every whole number for an integral data object with `intValue()` and
  every number for a `float` or `double` one with `doubleValue()`. So it stores
  5,000,000,000 in a data object of the type `int` as 705,032,704, the `long`
  2^53 + 1 in one of the type `double` as 2^53 and the `BigDecimal` 0.1 as the
  `double` next to it, and it converts a number of any class, e.g., an
  `AtomicInteger`. The process engine refuses these values, see [Data](#data);
* boundary events of the same name at two tasks of one level: the Workflow
  engine deploys the model and keeps one job for both timers; the process
  engine refuses the model, see
  [Deployment and versioning](#deployment-and-versioning);
* stored state that names what the model does not have: the Workflow engine
  leaves it out with a warning (`0xWFE0102`, `0xWFE0103`); the process engine
  fails the call, see [How one call works](#how-one-call-works).

Apart from these points the two engines behave alike, call by call: what a call
returns or throws, with the same messages, the status, what is enabled, the
values, the tokens and their order, the log and the deadlines.

## Tests

* [EngineParity](../../../../../../../test/java/de/monticore/bpmn/workflow/engine/EngineParity.java)
  is the contract: it drives a Workflow engine and a process engine through
  random runs of a model with the same calls and the same clock, refused calls,
  restarts and passing time included, and compares them after every call.
  `ProcessEngineParityTest` applies it to the
  [examples](../../../../../../../../examples/README.md), to the models of the
  tests of the interpreter with their corpus, to the models that the tests of
  the Workflow engine use and to models that aim at timers (due together,
  repeating, by the calendar, disarmed or armed again by another timer), 100
  runs per model. Where the candidate skips a timer that an earlier timer of
  the call disarmed or armed again, the comparison checks that both engines
  agreed up to the turn of that timer, also in what they held for the event of
  the timer (nothing, or the same timer with the same new due time), and that
  the reference failed on it or let it occur, counts the case and ends the
  run; what follows the skipped timer in such a call is not compared. Two
  tests of `ProcessEngineParityTest` give the candidate a defect at such a
  timer and expect the comparison to notice it.
  `ReferenceEngineBehaviourTest` records what the Workflow engine does in the
  cases of the section
  [Differences to the Workflow engine](#differences-to-the-workflow-engine).
* `ProcessEngineExamplesTest` executes the scenarios of the scripts of the
  examples, one test per script, written in Java.
* `ProcessEngineTest`, `ProcessEngineControlFlowTest`,
  `ProcessEngineDataObjectTest`, `ProcessEngineDurableStateTest`,
  `ProcessEngineFailureTest`, `ProcessEngineHistoryTest` and
  `ProcessEngineTimerJobTest` are the scenarios of the tests of the Workflow
  engine on this API. `ProcessEngineRestartTest`, `ProcessEngineTaskHandlerTest`,
  `ProcessEngineDeploymentTest`, `ProcessEngineTimeTest` and
  `ProcessStateMapperTest` test what is new.
* `ProcessEngineStaleDeadlineTest` (a deadline that another one of the same
  call disarmed or armed again), `ProcessEngineValueRangeTest` (every primitive
  type and `String`, the limits of what is held, the refusals),
  `ProcessEngineElementNameTest` (one element per stored name),
  `ProcessEngineStoredStateTest` (stored state that names what the model does
  not have), `ProcessEngineAtomicityTest` (a store that fails, the log of
  MontiCore after a failed call) and `ProcessEngineSharedInterpreterTest` (the
  instances of a version do not influence each other) test single promises of
  this description.
* `ProcessEngineRowOrderTest` and `ProcessEngineTimerRowOrderTest` run over a
  store that returns its rows in an arbitrary order.
* `BPMNStateDiagramTest` reads the class diagram and compares it with the state
  classes. `ProcessEngineIndependenceTest` makes sure that this package uses
  neither the Workflow engine nor `BPMNInterpreter` nor Gson.

```
gradle :WorkflowEngine:test --tests "de.monticore.bpmn.workflow.engine.*"
```

## Further Information

* [ProcessInterpreter](../../../../../../../../../WorkflowDSL/src/main/java/de/monticore/bpmn/workflow/interpreter/ProcessInterpreter.md)
* [Workflow engine](../../engine/WorkflowEngine.md)
* [Workflow language](../../../../../../../../../WorkflowDSL/src/main/grammars/de/monticore/bpmn/Workflow.md)
* [Examples](../../../../../../../../examples/README.md)
* [MontiCore Interpreter documentation](https://github.com/MontiCore/monticore/blob/dev/monticore-runtime/src/main/java/de/monticore/interpreter/Interpreter.md)
* [Project root: MontiCore @github](https://github.com/MontiCore/monticore)
