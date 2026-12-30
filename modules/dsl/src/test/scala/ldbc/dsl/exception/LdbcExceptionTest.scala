/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.exception

class LdbcExceptionTest extends munit.FunSuite:

  private val statement = "SELECT `id` FROM `user` WHERE `id` = ?"

  test("UnexpectedEnd carries the statement and shows it in the message") {
    val exception = new UnexpectedEnd("Expected ResultSet to have at least one row.", Some(statement))
    assertEquals(exception.sql, Some(statement))
    assert(exception.getMessage.contains(statement), exception.getMessage)
  }

  test("UnexpectedContinuation carries the statement and shows it in the message") {
    val exception =
      new UnexpectedContinuation("Expected ResultSet exhaustion, but more rows were available.", Some(statement))
    assertEquals(exception.sql, Some(statement))
    assert(exception.getMessage.contains(statement), exception.getMessage)
  }

  test("DecodeFailureException shows the statement even without a cause") {
    val exception = new DecodeFailureException("boom", 1, statement)
    assertEquals(exception.sql, Some(statement))
    assert(exception.getMessage.contains(statement), exception.getMessage)
  }

  test("getMessage is plain text by default, without emoji or ANSI colours") {
    List(
      new UnexpectedEnd("no rows", Some(statement)),
      new UnexpectedContinuation("more rows", Some(statement)),
      new DecodeFailureException("boom", 1, statement, Some(new RuntimeException("cause")))
    ).foreach { exception =>
      val message = exception.getMessage
      assert(!message.contains("🔥"), message)
      assert(!message.contains("\u001b"), message)
      assertEquals(exception.render(decorated = false), message)
    }
  }

  test("render with decoration keeps the emoji margin and the ANSI colours") {
    val decorated = new UnexpectedEnd("no rows", Some(statement)).render(decorated = true)
    assert(decorated.contains("🔥"), decorated)
    assert(decorated.contains("\u001b"), decorated)
  }
