/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl

import ldbc.dsl.codec.Decoder

class QueryAsTest extends munit.FunSuite:

  case class CityView(city: String, country: Option[String])

  private val named: Query[(city: String, country: Option[String])] =
    Query.Impl("SELECT city, country FROM t", Nil, Decoder[(city: String, country: Option[String])])

  test("a named tuple result is mapped to a case class whose fields have the same names and types") {
    val view: Query[CityView] = named.as[CityView]
    assert(view.isInstanceOf[Query.Impl[?]])
  }

  test("a named tuple result whose names differ from the case class does not compile") {
    val errors = compileErrors(
      """Query.Impl("", Nil, Decoder[(name: String, country: Option[String])]).as[CityView]"""
    )
    assert(errors.contains("Cannot prove that"), errors)
  }

  test("a named tuple result whose types differ from the case class does not compile") {
    val errors = compileErrors(
      """Query.Impl("", Nil, Decoder[(city: String, country: String)]).as[CityView]"""
    )
    assert(errors.contains("Cannot prove that"), errors)
  }

  test("a plain tuple result cannot be mapped by name") {
    val errors = compileErrors("""Query.Impl("", Nil, Decoder[(String, Option[String])]).as[CityView]""")
    assert(errors.contains("Cannot prove that"), errors)
  }
