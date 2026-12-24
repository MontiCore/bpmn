<!-- (c) https://github.com/MontiCore/monticore -->

# Workflow Interpreter on the MontiCore Interpreter Framework

<!-- Alpha-version: This is intended to become a stable part of the BPMN project. -->

This package executes the processes of the
[Workflow language](../../../../../../grammars/de/monticore/bpmn/Workflow.mc4)
as an interpreter in the sense of the
[MontiCore interpreter framework](https://github.com/MontiCore/monticore/blob/dev/monticore-runtime/src/main/java/de/monticore/interpreter/Interpreter.md).
The handler of the Workflow grammar turns the control flow of a process into
calculations, the way the expression handlers of MontiCore turn expressions
into calculations. A process instance is a frame.

The interpreter knows the BPMN token game and nothing else. It holds the state
of an instance in memory and has no notion of time. The
[process engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
uses this package and adds what is needed to run many instances over a long
time: deployment, durable state, deadlines and a log.

## Usage

```java
ProcessInterpreter interpreter = ProcessInterpreterBuilder.buildDefault(process);

ProcessFrame instance = interpreter.newInstance();
interpreter.setVariable(instance, amount, new MCValueInt(150));
interpreter.start(instance);

interpreter.getEnabledSignals(instance);       // what may happen next
interpreter.complete(instance, check);         // the task has been completed
interpreter.occur(instance, paymentReceived);  // the event has been triggered

interpreter.isFinished(instance);
interpreter.getTrace(instance);                // what the last step did
```

`process` is an `ASTWFProcess` with its symbol table, `amount` the
`VariableSymbol` of a data object (`getVariableSymbols`), `check` and
`paymentReceived` are flow nodes of the process (`getNodes`).

The interpreter is reactive. A step executes everything the process can do on
its own and stops at every element whose completion is decided outside of the
model: at tasks and at catching events. The environment drives an instance
forward with `start`, `complete` and `occur`.

## Two phases

**Phase one** is the constructor of `ProcessInterpreter`. The process is
traversed once. `WorkflowInterpreter#traverse(ASTWFProcess)` fixes where the
state of an instance lies in a frame and then accepts every flow node, so the
traverser picks the `traverse` method of its kind (task, sub-process, call
activity, event, gateway, inline gateway). Everything that does not depend on
runtime values is decided here: the kind of a node, its flows, the members of a
sub-process, the handlers of an error, the alternatives of an event based
gateway, the incoming flows of an inclusive merge that a token can still get
onto from a node, and the calculations of the conditions.

**Phase two** executes a calculation on the frame of an instance. A calculation
runs to its end, that is one step. Where an instance stands between two steps
is in its frame only, not in the Java call stack. No calculation is built while
instances run, with one exception: `evaluate` for an expression that is not
evaluated by the token game, see [Expressions](#expressions).

Every AST node has one calculation, as the framework intends it:

| Node     | Calculation                                        |
|----------|----------------------------------------------------|
| Process  | starts an instance                                 |
| Activity | the signal that the activity has been completed    |
| Event    | the signal that the event has been triggered       |
| Gateway  | fires the gateway                                  |

The token game needs more of a flow node: whether it may fire, firing it and
executing it. The handler registers these calculations per node in the shared
interpreter data (`ElementCalculations`). The register is sealed when phase one
ends.

## Classes

| Class                       | Role                                                                                     |
|-----------------------------|------------------------------------------------------------------------------------------|
| `ProcessInterpreter`        | the API (`AbstractInterpreterForBasicSymbols`): one object per process, steps, reading and writing the state of an instance |
| `ProcessInterpreterBuilder` | assembles the traverser, the expression handlers of MontiCore and the Workflow handler   |
| `WorkflowInterpreter`       | the handler of the Workflow grammar (`WorkflowInheritanceHandler`): builds all calculations |
| `WorkflowInterpreterData`   | the data the handlers share (`InterpreterDataForBasicSymbols`): layout, register, expressions |
| `ElementCalculations`       | the calculations of one flow node                                                        |
| `ProcessLayout`             | what does not change while a process runs: nodes, levels, names, the places in a frame    |
| `ProcessFrame`              | the frame of one instance (`MIFrameForBasicSymbols`)                                     |
| `TokenPlace`, `ActivityPlace`, `EventPlace`, `DataPlace`, `IntSlot` | where the state of a flow, an activity, an event or a data object lies in a frame |
| `ReadVariables`             | the data objects an expression reads and assigns to                                      |
| `ProcessTraceEntry`         | one occurrence in the trace of a step                                                    |
| `WorkflowExpressionsBasisInterpreter`, `WorkflowCommonExpressionsInterpreter`, `WorkflowAssignmentExpressionsInterpreter`, `WorkflowLiteralsInterpreter`, `WorkflowOperatorCalculator` | the expression handlers and the operators of MontiCore, adapted to the data of a process |
| `ModelObjectAccessHandler`, `ModelObjectAccess`, `EnumerationConstant` | let expressions use objects and constants whose type is defined by a class diagram |

## The state of an instance

Everything that is known about an instance is in its `ProcessFrame`.

| State                                   | Where                                                    |
|-----------------------------------------|----------------------------------------------------------|
| value of a data object                  | the slot of its symbol                                   |
| data object has a value                 | `boolean` slot                                           |
| tokens of a sequence flow               | `int` slot (number) and `int` slot (sequence number)     |
| activity is running                     | `int` slot (sequence number, 0 = not running)            |
| completed iterations of an activity     | `int` slot                                               |
| event waits for its trigger             | `int` slot (sequence number, 0 = not waiting)            |
| events that occurred, trace of the step | fields of the frame                                      |
| terminated, reason of a failure         | fields of the frame                                      |

The slots of the control flow have symbols of their own that are in no scope
of the model. The sequence numbers keep the order in which an instance got its
tokens, its running activities and its waiting events. That order is
observable: in the order of the enabled signals, of cancellations and of a
stored state.

The state can be read element by element (`countTokens`, `getTokens`,
`getRunning`, `getWaiting`, `getIterations`, `getThrown`, `snapshotVariables`,
`isTerminated`, `getFailure`) and written the same way (`addToken`,
`addRunning`, `addWaiting`, `addThrown`, `setIterations`, `setVariable`,
`setTerminated`, `setFailed`). That is how an engine stores an instance and
restores it later, also in another JVM: every element is addressed by its name
in the model (`getQualifiedName`). `setTerminated` and `setFailed` clear the
instance, so they come first when an instance is restored.

## Contracts of the API

* **One interpreter per process definition.** All instances of a process share
  its calculations. A frame that another interpreter created is refused with an
  `IllegalArgumentException`, also a frame of a second interpreter for the same
  AST.
* **A step is not atomic.** It changes the frame in place. If it ends with an
  exception, e.g., because a behavior throws, the state of the frame is
  undefined and the frame has to be discarded. `copy` keeps the state from
  before a step.
* **A step is not reentrant.** A behavior must not start, complete or trigger
  anything in the instance that executes it (`IllegalStateException`).
* **The log is the failure signal.** A refused signal and an expression that
  cannot be evaluated are errors in `Log`, and a step stops as soon as the log
  has a new error. A step failed if and only if it added an error. So building
  an interpreter and executing a step must not overlap with anything else that
  logs, and the caller has to switch off that an error ends the JVM
  (`Log.enableFailQuick(false)`), as `ProcessEngine#guarded` does. The builder
  does that itself while it builds.
* **Elements of another process.** `complete` and `occur` refuse them like a
  signal that is not enabled, with an error in the log. The methods that read
  the state of an element answer 0 resp. `false`, `getScope` answers empty and
  `getQualifiedName` the plain name. Every other method throws an
  `IllegalArgumentException`.
* **Preconditions of the builder.** The AST has a symbol table, the primitive
  types are initialized (`BasicSymbolsMill.initializePrimitives()`). Building
  initializes the type check of the Workflow language again
  (`WorkflowTypeCheck3.init()`).

## Expressions

The expressions that the token game evaluates are built with the process:
conditions of sequence flows, conditions of standard loops, cardinalities and
completion conditions of multi-instance activities. The handlers of MontiCore
build them, `LambdaExpressionsInterpreter` as it is, the others through a
subclass of this package.

What an expression yields is what the same expression yields in Java, except
where the data of a process needs something else:

* Operators of the same priority are calculated from left to right, so
  `a - b + c` is `(a - b) + c`, and `a ? b : c ? d : e` is
  `a ? b : (c ? d : e)`. The parser of MontiCore groups both the other way
  round, `WorkflowCommonExpressionsInterpreter` puts that right.
* `==` and `!=` compare texts and other objects by their value and not by the
  identity of the Java objects.
* A constant of an enumeration of a class diagram, e.g., `OrderStatus.PAID`, is
  equal to the constant of that name of any Java enumeration and to a text of
  that name, because the application decides what represents the type. A method
  of an object gets what its parameter asks for, a constant of a Java
  enumeration or a `String`. A parameter that leaves this open, like the one of
  `contains`, does not accept a constant.
* Whole numbers are calculated as `int` and other numbers as `double`. A `long`
  that is not in the range of `int` fails the evaluation, whether it comes from
  an attribute, a method, a literal or a calculation; it does not become a
  different number. A calculation in `int` wraps around.

An expression that cannot be built does not refuse the model. Its calculation
yields an error value, and the step that evaluates it reports `0xWFM9201`. What
the type check reports while an expression is built is taken out of the log
and reported whenever the expression is evaluated, so an ill-typed expression
reports the same findings at every evaluation. An expression that reads a data
object without a value fails the step with `0xWFM9214` before it is evaluated;
no default value is assumed.

No handler of MontiCore builds a calculation for a `null` literal. An
expression that consists of nothing else fails with `0xF1111` of the
framework, reported as `0xWFM9201`. The expressions that are built afterwards
are not affected, see [How the framework is used](#how-the-framework-is-used).

`evaluate(instance, expression)` also accepts an expression that the token game
does not evaluate, e.g., the condition of a conditional event or the guard of a
complex gateway. Its calculation is built for that call and nothing of it is
kept. Such an expression must not declare variables, because the frames of the
instances have been laid out before.

## What is executed

| Construct | Execution |
|---|---|
| Tasks of all types | started by the interpreter, completed by the environment (`complete`); what a task does is the behavior that the application sets (`setBehavior`) |
| Exclusive, parallel and inclusive gateways, default flows | as in BPMN; what the inclusive merge waits for: [Inclusive merges](#inclusive-merges) |
| Conditional flows of activities and events | every flow whose condition holds, the default flow otherwise |
| Start events | without a trigger they occur at once; if all have a trigger, the first one that occurs starts the instance |
| Intermediate and boundary events with a trigger | wait for `occur`; boundary events interrupt or not as modelled |
| Exclusive event based gateway | the first event or receive task wins, the others are cancelled; see [Event based gateways](#event-based-gateways) |
| Terminate end event | ends the instance, inside a sub-process only that sub-process |
| Error end event and error boundary event | the error interrupts the sub-process and leaves it via the boundary event for that error; an error nobody catches fails the instance |
| Embedded sub-processes | the inner flow is executed; the sub-process completes on its own |
| Standard loops (`while`, `until`, `max`) | as in BPMN |
| Multi-instance activities | one completion per instance; the number of instances is a count, an expression or the size of a collection; parallel instances are completed one after the other |
| Lanes | group elements, no effect on the execution |

The interpreter does not correlate messages or signals and does not measure
time: a throwing event passes its token on, a catching event waits until the
environment reports its trigger, whatever the trigger is.

`getLimitations` lists the constructs of a process that are executed in a
simplified way, one message per construct:

| Code | Construct | Execution |
|---|---|---|
| `0xWFM9220` | call activity | an opaque activity that the environment completes; the called process is not instantiated |
| `0xWFM9221` | transaction | like an embedded sub-process; cancellation and compensation are not executed |
| `0xWFM9222` | ad-hoc sub-process | like an embedded sub-process; completion condition and ordering are not evaluated |
| `0xWFM9223` | events that a multi-instance activity throws for its instances | not thrown |
| `0xWFM9224` | activity that compensates another one | never starts |
| `0xWFM9225` | compensation event | a boundary event never occurs, any other event only passes its token on |
| `0xWFM9226` | cancel event | only passes its token on |
| `0xWFM9227` | conditional event (`when`) | the condition is not evaluated; the environment triggers the event |
| `0xWFM9228` | event with several triggers | occurs as soon as the environment triggers it once |
| `0xWFM9229` | guard of a complex gateway | not evaluated; the gateway splits like an inclusive gateway and merges after its number of activations |

A sub-process without inner nodes is completed by the environment like a task.
Not implemented: data flow along the `in`/`out` sets of activities, and the
items of a multi-instance activity over a collection, which are not handed to
its instances.

The messages of a step have the codes `0xWFM9200` to `0xWFM9214`.

### Inclusive merges

An inclusive merge needs a token on one of its incoming flows, and it waits as
long as another token can still get onto an incoming flow that is empty. It does
not wait for a token that can also get onto an incoming flow with a token (BPMN
2.0.2, table 13.3). If that token arrives later, the merge fires once more.

The standard only follows sequence flows. Here the merge also waits for a token
that can arrive via a boundary event of an activity. That such a way leads to a
flow with a token does not release the merge: behind a task and the reminder of
that task it waits for both.

As long as the race at an event based gateway is open, its token can still take
every branch.

### Event based gateways

Every token that arrives at an exclusive event based gateway leads to exactly
one of its branches. If a token arrives while the race for an earlier one is
still open, it waits in front of the events and tasks behind the gateway, and
its race begins as soon as the earlier one is decided. That is also the moment
at which the timers behind the gateway start to run for it.

A receive task that repeats wins the race with its first completion and goes on
with its other iterations; they decide nothing, and the next race can be open
meanwhile. A receive task that is skipped, because it has no instance or the
condition of its `while` loop does not hold, wins at once.

## How the framework is used

Three points differ from an interpreter of statements or expressions:

* **One layout, many frames.** The framework keeps one frame per interpreter.
  Here that frame is no instance: the methods of the super class that address
  it (`addVariable`, `setVariable`, `getVariable` without an instance) throw an
  `UnsupportedOperationException`, and the calculations get the frame of an
  instance as their parameter.
* **Nested traversals.** The expressions of a process are built while the
  process is traversed. `WorkflowInterpreter#buildCalculation` restores the
  shared data afterwards (calculation, setter, stack of frame layouts), whether
  the expression could be built or not, so a failed build leaves nothing
  behind for the expressions that follow.
* **Cycles.** Flow nodes refer to each other in cycles: a sub-process starts
  its inner nodes, an inner end event completes the sub-process, a loop leads
  back to a merge. A calculation therefore keeps the `ElementCalculations` of
  another node and reads the calculation it needs when it is executed.

## Tests

* `ProcessInterpreterTest`, `ProcessInterpreterActivitiesTest` and
  `ProcessInterpreterGatewaysTest` play fixed scenarios and state what a model
  has to do: the API, the constructs, the messages with their texts.
* `ProcessInterpreterRacesTest` sends many tokens to one event based gateway
  and compares every step with the rule of the gateway written down in another
  way, with a number for every token.
* `ProcessInterpreterExpressionsTest` evaluates conditions and compares them
  with what Java yields for the same expression.
* [RandomRuns](../../../../../../../test/java/de/monticore/bpmn/workflow/interpreter/RandomRuns.java)
  drives instances of a model with random data and random signals, refused
  ones included, and checks what has to hold in every run, whatever the model
  is. One interpreter serves all runs; every step is also taken on an instance
  of an interpreter that is built anew for the run, and both have to log the
  same and to be in the same state afterwards: tokens, running activities,
  waiting events and their order, iterations, events that occurred, the trace,
  how the instance ended, the enabled signals, the values and the findings
  with their texts. A copy taken before a step keeps the state from before the
  step, and now and then a run goes on with an instance that has been written
  slot by slot, the way an engine restores one. The runs do not state what a
  model has to do.
* `ProcessInterpreterRandomRunsTest` applies the runs to the models of this
  package and to the examples of the engine, `ProcessInterpreterCorpusTest` to
  a [corpus](../../../../../../../test/resources/de/monticore/bpmn/workflow/interpreter/corpus)
  of 90 models with one model per construct and combinations of them. Both
  check that the runs reached what a model is there for.

```
gradle :WorkflowDSL:test --tests "de.monticore.bpmn.workflow.interpreter.*"
```

## Further Information

* [Workflow language](../../../../../../grammars/de/monticore/bpmn/Workflow.md)
* [Process engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
* [MontiCore Interpreter documentation](https://github.com/MontiCore/monticore/blob/dev/monticore-runtime/src/main/java/de/monticore/interpreter/Interpreter.md)
* [Project root: MontiCore @github](https://github.com/MontiCore/monticore)
