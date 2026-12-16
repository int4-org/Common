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
import java.util.Collections;
import java.util.Comparator;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BTreeListSortTest {
  private static final int[][] SHAPES = {{8, 8}, {16, 16}, {32, 64}};
  private static final int[] SIZES = {2, 3, 7, 8, 9, 15, 16, 17, 100, 1000, 3000};

  private enum Data { RANDOM, SORTED, REVERSE, EQUAL, FEW_DISTINCT, NEARLY_SORTED }

  private record Item(int key, int id) {}

  private static final Comparator<Item> BY_KEY = Comparator.comparingInt(Item::key);

  @ParameterizedTest
  @CsvSource({"2,1", "3,2", "4,3", "8,16", "16,64", "16,1", "2,64", "5,7"})
  void shouldSortLikeArrayList(int width, int chunk) {
    for(int[] shape : SHAPES) {
      for(int size : SIZES) {
        for(Data data : Data.values()) {
          for(boolean edited : new boolean[] {false, true}) {
            List<Integer> values = values(data, size, size * 31L + width);
            List<Integer> mirror = new ArrayList<>(values);
            BTreeList<Integer> list = edited ? edited(shape, mirror, size) : bulk(shape, values);

            if(edited) {
              mirror = new ArrayList<>(list);
            }

            list.sort(null, width, chunk);
            mirror.sort(null);

            assertSameAs(list, mirror, "width " + width + ", chunk " + chunk + ", shape " + shape[0] + "/" + shape[1] + ", size " + size + ", " + data + ", edited " + edited);
          }
        }
      }
    }
  }

  @ParameterizedTest
  @CsvSource({"2,1", "3,2", "4,3", "8,16", "16,64", "16,1", "2,64", "5,7"})
  void shouldSortAndKeepEqualElementsInTheirOrder(int width, int chunk) {
    for(int[] shape : SHAPES) {
      for(int size : SIZES) {
        Random random = new Random(size + width);
        List<Item> items = new ArrayList<>();

        for(int i = 0; i < size; i++) {
          items.add(new Item(random.nextInt(Math.max(2, size / 10)), i));
        }

        BTreeList<Item> list = new BTreeList<>(shape[0], shape[1], items);

        list.sort(BY_KEY, width, chunk);
        items.sort(BY_KEY);

        assertThat(list).containsExactlyElementsOf(items);  // identical order means that equal keys stayed in order, as List.sort is stable too
      }
    }
  }

  @Test
  void shouldSortUsingTheDefaultSettings() {
    for(int[] shape : SHAPES) {
      for(Data data : new Data[] {Data.RANDOM, Data.REVERSE, Data.NEARLY_SORTED, Data.FEW_DISTINCT}) {
        List<Integer> values = values(data, 150000, 1);
        BTreeList<Integer> list = new BTreeList<>(shape[0], shape[1], values);

        list.sort(Comparator.reverseOrder());
        values.sort(Comparator.reverseOrder());

        assertSameAs(list, values, "default settings, shape " + shape[0] + "/" + shape[1] + ", " + data);
      }
    }
  }

  @Test
  void shouldSortSmallListsThatAreASingleLeaf() {
    for(int size = 0; size <= 20; size++) {
      List<Integer> values = values(Data.RANDOM, size, size);
      BTreeList<Integer> list = new BTreeList<>(values);

      list.sort(null);
      values.sort(null);

      assertSameAs(list, values, "size " + size);
    }
  }

  @Test
  void shouldSortAgainWithoutChanges() {
    BTreeList<Integer> list = new BTreeList<>(8, 8, values(Data.RANDOM, 2000, 5));

    list.sort(null);

    List<Integer> once = new ArrayList<>(list);

    list.sort(null);

    assertSameAs(list, once, "second sort");
  }

  @Test
  void shouldStayUsableAfterSorting() {
    for(int[] shape : SHAPES) {
      List<Integer> values = values(Data.RANDOM, 3000, 9);
      BTreeList<Integer> list = new BTreeList<>(shape[0], shape[1], values);
      Random random = new Random(shape[1]);

      list.sort(null);
      values.sort(null);

      for(int i = 0; i < 6000; i++) {
        int index = random.nextInt(values.size() + 1);

        if(i % 3 == 0 && !values.isEmpty()) {
          index = Math.min(index, values.size() - 1);

          assertThat(list.remove(index)).isEqualTo(values.remove(index));
        }
        else {
          Integer value = random.nextInt();

          list.add(index, value);
          values.add(index, value);
        }
      }

      assertSameAs(list, values, "after sort and changes, shape " + shape[0] + "/" + shape[1]);

      list.sort(null);
      values.sort(null);

      assertSameAs(list, values, "after sorting again, shape " + shape[0] + "/" + shape[1]);
    }
  }

  @Test
  void shouldNotChangeAClonedListWhenSortingTheOriginalOrTheClone() {
    for(int[] shape : SHAPES) {
      List<Integer> values = values(Data.RANDOM, 3000, 11);
      BTreeList<Integer> list = new BTreeList<>(shape[0], shape[1], values);
      BTreeList<Integer> clone = list.clone();
      BTreeList<Integer> snapshot = list.snapshot();

      list.sort(null);

      List<Integer> sorted = new ArrayList<>(values);

      sorted.sort(null);

      assertSameAs(list, sorted, "original, shape " + shape[0] + "/" + shape[1]);
      assertSameAs(clone, values, "clone, shape " + shape[0] + "/" + shape[1]);
      assertSameAs(snapshot, values, "snapshot, shape " + shape[0] + "/" + shape[1]);

      clone.sort(Comparator.reverseOrder());

      List<Integer> reversed = new ArrayList<>(values);

      reversed.sort(Comparator.reverseOrder());

      assertSameAs(clone, reversed, "sorted clone, shape " + shape[0] + "/" + shape[1]);
      assertSameAs(list, sorted, "original after sorting clone, shape " + shape[0] + "/" + shape[1]);
      assertSameAs(snapshot, values, "snapshot after sorting clone, shape " + shape[0] + "/" + shape[1]);
    }
  }

  @Test
  void shouldRejectSortingAFrozenList() {
    BTreeList<Integer> list = new BTreeList<>(8, 8, values(Data.RANDOM, 100, 3));

    list.freeze();

    assertThatThrownBy(() -> list.sort(null)).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void shouldMakeIteratorsFailAfterSorting() {
    BTreeList<Integer> list = new BTreeList<>(8, 8, values(Data.RANDOM, 100, 3));
    Iterator<Integer> iterator = list.iterator();
    ListIterator<Integer> listIterator = list.listIterator(50);

    iterator.next();
    listIterator.next();
    list.sort(null);

    assertThatThrownBy(iterator::next).isInstanceOf(ConcurrentModificationException.class);
    assertThatThrownBy(() -> listIterator.set(1)).isInstanceOf(ConcurrentModificationException.class);
  }

  @ParameterizedTest
  @CsvSource({"2,1", "3,2", "8,16", "16,64", "16,1"})
  void shouldKeepAllElementsWhenTheComparatorThrows(int width, int chunk) {
    for(int[] shape : SHAPES) {
      for(boolean edited : new boolean[] {false, true}) {
        for(boolean shared : new boolean[] {false, true}) {
          int failures = 0;

          for(int limit = 1; limit < 60000; limit += 1 + limit / 7) {
            List<Integer> values = values(Data.RANDOM, 3000, limit);
            List<Integer> mirror = new ArrayList<>(values);
            BTreeList<Integer> list = edited ? edited(shape, mirror, 3000) : bulk(shape, values);
            List<Integer> before = new ArrayList<>(list);
            BTreeList<Integer> clone = shared ? list.clone() : null;
            ThrowingComparator comparator = new ThrowingComparator(limit);
            String context = "width " + width + ", chunk " + chunk + ", shape " + shape[0] + "/" + shape[1] + ", edited " + edited + ", shared " + shared + ", limit " + limit;

            try {
              list.sort(comparator, width, chunk);

              List<Integer> sorted = new ArrayList<>(before);

              sorted.sort(null);

              assertSameAs(list, sorted, context + " (completed)");
            }
            catch(IllegalStateException e) {
              failures++;

              assertThat(e).hasMessage("boom");

              /*
               * Not sorted, but all elements must still be there, and the list must still work
               */

              assertThat(list).as(context).hasSameSizeAs(before).containsExactlyInAnyOrderElementsOf(before);

              List<Integer> now = new ArrayList<>(list);

              for(int i = 0; i < now.size(); i++) {
                assertThat(list.get(i)).as(context + " at " + i).isEqualTo(now.get(i));
              }

              list.add(0, 5);
              list.add(now.size() / 2, 6);
              list.remove(list.size() - 1);

              now.add(0, 5);
              now.add(now.size() / 2, 6);
              now.remove(now.size() - 1);

              assertSameAs(list, now, context + " (changed after the failure)");

              list.sort(null);
              now.sort(null);

              assertSameAs(list, now, context + " (sorted after the failure)");
            }

            if(clone != null) {
              assertSameAs(clone, before, context + " (clone)");
            }
          }

          assertThat(failures).as("number of failed sorts").isGreaterThan(10);
        }
      }
    }
  }

  @Test
  void shouldKeepAllElementsWhenElementsAreNotComparable() {
    for(int[] shape : SHAPES) {
      List<Object> values = new ArrayList<>();

      for(int i = 0; i < 2000; i++) {
        values.add(i == 1700 ? new Object() : Integer.valueOf(i % 97));
      }

      BTreeList<Object> list = new BTreeList<>(shape[0], shape[1], values);

      assertThatThrownBy(() -> list.sort(null)).isInstanceOf(ClassCastException.class);

      assertThat(list).hasSize(2000).containsExactlyInAnyOrderElementsOf(values);

      for(int i = 0; i < list.size(); i++) {
        list.get(i);
      }
    }
  }

  private static void assertSameAs(BTreeList<?> list, List<?> expected, String context) {
    assertThat(list.size()).as(context + ": size").isEqualTo(expected.size());

    Iterator<?> iterator = list.iterator();

    for(int i = 0; i < expected.size(); i++) {
      assertThat(iterator.hasNext()).as(context + ": hasNext at " + i).isTrue();
      assertThat(iterator.next()).as(context + ": next at " + i).isEqualTo(expected.get(i));
    }

    assertThat(iterator.hasNext()).as(context + ": hasNext at the end").isFalse();

    for(int i = 0; i < expected.size(); i += 1 + i / 100) {
      assertThat(list.get(i)).as(context + ": get " + i).isEqualTo(expected.get(i));
    }

    ListIterator<?> backwards = list.listIterator(list.size());

    for(int i = expected.size() - 1; i >= 0; i--) {
      assertThat(backwards.previous()).as(context + ": previous at " + i).isEqualTo(expected.get(i));
    }
  }

  private static BTreeList<Integer> bulk(int[] shape, List<Integer> values) {
    return new BTreeList<>(shape[0], shape[1], values);
  }

  /*
   * Builds a list with many inserts and removals at the start, the end and random places,
   * which leaves leaves of varying fullness, some of which wrap around the end of their
   * arrays.
   */
  private static BTreeList<Integer> edited(int[] shape, List<Integer> values, int size) {
    Random random = new Random(size * 7L + shape[1]);
    BTreeList<Integer> list = new BTreeList<>(shape[0], shape[1]);

    for(int i = 0; i < size + size / 3; i++) {
      Integer value = i < values.size() ? values.get(i) : random.nextInt(100000);
      int index = switch(random.nextInt(4)) {
        case 0 -> 0;
        case 1 -> list.size();
        default -> random.nextInt(list.size() + 1);
      };

      list.add(index, value);
    }

    for(int i = 0; i < size / 3; i++) {
      list.remove(random.nextInt(list.size()));
    }

    return list;
  }

  private static List<Integer> values(Data data, int size, long seed) {
    Random random = new Random(seed);
    List<Integer> values = new ArrayList<>(size);

    for(int i = 0; i < size; i++) {
      values.add(switch(data) {
        case RANDOM -> random.nextInt();
        case SORTED, REVERSE, NEARLY_SORTED -> i;
        case EQUAL -> 7;
        case FEW_DISTINCT -> random.nextInt(5);
      });
    }

    if(data == Data.REVERSE) {
      Collections.reverse(values);
    }
    if(data == Data.NEARLY_SORTED) {
      for(int i = 0; i < size / 50; i++) {
        Collections.swap(values, random.nextInt(size), random.nextInt(size));
      }
    }

    return values;
  }

  private static class ThrowingComparator implements Comparator<Integer> {
    private final int limit;

    private int calls;

    ThrowingComparator(int limit) {
      this.limit = limit;
    }

    @Override
    public int compare(Integer a, Integer b) {
      if(++calls == limit) {
        throw new IllegalStateException("boom");
      }

      return Integer.compare(a, b);
    }
  }
}
