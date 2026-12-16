/*
 * MIT License
 *
 * Copyright (c) 2026 John Hendrikx
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */

package org.int4.common.collection.cow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Sorts the values of a tree without changing its shape: every leaf keeps its number of
 * values, so the nodes above the leaves stay correct.
 * <p>
 * First chunks of consecutive leaves are sorted, each chunk being copied to a scratch array
 * (one chunk in size, so its size does not depend on the size of the tree), which is sorted
 * with {@link Arrays#sort(Object[], int, int, Comparator)} and written back to the leaves.
 * Then the sorted chunks are merged, {@code width} runs at a time, until a single run
 * remains. Merging writes into nodes that were just emptied by the merge itself, because the
 * merge reads as many values as it writes, so only about {@code width} spare leaves are
 * needed, however large the tree is. The result is a stable sort, like
 * {@link Arrays#sort(Object[], Comparator)}.
 * <p>
 * Nodes that are not owned by the owner (for example because they are shared with a clone)
 * are never changed, and their values are copied. If the comparator throws, all values are
 * kept, in an unspecified order, and the exception is rethrown after the tree was completed
 * with them, available using {@link #result()}.
 */
final class LeafSorter {

  /**
   * The default number of runs that is merged at a time.
   */
  static final int DEFAULT_WIDTH = 16;

  /**
   * Chunk size that lets the sorter choose how many leaves to sort at once.
   */
  static final int AUTO = 0;

  /**
   * The number of values that is sorted at once when the chunk size is {@link #AUTO}, which
   * is about as much as can be sorted while staying in the cache of a processor core.
   */
  private static final int DEFAULT_CHUNK_VALUES = 1 << 16;

  @SuppressWarnings("unchecked")
  private static final Comparator<Object> NATURAL = (a, b) -> ((Comparable<Object>)a).compareTo(b);

  /**
   * The number of values that a run must win in a row before the merge searches how far its
   * streak goes, instead of comparing value by value.
   */
  private static final int MIN_GALLOP = 8;

  private static final int LEAVES = 0;
  private static final int MERGE = 1;

  private final Node root;
  private final Node.Owner owner;
  private final Comparator<Object> sortComparator;  // null for natural ordering, as Arrays.sort expects
  private final Comparator<Object> comparator;  // never null
  private final int width;
  private final int chunkLeaves;
  private final int leafCount;
  private final int capacity;
  private final int[] counts;
  private final Run[] runs;
  private final Run[] losers;
  private final Run[] winners;

  private Object[] scratch;
  private Node[] cur;
  private Node[] next;
  private Node[] pool = new Node[16];
  private int poolSize;
  private Node result;

  private int phase;
  private int done;  // while sorting leaves: the number of leaves that were sorted
  private int groupEnd;  // while merging: the leaf after the last leaf of that group
  private int runCount;
  private int outPos;
  private Node outNode;
  private Object[] outArray;
  private int outIndex;
  private int outStart;
  private int outLimit;

  /**
   * Constructs a new instance.
   *
   * @param root the root of the tree to sort, cannot be {@code null}
   * @param owner the owner of the list the tree belongs to, cannot be {@code null}
   * @param comparator a comparator, or {@code null} for natural ordering
   * @param width the number of runs to merge at a time, cannot be less than 2
   * @param chunkLeaves the number of leaves to sort at once, or {@link #AUTO}
   * @throws NullPointerException if {@code root} or {@code owner} is {@code null}
   * @throws IllegalArgumentException if {@code width} is less than 2 or {@code chunkLeaves} is negative
   */
  LeafSorter(Node root, Node.Owner owner, Comparator<?> comparator, int width, int chunkLeaves) {
    if(width < 2) {
      throw new IllegalArgumentException("width cannot be less than 2: " + width);
    }
    if(chunkLeaves < 0) {
      throw new IllegalArgumentException("chunkLeaves cannot be negative: " + chunkLeaves);
    }

    @SuppressWarnings("unchecked")
    Comparator<Object> castComparator = (Comparator<Object>)comparator;

    this.root = Objects.requireNonNull(root, "root");
    this.owner = Objects.requireNonNull(owner, "owner");
    this.sortComparator = castComparator;
    this.comparator = comparator == null ? NATURAL : castComparator;
    this.width = width;

    List<Node> leaves = new ArrayList<>();

    collect(root, leaves);

    this.cur = leaves.toArray(new Node[0]);
    this.next = new Node[cur.length];
    this.leafCount = cur.length;
    this.capacity = cur[0].valuesArray().length;
    this.chunkLeaves = chunkLeaves == AUTO ? Math.max(1, DEFAULT_CHUNK_VALUES / capacity) : chunkLeaves;
    this.counts = new int[leafCount];

    for(int i = 0; i < leafCount; i++) {
      counts[i] = cur[i].getUsedSlots();
    }

    assert hasUniformCapacity() : "the leaves of a tree must all have the same capacity";

    this.runs = new Run[width];
    this.losers = new Run[width];
    this.winners = new Run[2 * width];

    for(int i = 0; i < width; i++) {
      runs[i] = new Run(i);
    }
  }

  /*
   * The leaves of a tree always have the same capacity (a tree that is a single leaf
   * has only one), which this sort relies on, as it moves leaves between positions.
   */
  private boolean hasUniformCapacity() {
    for(Node leaf : cur) {
      if(leaf.valuesArray().length != capacity) {
        return false;
      }
    }

    return true;
  }

  /**
   * Returns the root of the sorted tree. This is only available after {@link #sort()} was called, and
   * is also available if it threw an exception, in which case the tree contains all values, but
   * not necessarily in order.
   *
   * @return the root of the sorted tree, or {@code null} if there is none
   */
  Node result() {
    return result;
  }

  /**
   * Sorts the tree, which makes the result available.
   *
   * @throws RuntimeException if the comparator throws, in which case the result contains all values, in an unspecified order
   */
  void sort() {
    try {
      sortLeaves();
      mergeLeaves();
    }
    catch(RuntimeException | Error e) {
      try {
        recover();
      }
      catch(RuntimeException | Error t) {
        e.addSuppressed(t);
      }

      throw e;
    }

    result = root.withLeaves(owner, Arrays.asList(cur).iterator());
  }

  private static void collect(Node node, List<Node> leaves) {
    if(node.isLeaf()) {
      leaves.add(node);
      return;
    }

    for(int i = 0; i < node.getUsedSlots(); i++) {
      collect(node.getNode(i), leaves);
    }
  }

  /*
   * Sorts the leaves in chunks of chunkLeaves leaves, each of which becomes a sorted run. A
   * chunk is copied to a scratch array, which is sorted, after which its values are written
   * back to its leaves, which have their values centered in their arrays, so that the values
   * of a leaf never wrap around the end of its array.
   *
   * The leaves of a chunk are not changed until the chunk is sorted, so if the comparator
   * throws, all values are still in their leaves. A leaf that is not owned is not changed
   * at all, its values are written to a new leaf instead.
   */
  private void sortLeaves() {
    phase = LEAVES;

    int largest = 0;

    for(int start = 0; start < leafCount; start += chunkLeaves) {
      int total = 0;

      for(int p = start; p < Math.min(leafCount, start + chunkLeaves); p++) {
        total += counts[p];
      }

      largest = Math.max(largest, total);
    }

    scratch = new Object[largest];

    for(int start = 0; start < leafCount; start += chunkLeaves) {
      int end = Math.min(leafCount, start + chunkLeaves);
      int total = 0;

      for(int p = start; p < end; p++) {
        cur[p].copyValuesTo(scratch, total);

        total += counts[p];
      }

      Arrays.sort(scratch, 0, total, sortComparator);

      int offset = 0;

      for(int p = start; p < end; p++) {
        Node in = cur[p];
        Node out = in.isOwnedBy(owner) ? in : Node.empty(owner, capacity);
        Object[] array = out.valuesArray();
        int count = counts[p];
        int first = (capacity - count) >>> 1;

        if(out == in) {
          Arrays.fill(array, null);
        }

        System.arraycopy(scratch, offset, array, first, count);

        out.setLeafRange(first, count);

        next[p] = out;
        offset += count;
      }

      done = end;
    }

    scratch = null;

    swap();
  }

  private void mergeLeaves() {
    phase = MERGE;

    int runLeaves = chunkLeaves;

    while(runLeaves < leafCount) {
      int groupLeaves = (int)Math.min((long)runLeaves * width, leafCount);

      for(int start = 0; start < leafCount; start += groupLeaves) {
        mergeGroup(start, Math.min(leafCount, start + groupLeaves), runLeaves);
      }

      swap();

      runLeaves = groupLeaves;
    }
  }

  private void swap() {
    Node[] t = cur;

    cur = next;
    next = t;
  }

  /*
   * Merges the runs of runLeaves leaves in the given range of leaves, into the same range of
   * leaves of the next array. Leaves that are not changed (because they have no other run to
   * merge with, or because the runs are in order already) are copied as is.
   */
  private void mergeGroup(int start, int end, int runLeaves) {
    groupEnd = end;
    outPos = start;
    outNode = null;
    outArray = null;

    int count = 0;

    for(int s = start; s < end; s += runLeaves) {
      runs[count++].init(s, Math.min(end, s + runLeaves));
    }

    runCount = count;

    if(count == 1 || isInOrder()) {
      System.arraycopy(cur, start, next, start, end - start);

      outPos = end;

      return;
    }

    if(count == 2) {
      merge2();
    }
    else {
      mergeMany();
    }

    assert outPos == end && outArray == null : "group not completely written: " + outPos + " of " + end;
  }

  private boolean isInOrder() {
    for(int i = 1; i < runCount; i++) {
      if(comparator.compare(runs[i - 1].last(), runs[i].first()) > 0) {
        return false;
      }
    }

    return true;
  }

  private void merge2() {
    Run a = runs[0];
    Run b = runs[1];
    int winsA = 0;
    int winsB = 0;

    while(!a.done && !b.done) {
      if(comparator.compare(a.head, b.head) <= 0) {
        emit(a.head);
        a.advance();

        winsB = 0;

        if(++winsA >= MIN_GALLOP && !a.done) {
          copy(a, countBefore(a, b));

          winsA = 0;
        }
      }
      else {
        emit(b.head);
        b.advance();

        winsA = 0;

        if(++winsB >= MIN_GALLOP && !b.done) {
          copy(b, countBefore(b, a));

          winsB = 0;
        }
      }
    }

    drain(a);
    drain(b);
  }

  /*
   * Merges the runs using a loser tree: a tournament between the runs, in which every node of
   * the tree remembers the loser of its match, and the winner is the run with the smallest head.
   * After the winner gave up its head, only the matches on the path from the winner to the root
   * must be replayed, which takes one comparison per level. A run that has no values left loses
   * every match, without comparing.
   *
   * The nodes of the tree are numbered as in a heap, with the runs as the leaves, in positions
   * runCount up to 2 * runCount - 1, so that this works for any number of runs.
   */
  private void mergeMany() {
    int count = runCount;

    for(int i = 0; i < count; i++) {
      winners[count + i] = runs[i];
    }

    for(int i = count - 1; i >= 1; i--) {
      Run a = winners[2 * i];
      Run b = winners[2 * i + 1];

      if(less(b, a)) {
        winners[i] = b;
        losers[i] = a;
      }
      else {
        winners[i] = a;
        losers[i] = b;
      }
    }

    Run winner = winners[1];
    Run streak = null;
    int streakLength = 0;
    int active = count;

    while(active > 1) {
      emit(winner.head);
      winner.advance();

      if(!winner.done) {
        if(winner == streak) {
          streakLength++;
        }
        else {
          streak = winner;
          streakLength = 1;
        }

        if(streakLength >= MIN_GALLOP) {
          Run second = secondBest(winner, count);

          if(second != null) {
            copy(winner, countBefore(winner, second));
          }

          streakLength = 0;
        }
      }

      if(winner.done) {
        active--;
      }

      Run candidate = winner;

      for(int node = (count + winner.number) >> 1; node >= 1; node >>= 1) {
        Run loser = losers[node];

        if(less(loser, candidate)) {
          losers[node] = candidate;
          candidate = loser;
        }
      }

      winner = candidate;
    }

    drain(winner);
  }

  /*
   * Run a is less than run b if its head sorts before that of b, or if they are equal and a is
   * the earlier run, which keeps the sort stable. A run without values is never less.
   */
  private boolean less(Run a, Run b) {
    if(a.done) {
      return false;
    }
    if(b.done) {
      return true;
    }

    int c = comparator.compare(a.head, b.head);

    return c < 0 || (c == 0 && a.number < b.number);
  }

  /*
   * Returns the best of the runs that lost against the winner, which is the run with the
   * smallest head, apart from the winner itself, or null if there is none. The nodes on the
   * path from the winner to the root of the loser tree hold the best run of every part of the
   * tree the winner does not belong to.
   */
  private Run secondBest(Run winner, int count) {
    Run best = null;

    for(int node = (count + winner.number) >> 1; node >= 1; node >>= 1) {
      Run loser = losers[node];

      if(!loser.done && (best == null || less(loser, best))) {
        best = loser;
      }
    }

    return best;
  }

  /*
   * Returns how many of the values of a run, from its current one on, and not beyond its current
   * leaf, come before the head of the other run (also when they are equal, if the run is the
   * earlier of the two, which keeps the sort stable), which is a binary search, as the values of a
   * run are sorted.
   */
  private int countBefore(Run run, Run other) {
    boolean winsTies = run.number < other.number;
    int low = 0;
    int high = run.limit - run.index;

    while(low < high) {
      int middle = (low + high) >>> 1;
      int c = comparator.compare(run.array[run.index + middle], other.head);

      if(c < 0 || (c == 0 && winsTies)) {
        low = middle + 1;
      }
      else {
        high = middle;
      }
    }

    return low;
  }

  /*
   * Writes all values that are left in a run, which needs no comparisons and is done in blocks.
   */
  private void drain(Run run) {
    while(!run.done) {
      copy(run, run.limit - run.index);
    }
  }

  /*
   * Writes the given number of values of a run, from its current one on, which must all be in
   * its current leaf, and moves the run past them. This is done in pieces, with the run moved
   * past every piece, so the values are always either written or still in the run.
   */
  private void copy(Run run, int count) {
    int remaining = count;

    while(remaining > 0) {
      if(outArray == null) {
        beginLeaf();
      }

      int piece = Math.min(remaining, outLimit - outIndex);

      System.arraycopy(run.array, run.index, outArray, outIndex, piece);

      outIndex += piece;
      remaining -= piece;

      run.skip(piece);

      if(outIndex == outLimit) {
        endLeaf();
      }
    }
  }

  /*
   * Called when the comparator threw: completes the tree with all values, in an unspecified order,
   * making the result available.
   */
  private void recover() {
    if(phase == LEAVES) {
      System.arraycopy(cur, done, next, done, leafCount - done);  // leaves that were not sorted yet were not changed
    }
    else {
      for(int i = 0; i < runCount; i++) {
        drain(runs[i]);  // the values that were not written yet, as they are
      }

      System.arraycopy(cur, groupEnd, next, groupEnd, leafCount - groupEnd);
    }

    result = root.withLeaves(owner, Arrays.asList(next).iterator());
  }

  private void emit(Object value) {
    if(outArray == null) {
      beginLeaf();
    }

    outArray[outIndex++] = value;

    if(outIndex == outLimit) {
      endLeaf();
    }
  }

  private void endLeaf() {
    next[outPos++] = outNode;

    outNode.setLeafRange(outStart, outLimit - outStart);
    outNode = null;
    outArray = null;
  }

  private void beginLeaf() {
    int count = counts[outPos];

    outNode = acquire();
    outArray = outNode.valuesArray();
    outStart = (capacity - count) >>> 1;
    outIndex = outStart;
    outLimit = outStart + count;
  }

  /*
   * Returns a node with an empty array, either one that is recycled, or a new one.
   */
  private Node acquire() {
    if(poolSize == 0) {
      return Node.empty(owner, capacity);
    }

    Node node = pool[--poolSize];

    pool[poolSize] = null;

    Arrays.fill(node.valuesArray(), null);

    return node;
  }

  private void release(Node node) {
    if(poolSize == pool.length) {
      pool = Arrays.copyOf(pool, 2 * poolSize);
    }

    pool[poolSize++] = node;
  }

  /*
   * A cursor over the values of a run of leaves, which gives the leaves it has read all values
   * of back to the pool.
   */
  private final class Run {
    final int number;

    int leaf;
    int end;
    Object[] array;
    int index;
    int limit;
    Object head;
    boolean done;

    Run(int number) {
      this.number = number;
    }

    void init(int start, int end) {
      this.leaf = start;
      this.end = end;
      this.done = false;

      load();
    }

    Object first() {
      Node node = cur[leaf];

      return node.valuesArray()[node.valuesRotation()];
    }

    Object last() {
      Node node = cur[end - 1];

      return node.valuesArray()[node.valuesRotation() + node.getUsedSlots() - 1];
    }

    void advance() {
      skip(1);
    }

    /*
     * Moves past the given number of values, which are all in the current leaf.
     */
    void skip(int count) {
      index += count;

      if(index < limit) {
        head = array[index];
        return;
      }

      release(cur[leaf]);

      if(++leaf < end) {
        load();
      }
      else {
        done = true;
        array = null;
        head = null;
      }
    }

    private void load() {
      Node node = cur[leaf];

      array = node.valuesArray();
      index = node.valuesRotation();
      limit = index + node.getUsedSlots();
      head = array[index];
    }
  }
}
