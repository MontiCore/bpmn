/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.google.common.base.Preconditions.checkState;

import de.monticore.bpmn.interpreter.WorkflowCommonExpressionsInterpreter;
import de.monticore.bpmn.types3.WorkflowTypeCheck3;
import de.monticore.bpmn.workflow.WorkflowMill;
import de.monticore.bpmn.workflow._ast.ASTWFProcess;
import de.monticore.bpmn.workflow._visitor.WorkflowTraverser;
import de.monticore.expressions.assignmentexpressions.interpreter.AssignmentExpressionsInterpreter;
import de.monticore.expressions.expressionsbasis.interpreter.ExpressionCalculationLogVisitor;
import de.monticore.expressions.expressionsbasis.interpreter.ExpressionsBasisInterpreter;
import de.monticore.expressions.lambdaexpressions.interpreter.LambdaExpressionsInterpreter;
import de.monticore.literals.mccommonliterals.interpreter.MCCommonLiteralsInterpreter;
import de.monticore.symbols.basicsymbols.BasicSymbolsMill;
import de.se_rwth.commons.logging.Finding;
import de.se_rwth.commons.logging.Log;
import java.util.List;

/**
 * Assembles a {@link ProcessInterpreter} for a process.
 *
 * <p>An interpreter of a MontiCore language is a set of handlers that share one interpreter data
 * object. Every language a grammar extends contributes the handler for its own part of the AST.
 * The Workflow grammar embeds expressions and literals, so the corresponding handlers of MontiCore
 * are used; the control flow of the process is turned into calculations by the handler of the
 * Workflow grammar itself, {@link WorkflowInterpreter}.
 *
 * <p>The AST must have a symbol table and should have passed the CoCos before it is interpreted.
 * The primitive types have to be initialized ({@code BasicSymbolsMill.initializePrimitives()}), the
 * slots of the control flow state use them; the builder checks that.
 *
 * <p>Building has two effects beyond the interpreter it returns. It initializes the type check of
 * the Workflow language again, as {@code BPMNInterpreterBuilder} does: there is one type check per
 * JVM, so the types that have been derived so far are forgotten, and a type check that another
 * language has set up in the same JVM is replaced. And it uses {@link Log}, the one log of the
 * JVM: building must not overlap with anything else that logs, cf. {@link ProcessInterpreter}.
 * What the type check reports about an expression while the interpreter is built is not left in
 * the log; it is reported whenever the expression is evaluated. For that the builder switches off
 * for the time of building that an error ends the JVM, and restores the setting afterwards.
 */
public class ProcessInterpreterBuilder {
  
  protected boolean withExpressionLog = false;
  
  /** Logs every expression calculation. Slow, only use it while developing. */
  public ProcessInterpreterBuilder withExpressionLog(final boolean withExpressionLog) {
    this.withExpressionLog = withExpressionLog;
    return this;
  }
  
  /**
   * Builds the interpreter of a process, i.e., all its calculations.
   *
   * @param process the process, with its symbol table
   * @return the interpreter of the process
   * @throws IllegalStateException if the primitive types have not been initialized
   */
  public ProcessInterpreter build(final ASTWFProcess process) {
    checkNotNull(process);
    checkState(BasicSymbolsMill.globalScope().resolveTypeLocally("int").isPresent()
        && BasicSymbolsMill.globalScope().resolveTypeLocally("boolean").isPresent(),
        "The primitive types have not been initialized, the interpreter keeps the control flow"
            + " state of an instance in slots of the types int and boolean. Call"
            + " BasicSymbolsMill.initializePrimitives() before an interpreter is built.");
    
    Log.ensureInitialization();
    final boolean failQuick = Log.isFailQuickEnabled();
    final int logged = Log.getFindings().size();
    // an error that the type check logs for an expression is kept for its evaluation; it must not
    // end the JVM when it is logged
    Log.enableFailQuick(false);
    try {
      return assemble(process);
    }
    catch (RuntimeException | Error e) {
      // the caller gets the exception; an error that is left in the log would end the JVM instead
      // as soon as the log fails quickly again
      removeErrorsSince(logged);
      throw e;
    }
    finally {
      Log.enableFailQuick(failQuick);
    }
  }
  
  /** Sets up the handlers and lets the interpreter build its calculations with them. */
  protected ProcessInterpreter assemble(final ASTWFProcess process) {
    WorkflowTypeCheck3.init();
    
    final WorkflowInterpreterData iData = new WorkflowInterpreterData();
    final WorkflowTraverser traverser = WorkflowMill.inheritanceTraverser();
    
    // expressions, i.e., flow conditions and loop conditions
    traverser.setExpressionsBasisHandler(new ExpressionsBasisInterpreter(iData));
    traverser.setCommonExpressionsHandler(new WorkflowCommonExpressionsInterpreter(iData));
    traverser.setAssignmentExpressionsHandler(new AssignmentExpressionsInterpreter(iData));
    traverser.setLambdaExpressionsHandler(new LambdaExpressionsInterpreter(iData));
    traverser.setMCCommonLiteralsHandler(new MCCommonLiteralsInterpreter(iData));
    
    // the control flow of the process
    final WorkflowInterpreter workflowHandler = new WorkflowInterpreter(iData);
    traverser.setWorkflowHandler(workflowHandler);
    
    if (withExpressionLog) {
      traverser.add4ExpressionsBasis(new ExpressionCalculationLogVisitor(iData));
    }
    
    return new ProcessInterpreter(process, traverser, iData, workflowHandler);
  }
  
  /** Takes the errors out of the log that have been logged since it had the given size. */
  protected void removeErrorsSince(final int logged) {
    final List<Finding> findings = Log.getFindings();
    for (int i = findings.size() - 1; i >= Math.min(logged, findings.size()); i--) {
      if (findings.get(i).isError()) {
        findings.remove(i);
      }
    }
  }
  
  /** Convenience for the default setup. */
  public static ProcessInterpreter buildDefault(final ASTWFProcess process) {
    return new ProcessInterpreterBuilder().build(process);
  }
  
}
