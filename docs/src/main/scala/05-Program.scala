/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

import scala.language.implicitConversions

import cats.effect.*
import cats.effect.unsafe.implicits.global

import ldbc.dsl.*
import ldbc.dsl.codec.*

import ldbc.catseffect.*
import ldbc.catseffect.given
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL

@main def program5(): Unit =

  enum Status:
    case Active, InActive

  given Encoder[Status] = Encoder[Boolean].contramap {
    case Status.Active   => true
    case Status.InActive => false
  }

  val program1: DBIO[Int] =
    sql"INSERT INTO user (name, email, status) VALUES (${ "user 1" }, ${ "user@example.com" }, ${ Status.Active })".update

  given Decoder[Status] = Decoder[Boolean].map {
    case true  => Status.Active
    case false => Status.InActive
  }

  val program2: DBIO[(String, String, Status)] =
    sql"SELECT name, email, status FROM user WHERE id = 1".query[(String, String, Status)].unsafe

  val dataSource = MySQLDataSource
    .build[IO]("127.0.0.1", 13306, "ldbc")
    .setPassword("password")
    .setDatabase("sandbox_db")
    .setSSL(SSL.Trusted)

  def connector = Connector.fromDataSource(dataSource)

  (program1.commit(connector) *> program2.readOnly(connector).map(println(_)))
    .unsafeRunSync()
