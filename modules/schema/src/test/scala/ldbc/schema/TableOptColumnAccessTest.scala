/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.schema

import ldbc.statement.Select

case class Avatar(p1: Long, data: Option[Array[Byte]])

class AvatarTable extends Table[Avatar]("avatar"):
  def p1:   Column[Long]                = column[Long]("p1")
  def data: Column[Option[Array[Byte]]] = column[Option[Array[Byte]]]("data")

  override def * : Column[Avatar] = (p1 *: data).to[Avatar]

class TableOptColumnAccessTest extends munit.FunSuite:

  private val query     = TableQuery[TestTable]
  private val joinQuery = TableQuery[JoinTestTable]

  private val join = query.leftJoin(joinQuery).on((test, joinTest) => test.p1 === joinTest.p1)

  test("the optional side of a left join is a Selectable") {
    join.select { (_, joinTest) =>
      assert(joinTest.isInstanceOf[Selectable])
      joinTest.p1
    }
  }

  test("the columns of the optional side of a left join are optional, and an optional column stays one Option") {
    val p1: Select[?, Option[Long]]   = join.select((_, joinTest) => joinTest.p1)
    val p3: Select[?, Option[String]] = join.select((_, joinTest) => joinTest.p3)
    assertEquals(p1.statement, "SELECT join_test.`p1` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1`")
    assertEquals(p3.statement, "SELECT join_test.`p3` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1`")
  }

  test("a field that the model does not have is reported as a missing member on the optional side") {
    val errors = compileErrors("join.select((_, joinTest) => joinTest.nmae)")
    assert(errors.contains("value nmae is not a member of"), errors)
  }

  test("an optional binary column on the optional side of a left join stays an optional binary") {
    val avatars = TableQuery[AvatarTable]
    val data: Select[?, Option[Array[Byte]]] =
      query.leftJoin(avatars).on((test, avatar) => test.p1 === avatar.p1).select((_, avatar) => avatar.data)
    assert(data.statement.startsWith("SELECT avatar.`data` FROM"), data.statement)
  }
