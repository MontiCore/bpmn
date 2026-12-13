/* (c) https://github.com/MontiCore/monticore */
package de.monticore.bpmn.workflow.interpreter;

import static com.google.common.base.Preconditions.checkNotNull;

import de.monticore.bpmn.workflow._ast.SequenceFlow;
import de.monticore.interpreter.frames.MIFrame;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Where the tokens of one sequence flow lie in the frame of a process instance: a slot that counts
 * them and a slot with the sequence number of the first one.
 *
 * <p>The sequence number reproduces the order of a multiset that keeps its elements in the order
 * they were first added: a flow gets a new number when its first token arrives and keeps it as
 * long as it carries a token. No decision of the token game depends on the number, but the order
 * of the tokens is visible in the stored state and in messages.
 *
 * <p>A flow carries at most {@link Integer#MAX_VALUE} tokens, and an instance hands out at most as
 * many sequence numbers as long as its frame lives. One more is an {@link ArithmeticException},
 * cf. {@link IntSlot#increment}.
 */
public class TokenPlace {
  
  protected final SequenceFlow flow;
  
  protected final IntSlot count;
  
  protected final IntSlot sequence;
  
  /** The source of the sequence numbers of the instance. */
  protected final IntSlot counter;
  
  public TokenPlace(final SequenceFlow flow, final IntSlot count, final IntSlot sequence,
      final IntSlot counter) {
    this.flow = checkNotNull(flow);
    this.count = checkNotNull(count);
    this.sequence = checkNotNull(sequence);
    this.counter = checkNotNull(counter);
  }
  
  public SequenceFlow getFlow() { return flow; }
  
  public int countTokens(final MIFrame frame) {
    return count.get(frame);
  }
  
  public boolean hasToken(final MIFrame frame) {
    return count.get(frame) > 0;
  }
  
  public void addToken(final MIFrame frame) {
    final int tokens = count.get(frame);
    if (tokens == 0) {
      sequence.set(frame, counter.increment(frame));
    }
    count.set(frame, Math.addExact(tokens, 1));
  }
  
  /** Removes one token, if there is one. */
  public void removeToken(final MIFrame frame) {
    final int tokens = count.get(frame);
    if (tokens > 0) {
      count.set(frame, tokens - 1);
    }
  }
  
  public void removeAllTokens(final MIFrame frame) {
    count.set(frame, 0);
  }
  
  /**
   * @param frame the frame of an instance
   * @param places the places to look at
   * @return the places that carry a token, in the order their first token arrived
   */
  public static List<TokenPlace> marked(final MIFrame frame, final TokenPlace[] places) {
    final List<TokenPlace> result = new ArrayList<>();
    for (TokenPlace place : places) {
      if (place.hasToken(frame)) {
        result.add(place);
      }
    }
    result.sort(Comparator.comparingInt(place -> place.sequence.get(frame)));
    return result;
  }
  
}
