/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl

import ldbc.Connector

class DBIOOpsTest extends munit.FunSuite:

  private val connector: Connector[Option] = new Connector[Option]:
    override def run[A](dbio: DBIO[A]): Option[A] = None

  test("execute runs the action through the connector") {
    assertEquals(DBIO.pure(1).execute(connector), None)
  }
