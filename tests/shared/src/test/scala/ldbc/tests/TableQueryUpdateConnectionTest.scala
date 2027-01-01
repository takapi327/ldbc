/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import scala.concurrent.Future

import cats.data.NonEmptyList

import cats.effect.*

import munit.*

import ldbc.dsl.*

import ldbc.query.builder.mysql.TableQuery

import ldbc.connector.*

import ldbc.fx.Fx
import ldbc.tests.model.*
import ldbc.Connector

import zio.Task

class LdbcTableQueryUpdateConnectionTest extends TableQueryUpdateConnectionTest[IO] with IODatabaseSuite:

  override def prefix: "jdbc" | "ldbc" = "ldbc"

  private val datasource = MySQLDataSource
    .build[IO](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
    .setPassword(MySQLTestConfig.password)
    .setDatabase("world2")
    .setSSL(SSL.Trusted)

  override def connector: Connector[IO] = Connector.fromDataSource(datasource)

class MysqlTableQueryUpdateConnectionTest extends TableQueryUpdateConnectionTest[IO] with IODatabaseSuite:
  import ldbc.catseffect.concurrentIO
  import ldbc.catseffect.Connector as MysqlConnector
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  override def prefix: "mysql" = "mysql"

  private val datasource = MySQLDataSource
    .build[IO](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
    .setPassword(MySQLTestConfig.password)
    .setDatabase("world2")
    .setSSL(MysqlSSL.Trusted)

  override def connector: Connector[IO] = MysqlConnector.fromDataSource(datasource)

class MysqlFxTableQueryUpdateConnectionTest extends TableQueryUpdateConnectionTest[Fx] with FxDatabaseSuite:
  import ldbc.fx.concurrentFx
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL
  import ldbc.tests.TestConnector as MysqlConnector

  override def prefix: "mysql" = "mysql"

  override def connector: Connector[Fx] =
    MysqlConnector.fromDataSource(
      MySQLDataSource
        .build[Fx](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world2")
        .setSSL(MysqlSSL.Trusted)
    )

class MysqlFutureTableQueryUpdateConnectionTest extends TableQueryUpdateConnectionTest[Future] with FutureDatabaseSuite:
  import ldbc.fx.concurrentFx
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  override def prefix: "mysql" = "mysql"

  override def connector: Connector[Future] =
    ldbc.future.Connector.fromDataSource(
      MySQLDataSource
        .build[Fx](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world2")
        .setSSL(MysqlSSL.Trusted)
    )

class MysqlZioTableQueryUpdateConnectionTest extends TableQueryUpdateConnectionTest[Task] with ZioDatabaseSuite:
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL
  import ldbc.zio.concurrentTask

  override def prefix: "mysql" = "mysql"

  override def connector: Connector[Task] =
    ldbc.zio.Connector.fromDataSource(
      MySQLDataSource
        .build[Task](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world2")
        .setSSL(MysqlSSL.Trusted)
    )

trait TableQueryUpdateConnectionTest[F[_]] extends DatabaseSuite[F]:

  def prefix:    "jdbc" | "ldbc" | "mysql"
  def connector: Connector[F]

  private final val country         = TableQuery[Country]
  private final val city            = TableQuery[City]
  private final val countryLanguage = TableQuery[CountryLanguage]

  private def code(index: Int): String =
    val tag = (prefix, effectLabel) match
      case ("jdbc", "io")      => "j"
      case ("ldbc", "io")      => "l"
      case ("mysql", "io")     => "m"
      case ("mysql", "fx")     => "f"
      case ("mysql", "future") => "u"
      case ("mysql", "zio")    => "z"
      case (p, e)              => sys.error(s"No test data tag is assigned to ($p, $e)")
    s"$tag$index"

  private def nishiName: String = s"${ prefix }_${ effectLabel }_Nishi"
  private def nishiId:   Int    = 900000 + math.abs(s"${ prefix }${ effectLabel }".hashCode % 90000)

  private def cleanup: F[Unit] =
    (for
      _ <- sql"DELETE FROM city WHERE CountryCode IN (${ code(1) }, ${ code(2) }, ${ code(3) }, ${ code(4) })".update
      _ <- sql"DELETE FROM city WHERE Name = ${ nishiName } AND CountryCode = 'JPN'".update
      _ <- sql"DELETE FROM city WHERE Name = 'Test4' AND CountryCode = ${ code(4) }".update
      _ <- sql"DELETE FROM city WHERE Name = 'Japan' AND CountryCode = 'JPN' AND District = 'Kanto'".update
      _ <-
        sql"DELETE FROM country WHERE Code IN (${ code(1) }, ${ code(2) }, ${ code(3) }, ${ code(4) }, ${ code(5) }, ${ code(6) }, ${ code(7) }, ${ code(8) })".update
    yield ()).commit(connector)

  override def munitFixtures = List(
    suiteFixture("cleanup", cleanup, cleanup)
  )

  test(
    "New data can be registered with the value of Tuple."
  ) {
    assertF(
      country
        .insert(
          (
            code(1),
            s"${ prefix }_${ effectLabel }_Test1",
            Country.Continent.Asia,
            "Northeast",
            BigDecimal.decimal(390757.00),
            None,
            1,
            None,
            None,
            None,
            "Test",
            "Test",
            None,
            None,
            code(1)
          )
        )
        .update
        .commit(connector),
      1
    )
  }

  test(
    "New data can be registered with the value of Tuple."
  ) {
    assertF(
      country
        .insert(
          (
            code(2),
            s"${ prefix }_${ effectLabel }_Test2",
            Country.Continent.Asia,
            "Northeast",
            BigDecimal.decimal(390757.00),
            None,
            1,
            None,
            None,
            None,
            "Test",
            "Test",
            None,
            None,
            code(2)
          ),
          (
            code(3),
            s"${ prefix }_${ effectLabel }_Test3",
            Country.Continent.Asia,
            "Northeast",
            BigDecimal.decimal(390757.00),
            None,
            1,
            None,
            None,
            None,
            "Test",
            "Test",
            None,
            None,
            code(3)
          )
        )
        .update
        .commit(connector),
      2
    )
  }

  test(
    "New data can be registered from the model."
  ) {
    val newCountry = Country(
      code(4),
      s"${ prefix }_${ effectLabel }_Test4",
      Country.Continent.Asia,
      "Northeast",
      BigDecimal.decimal(390757.00),
      None,
      1,
      None,
      None,
      None,
      "Test",
      "Test",
      None,
      None,
      code(4)
    )
    assertF(
      (country += newCountry).update.commit(connector),
      1
    )
  }

  test(
    "New data can be registered from the model."
  ) {
    val newCountry1 = Country(
      code(5),
      s"${ prefix }_${ effectLabel }_Test5",
      Country.Continent.Asia,
      "Northeast",
      BigDecimal.decimal(390757.00),
      None,
      1,
      None,
      None,
      None,
      "Test",
      "Test",
      None,
      None,
      code(5)
    )
    val newCountry2 = Country(
      code(6),
      s"${ prefix }_${ effectLabel }_Test6",
      Country.Continent.North_America,
      "Northeast",
      BigDecimal.decimal(390757.00),
      None,
      1,
      None,
      None,
      None,
      "Test",
      "Test",
      None,
      None,
      code(6)
    )
    assertF(
      (country ++= NonEmptyList.of(newCountry1, newCountry2)).update.commit(connector),
      2
    )
  }

  test(
    "Only specified items can be added to the data."
  ) {
    assertF(
      city
        .insertInto(v => v.name *: v.countryCode *: v.district *: v.population)
        .values(("Test", code(1), "T", 1))
        .update
        .commit(connector),
      1
    )
  }

  test(
    "Multiple additions of data can be made only for specified items."
  ) {
    assertF(
      city
        .insertInto(v => v.name *: v.countryCode *: v.district *: v.population)
        .values(
          ("Test2", code(2), "T", 1),
          ("Test3", code(3), "T3", 2)
        )
        .update
        .commit(connector),
      2
    )
  }

  test(
    "A stand-alone update succeeds."
  ) {
    assertF(
      city
        .update(_.district)("Tokyo-test")
        .where(_.name _equals "Tokyo")
        .update
        .commit(connector),
      1
    )
  }

  test(
    "A stand-alone update from the model will be successful."
  ) {
    assertF(
      (for
        cityOpt <-
          city.selectAll.where(_.countryCode _equals "JPN").and(_.name _equals "Tokyo").query.to[Option]
        result <- cityOpt match
                    case None            => DBIO.pure(0)
                    case Some(cityModel) =>
                      city
                        .update(cityModel.copy(district = "Tokyo-to"))
                        .where(v => (v.countryCode _equals "JPN") and (v.name _equals "Tokyo"))
                        .update
      yield result)
        .transaction(connector),
      1
    )
  }

  test(
    "Multiple columns are successfully updated."
  ) {
    assertF(
      city
        .update(c => c.name *: c.countryCode *: c.district *: c.population)(
          ("Jokohama [Yokohama]", "JPN", "Kanagawa", 2)
        )
        .where(_.name _equals "Jokohama [Yokohama]")
        .update
        .rollback(connector),
      1
    )
  }

  test(
    "The values of columns that do not satisfy the condition are not updated."
  ) {
    assertF(
      (for
        _ <- city
               .update(_.name)("update Odawara")
               .set(_.district, "not update Kanagawa", false)
               .where(_.id _equals 1637)
               .update
        updated <- city.select(v => v.name *: v.district).where(_.id _equals 1637).query.unsafe
      yield updated)
        .transaction(connector),
      ("update Odawara", "Kanagawa")
    )
  }

  test(
    "If the primary key is duplicated, the data is updated."
  ) {
    assertF(
      (for
        _ <-
          city
            .insert((1638, "update Kofu", "JPN", "Yamanashi", 199753))
            .onDuplicateKeyUpdate(_.name)
            .update
        updated <- city.select(v => v.name *: v.district).where(_.id _equals 1638).query.unsafe
      yield updated)
        .transaction(connector),
      ("update Kofu", "Yamanashi")
    )
  }

  test(
    "If there are duplicate primary keys, only the specified columns are updated."
  ) {
    assertF(
      (for
        _ <- (city += City(1639, "update Kushiro", "JPN", "not update Hokkaido", 197608))
               .onDuplicateKeyUpdate(_.name)
               .update
        updated <- city.select(v => v.name *: v.district).where(_.id _equals 1639).query.unsafe
      yield updated)
        .transaction(connector),
      ("update Kushiro", "Hokkaido")
    )
  }

  test(
    "Data is added if the primary key is not duplicated."
  ) {
    assertFBoolean(
      (for
        empty <- city.selectAll.where(_.name _equals nishiName).query.to[Option]
        _     <- city.insert((nishiId, nishiName, "JPN", "Hyogo", 0)).onDuplicateKeyUpdate(_.name).update
        data  <- city.selectAll.where(_.id _equals nishiId).query.to[Option]
      yield empty.isEmpty & data.nonEmpty)
        .transaction(connector)
    )
  }

  test("The value of AutoIncrement obtained during insert matches the specified value") {
    assertF(
      city
        .insertInto(v => v.name *: v.countryCode *: v.district *: v.population)
        .select(
          country
            .select(c => c.name *: c.code *: c.region *: c.population)
            .where(_.code _equals "JPN")
        )
        .update
        .commit(connector),
      1
    )
  }

  test(
    "The update succeeds in the combined processing of multiple queries."
  ) {
    assertF(
      (for
        codeOpt <- country
                     .select(_.code)
                     .where(_.name _equals "United States")
                     .and(_.continent _equals Country.Continent.North_America)
                     .query
                     .to[Option]
        result <- codeOpt match
                    case None       => DBIO.pure(0)
                    case Some(code) =>
                      city
                        .update(c => c.name *: c.district *: c.population)(("update New York", "TT", 2))
                        .where(v => v.name _equals "New York" and (v.countryCode _equals code))
                        .update
      yield result)
        .rollback(connector),
      1
    )
  }

  test(
    "Bulk renewal succeeds."
  ) {
    assertF(
      countryLanguage
        .update(_.isOfficial)(CountryLanguage.IsOfficial.T)
        .where(_.countryCode _equals "JPN")
        .update
        .commit(connector),
      6
    )
  }

  test(
    "Successful batch update with specified number."
  ) {
    assertF(
      countryLanguage
        .update(_.isOfficial)(CountryLanguage.IsOfficial.T)
        .where(_.countryCode _equals "JPN")
        .limit(3)
        .update
        .commit(connector),
      3
    )
  }

  test(
    "Deletion by itself is successful."
  ) {
    val delCountry1 = Country(
      code(7),
      s"${ prefix }_${ effectLabel }_Delete7",
      Country.Continent.Asia,
      "Northeast",
      BigDecimal.decimal(390757.00),
      None,
      1,
      None,
      None,
      None,
      "Test",
      "Test",
      None,
      None,
      code(7)
    )
    val delCountry2 = Country(
      code(8),
      s"${ prefix }_${ effectLabel }_Delete8",
      Country.Continent.North_America,
      "Northeast",
      BigDecimal.decimal(390757.00),
      None,
      1,
      None,
      None,
      None,
      "Test",
      "Test",
      None,
      None,
      code(8)
    )
    assertF(
      (for
        _       <- country.delete.where(v => v.code _equals code(7) or (v.code _equals code(8))).update
        _       <- (country ++= NonEmptyList.of(delCountry1, delCountry2)).update
        deleted <- country.delete.where(v => v.code _equals code(7) or (v.code _equals code(8))).update
      yield deleted).commit(connector),
      2
    )
  }

  test(
    "The number of deletions in multiple cases matches the number specified."
  ) {
    assertF(
      countryLanguage.delete
        .where(_.countryCode _equals "AFG")
        .update
        .rollback(connector),
      5
    )
  }

  test("A named tuple of columns inserts and updates the values matched by name.") {
    assertF(
      (for
        inserted <-
          city
            .insertInto(c =>
              (name = c.name, countryCode = c.countryCode, district = c.district, population = c.population)
            )
            .values((name = "Named", countryCode = "JPN", district = "N", population = 7))
            .update
        _ <- city
               .update(c => (district = c.district, population = c.population))((district = "Named-2", population = 8))
               .where(_.name _equals "Named")
               .update
        row <- city
                 .select(c => (district = c.district, population = c.population))
                 .where(_.name _equals "Named")
                 .query
                 .unsafe
      yield (inserted, row.district, row.population)).rollback(connector),
      (1, "Named-2", 8)
    )
  }

  test("A column is updated with an expression of its own value.") {
    assertF(
      (for
        before  <- city.select(_.population).where(_.id _equals 1).query.unsafe
        updated <- city
                     .update(c => (c.population := c.population + 10, c.district := "Kabol-2"))
                     .where(_.id _equals 1)
                     .update
        after <- city.select(c => (population = c.population, district = c.district)).where(_.id _equals 1).query.unsafe
      yield (updated, after.population - before, after.district)).rollback(connector),
      (1, 10, "Kabol-2")
    )
  }
