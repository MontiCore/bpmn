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

It is the second interpreter of the language. The first one is
[BPMNInterpreter](../../interpreter/BPMNInterpreter.java), a class of its own
that walks the AST in every step and keeps the state of an instance in
`BPMNState`. Both execute the same BPMN token game and report the same
messages; the tests of this package compare them step by step. The
[Workflow engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/engine/WorkflowEngine.md)
uses `BPMNInterpreter`, the
[process engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
uses this package.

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

The interpreter is reactive, like `BPMNInterpreter`. A step executes everything
the process can do on its own and stops at every element whose completion is
decided outside of the model: at tasks and at catching events. The environment
drives an instance forward with `start`, `complete` and `occur`.

## Two phases

**Phase one** is the constructor of `ProcessInterpreter`. The process is
traversed once. `WorkflowInterpreter#traverse(ASTWFProcess)` fixes where the
state of an instance lies in a frame and then accepts every flow node, so the
traverser picks the `traverse` method of its kind (task, sub-process, call
activity, event, gateway, inline gateway). Everything that does not depend on
runtime values is decided here: the kind of a node, its flows, the members of a
sub-process, the handlers of an error, the alternatives of an event based
gateway, from where a token can still reach an inclusive merge, and the
calculations of the conditions.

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

Three classes of the package of the first interpreter are reused, none of them
belongs to its token game: `WorkflowCommonExpressionsInterpreter`,
`ModelObjectAccessHandler` and `ModelObjectAccess`. They let conditions read the
attributes of objects whose type is a class of a class diagram.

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
of the model. The sequence numbers reproduce the order in which `BPMNState`
keeps tokens, running activities and waiting events. That order is observable:
in the order of the enabled signals, of cancellations and of a stored state.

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
* **The log is the failure signal**, as with `BPMNInterpreter`. A refused signal
  and an expression that cannot be evaluated are errors in `Log`, and a step
  stops as soon as the log has a new error. A step failed if and only if it
  added an error. So building an interpreter and executing a step must not
  overlap with anything else that logs, and the caller has to switch off that an
  error ends the JVM (`Log.enableFailQuick(false)`), as `WorkflowEngine#guarded`
  does. The builder does that itself while it builds.
* **Elements of another process.** `complete` and `occur` refuse them like a
  signal that is not enabled, with an error in the log. The methods that read
  the state of an element answer 0 resp. `false`, `getScope` answers empty and
  `getQualifiedName` the plain name. Every other method throws an
  `IllegalArgumentException`.
* **Preconditions of the builder.** The AST has a symbol table, the primitive
  types are initialized (`BasicSymbolsMill.initializePrimitives()`). Building
  initializes the type check of the Workflow language again, as
  `BPMNInterpreterBuilder` does.

## Expressions

The expressions that the token game evaluates are built with the process:
conditions of sequence flows, conditions of standard loops, cardinalities and
completion conditions of multi-instance activities. The handlers of MontiCore
build them (`ExpressionsBasisInterpreter`, `AssignmentExpressionsInterpreter`,
`LambdaExpressionsInterpreter`, `MCCommonLiteralsInterpreter` and
`WorkflowCommonExpressionsInterpreter`, which extends
`CommonExpressionsInterpreter`).

An expression that cannot be built does not refuse the model. Its calculation
yields an error value, and the step that evaluates it reports `0xWFM9201`, as
`BPMNInterpreter` does, which builds an expression when it is evaluated. What
the type check reports while an expression is built is taken out of the log
and reported whenever the expression is evaluated. An expression that reads a
data object without a value fails the step with `0xWFM9214` before it is
evaluated; no default value is assumed.

`evaluate(instance, expression)` also accepts an expression that the token game
does not evaluate, e.g., the condition of a conditional event or the guard of a
complex gateway. Its calculation is built for that call and nothing of it is
kept. Such an expression must not declare variables, because the frames of the
instances have been laid out before.

## What is executed

The same as by `BPMNInterpreter`, see "What is executed" in the description of
the [Workflow engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/engine/WorkflowEngine.md).
`getLimitations` lists the constructs of a process that are executed in a
simplified way (`0xWFM9220` to `0xWFM9229`): call activities, transactions,
ad-hoc sub-processes, compensation, conditional events, events with several
triggers and the guard of a complex gateway. The messages `0xWFM9200` to
`0xWFM9214` have the texts of `BPMNInterpreter`.

## Differences to BPMNInterpreter

Two differences are known, both in the messages of expressions, none in the
token game:

* **Findings of the type check at a repeated evaluation.** If one
  `BPMNInterpreter` object evaluates an ill-typed expression a second time, it
  reports `0xWFM9201` only, because the type check finds the type in its store
  and does not report again. This interpreter reports the finding of the type
  check and `0xWFM9201` at every evaluation.
* **After an expression that no handler builds.** No handler of MontiCore
  builds a calculation for a `null` literal, so an expression that consists of
  nothing else fails with `0xF1111` of the framework, reported as `0xWFM9201`
  by both interpreters. The framework leaves its frame layout on the stack in
  that case. The same `BPMNInterpreter` object therefore reports `0xWFM9201`
  for every expression it builds afterwards. This interpreter builds every
  expression on its own and is not affected.

A `BPMNInterpreter` that is built anew for every step, as the engine does,
shows neither difference.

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
  the expression could be built or not.
* **Cycles.** Flow nodes refer to each other in cycles: a sub-process starts
  its inner nodes, an inner end event completes the sub-process, a loop leads
  back to a merge. A calculation therefore keeps the `ElementCalculations` of
  another node and reads the calculation it needs when it is executed.

## Tests

* [InterpreterParity](../../../../../../../test/java/de/monticore/bpmn/workflow/interpreter/InterpreterParity.java)
  is the contract: it drives a `BPMNInterpreter` and a `ProcessInterpreter`
  through random runs of a model with the same data and the same signals,
  refused ones included, and compares them after every step: tokens, running
  activities, waiting events and their order, iterations, events that occurred,
  the trace, how the instance ended, the enabled signals and the findings with
  their texts. It also stores and restores instances on the way.
* `ProcessInterpreterParityTest` applies it to the models of this package and
  to the examples of the engine, `ProcessInterpreterCorpusParityTest` to a
  corpus of 90 models with one model per construct and combinations of them
  (`src/test/resources/de/monticore/bpmn/workflow/interpreter/corpus`).
* `ProcessInterpreterTest`, `ProcessInterpreterActivitiesTest` and
  `ProcessInterpreterGatewaysTest` test the API and the constructs directly.

```
gradle :WorkflowDSL:test --tests "de.monticore.bpmn.workflow.interpreter.*"
```

## Further Information

* [BPMNInterpreter](../../interpreter/BPMNInterpreter.java)
* [Workflow language](../../../../../../grammars/de/monticore/bpmn/Workflow.md)
* [Workflow engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/engine/WorkflowEngine.md)
* [Process engine](../../../../../../../../../WorkflowEngine/src/main/java/de/monticore/bpmn/workflow/engine/ProcessEngine.md)
* [MontiCore Interpreter documentation](https://github.com/MontiCore/monticore/blob/dev/monticore-runtime/src/main/java/de/monticore/interpreter/Interpreter.md)
* [Project root: MontiCore @github](https://github.com/MontiCore/monticore)
