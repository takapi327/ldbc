/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl

import ldbc.dsl.exception.CallSiteTrace

class CallSiteTest extends munit.FunSuite:

  private def capture(using site: CallSite): CallSite = site

  private def captureInAMethod(): CallSite = capture

  private object Repository:
    def find(): CallSite = capture

  test("the given CallSite points at the file and the line of the call") {
    val first  = capture
    val second = capture
    assertEquals(first.file, "CallSiteTest.scala")
    assertEquals(second.line, first.line + 1)
  }

  test("the given CallSite names the enclosing class and method") {
    val site = captureInAMethod()
    assertEquals(site.className, "ldbc.dsl.CallSiteTest")
    assertEquals(site.methodName, "captureInAMethod")
  }

  test("the binary name of an enclosing object follows the JVM naming") {
    val site = Repository.find()
    assertEquals(site.className, "ldbc.dsl.CallSiteTest$Repository$")
    assertEquals(site.methodName, "find")
  }

  test("attach adds a CallSiteTrace whose only frame is the call site") {
    val site  = captureInAMethod()
    val error = new RuntimeException("boom")
    CallSiteTrace.attach(error, "readOnly", site)

    val traces = error.getSuppressed.toList.collect { case trace: CallSiteTrace => trace }
    assertEquals(traces.map(_.label), List("readOnly"))
    assertEquals(traces.head.site, site)
    assertEquals(traces.head.getMessage, s"readOnly was called at CallSiteTest.scala:${ site.line }")

    val frames = traces.head.getStackTrace.toList
    assertEquals(frames.size, 1)
    assertEquals(frames.head.getClassName, "ldbc.dsl.CallSiteTest")
    assertEquals(frames.head.getMethodName, "captureInAMethod")
    assertEquals(frames.head.getFileName, "CallSiteTest.scala")
    assertEquals(frames.head.getLineNumber, site.line)
  }

  test("attach does not add the same call site twice") {
    val site  = captureInAMethod()
    val error = new RuntimeException("boom")
    CallSiteTrace.attach(error, "unsafe", site)
    CallSiteTrace.attach(error, "unsafe", site)
    CallSiteTrace.attach(error, "readOnly", site)
    assertEquals(
      error.getSuppressed.toList.collect { case trace: CallSiteTrace => trace.label },
      List("unsafe", "readOnly")
    )
  }

  test("attach leaves fatal errors untouched") {
    val error = new StackOverflowError("fatal")
    CallSiteTrace.attach(error, "readOnly", captureInAMethod())
    assert(error.getSuppressed.isEmpty)
  }
