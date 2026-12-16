/**
 * Module containing common testing classes.
 */
module org.int4.common.test {
  exports org.int4.common.test;
  exports org.int4.common.test.explorer;

  /*
   * This module's production code requires JUnit, so JUnit runs as a named
   * module during tests rather than in the unnamed module. Surefire's automatic
   * --add-opens ...=ALL-UNNAMED therefore does not give JUnit access to test
   * classes here, and the packages containing tests must be opened explicitly
   * to org.junit.platform.commons:
   *
   * - org.int4.common.test contains ArchitectureTest;
   * - org.int4.common.test.explorer contains tests that reflectively access
   *   @Action and @Assertion methods.
   */
  opens org.int4.common.test to org.junit.platform.commons;
  opens org.int4.common.test.explorer to org.junit.platform.commons;

  requires transitive org.int4.common.function;
  requires org.junit.jupiter.api;
  requires org.assertj.core;
  requires org.junit.jupiter.params;
  requires org.junit.platform.commons;
  requires org.opentest4j;
}
