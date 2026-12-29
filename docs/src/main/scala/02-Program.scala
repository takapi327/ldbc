/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

import cats.effect.*
import cats.effect.unsafe.implicits.global

import ldbc.dsl.*

import ldbc.catseffect.*
import ldbc.catseffect.given
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL

@main def program2(): Unit =

  // #program
  val program: DBIO[Option[Int]] = sql"SELECT 2".query[Int].to[Option]
  // #program

  // #connection
  val dataSource = MySQLDataSource
    .build[IO]("127.0.0.1", 13306, "ldbc")
    .setPassword("password")
    .setDatabase("sandbox_db")
    .setSSL(SSL.Trusted)

  def connector = Connector.fromDataSource(dataSource)
  // #connection

  // #run
  program
    .readOnly(connector)
    .map(println(_))
    .unsafeRunSync()
  // Some(2)
  // #run
