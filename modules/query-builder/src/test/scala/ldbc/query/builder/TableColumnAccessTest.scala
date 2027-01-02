/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import ldbc.dsl.codec.Codec

import ldbc.statement.{ Column, Select }

class TableColumnAccessTest extends munit.FunSuite:

  case class City(id: Long, name: String, district: Option[String])
  object City:
    given Codec[City] = Codec.derived[City]

  private given city: Table[City] = Table.derived[City]

  case class Avatar(id: Long, data: Option[Array[Byte]])
  object Avatar:
    given Codec[Avatar] = Codec.derived[Avatar]
    given Table[Avatar] = Table.derived[Avatar]

  test("a table is a Selectable whose fields are the columns of the model") {
    assert(city.isInstanceOf[Selectable])
    val id:       Column[Long]           = city.id
    val name:     Column[String]         = city.name
    val district: Column[Option[String]] = city.district
    assertEquals(List(id.name, name.name, district.name), List("`id`", "`name`", "`district`"))
  }

  test("a field that the model does not have is reported as a missing member") {
    val errors = compileErrors("city.nmae")
    assert(errors.contains("value nmae is not a member of"), errors)
  }

  test("the columns of the optional side of a left join are optional") {
    val join = mysql.TableQuery[City].leftJoin(mysql.TableQuery[City]).on((a, b) => a.id === b.id)
    val id:       Select[?, Option[Long]]   = join.select((_, b) => b.id)
    val district: Select[?, Option[String]] = join.select((_, b) => b.district)
    assert(id.statement.startsWith("SELECT city.`id` FROM"), id.statement)
    assert(district.statement.startsWith("SELECT city.`district` FROM"), district.statement)
  }

  test("a field that the model does not have is reported as a missing member on the optional side") {
    val errors = compileErrors(
      "mysql.TableQuery[City].leftJoin(mysql.TableQuery[City]).on((a, b) => a.id === b.id).select((_, b) => b.nmae)"
    )
    assert(errors.contains("value nmae is not a member of"), errors)
  }

  test("an optional binary column on the optional side of a left join stays an optional binary") {
    val join = mysql.TableQuery[City].leftJoin(mysql.TableQuery[Avatar]).on((c, a) => c.id === a.id)
    val data: Select[?, Option[Array[Byte]]] = join.select((_, avatar) => avatar.data)
    assert(data.statement.startsWith("SELECT avatar.`data` FROM"), data.statement)
  }
