/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.engine;

/**
 * What the application does when an instance reaches a task, e.g., what a service task calls.
 *
 * <p>The Workflow language only says that there is a task, not what it does. Without a handler a
 * task waits until the application completes it, cf. {@link ProcessEngine#completeTask}. With a
 * handler the engine executes the task itself: as soon as the task is open, the engine calls the
 * handler and then completes the task with the values the handler set, within the call that
 * reached the task. Cf. {@link ProcessEngine#withTaskHandler}.
 *
 * <p>A handler is executed inside a call of the engine. If it throws, the call fails as a whole
 * and nothing of it is stored, so a handler should not have effects that cannot be repeated. It
 * must not signal the instance that executes it.
 */
@FunctionalInterface
public interface TaskHandler {
  
  /**
   * Performs the task.
   *
   * @param context the instance and the task that is performed; reads the values of the data
   * objects and takes the values the task produces
   */
  void execute(TaskContext context);
  
}
