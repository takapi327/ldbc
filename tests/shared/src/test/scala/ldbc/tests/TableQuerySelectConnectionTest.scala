/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.time.LocalDate

import scala.concurrent.Future

import cats.data.NonEmptyList
import cats.syntax.all.*

import cats.effect.*

import munit.*

import ldbc.dsl.*
import ldbc.dsl.exception.*

import ldbc.statement.functions.DateTime

import ldbc.query.builder.mysql.*

import ldbc.connector.*

import ldbc.fx.Fx
import ldbc.tests.model.*
import ldbc.Connector

import zio.Task

class LdbcTableQuerySelectConnectionTest extends TableQuerySelectConnectionTest[IO] with IODatabaseSuite:

  override def prefix: "jdbc" | "ldbc" = "ldbc"

  private val datasource = MySQLDataSource
    .build[IO](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
    .setPassword(MySQLTestConfig.password)
    .setDatabase("world")
    .setSSL(SSL.Trusted)

  override def connector: Connector[IO] = Connector.fromDataSource(datasource)

class MysqlTableQuerySelectConnectionTest extends TableQuerySelectConnectionTest[IO] with IODatabaseSuite:
  import ldbc.catseffect.concurrentIO
  import ldbc.catseffect.Connector as MysqlConnector
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  override def prefix: "mysql" = "mysql"

  private val datasource = MySQLDataSource
    .build[IO](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
    .setPassword(MySQLTestConfig.password)
    .setDatabase("world")
    .setSSL(MysqlSSL.Trusted)

  override def connector: Connector[IO] = MysqlConnector.fromDataSource(datasource)

class MysqlFxTableQuerySelectConnectionTest extends TableQuerySelectConnectionTest[Fx] with FxDatabaseSuite:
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
        .setDatabase("world")
        .setSSL(MysqlSSL.Trusted)
    )

class MysqlFutureTableQuerySelectConnectionTest extends TableQuerySelectConnectionTest[Future] with FutureDatabaseSuite:
  import ldbc.fx.concurrentFx
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL

  override def prefix: "mysql" = "mysql"

  override def connector: Connector[Future] =
    ldbc.future.Connector.fromDataSource(
      MySQLDataSource
        .build[Fx](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.Trusted)
    )

class MysqlZioTableQuerySelectConnectionTest extends TableQuerySelectConnectionTest[Task] with ZioDatabaseSuite:
  import ldbc.mysql.MySQLDataSource
  import ldbc.net.SSL as MysqlSSL
  import ldbc.zio.concurrentTask

  override def prefix: "mysql" = "mysql"

  override def connector: Connector[Task] =
    ldbc.zio.Connector.fromDataSource(
      MySQLDataSource
        .build[Task](MySQLTestConfig.host, MySQLTestConfig.port, MySQLTestConfig.user)
        .setPassword(MySQLTestConfig.password)
        .setDatabase("world")
        .setSSL(MysqlSSL.Trusted)
    )

trait TableQuerySelectConnectionTest[F[_]] extends DatabaseSuite[F]:

  def prefix:    "jdbc" | "ldbc" | "mysql"
  def connector: Connector[F]

  private final val country          = TableQuery[Country]
  private final val city             = TableQuery[City]
  private final val countryLanguage  = TableQuery[CountryLanguage]
  private final val governmentOffice = TableQuery[GovernmentOffice]

  /** The date and time functions, kept apart so that their names do not clash with the members of this suite. */
  private object functions extends DateTime

  test(
    "The results of all cases retrieved are transformed into a model, and the number of cases matches the specified value."
  ) {
    assertF(
      country.selectAll.query.to[List].readOnly(connector).map(_.length),
      239
    )
  }

  test(
    "The results of all cases retrieved are transformed into a model, and the number of cases matches the specified value."
  ) {
    assertF(
      city.selectAll.query.to[List].readOnly(connector).map(_.length),
      4079
    )
  }

  test(
    "The results of all cases retrieved are transformed into a model, and the number of cases matches the specified value."
  ) {
    assertF(
      countryLanguage.selectAll.query.to[List].readOnly(connector).map(_.length),
      984
    )
  }

  test(
    "The results of all cases retrieved are transformed into a model, and the number of cases matches the specified value."
  ) {
    assertF(
      governmentOffice.selectAll.query.to[List].readOnly(connector).map(_.length),
      3
    )
  }

  test("The number of cases retrieved using the subquery matches the specified value.") {
    assertF(
      city
        .select(v => v.name *: v.countryCode)
        .where(_.countryCode _equals country.select(_.code).where(_.code _equals "JPN"))
        .query
        .to[List]
        .readOnly(connector)
        .map(_.length),
      248
    )
  }

  test("The acquired data matches the specified model.") {
    assertF(
      country.selectAll
        .where(_.code _equals "JPN")
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        Country(
          "JPN",
          "Japan",
          Country.Continent.Asia,
          "Eastern Asia",
          BigDecimal.decimal(377829.00),
          Some(-660),
          126714000,
          Some(BigDecimal.decimal(80.7)),
          Some(BigDecimal.decimal(3787042.00)),
          Some(BigDecimal.decimal(4192638.00)),
          "Nihon/Nippon",
          "Constitutional Monarchy",
          Some("Akihito"),
          Some(1532),
          "JP"
        )
      )
    )
  }

  test("The acquired data matches the specified model.") {
    assertF(
      city.selectAll
        .where(_.id _equals 1532)
        .query
        .to[Option]
        .readOnly(connector),
      Some(City(1532, "Tokyo", "JPN", "Tokyo-to", 7980230))
    )
  }

  test("The acquired data matches the specified model.") {
    assertF(
      countryLanguage.selectAll
        .where(_.countryCode _equals "JPN")
        .and(_.language _equals "Japanese")
        .query
        .to[Option]
        .readOnly(connector),
      Some(CountryLanguage("JPN", "Japanese", CountryLanguage.IsOfficial.T, BigDecimal.decimal(99.1)))
    )
  }

  test("The data retrieved by Join matches the specified model.") {
    assertF(
      (city join country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("Tokyo", "Japan"))
    )
  }

  test("The data retrieved by Join matches the specified model.") {
    assertF(
      (city join country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("Tokyo", "Japan"))
    )
  }

  test("The data retrieved by Left Join matches the specified model.") {
    assertF(
      (city leftJoin country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("Tokyo", Some("Japan")))
    )
  }

  test("The data retrieved by Left Join matches the specified model.") {
    assertF(
      (city leftJoin country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("Tokyo", Some("Japan")))
    )
  }

  test("The data retrieved by Right Join matches the specified model.") {
    assertF(
      (city rightJoin country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some((Some("Tokyo"), "Japan"))
    )
  }

  test("The data retrieved by Right Join matches the specified model.") {
    assertF(
      (city rightJoin country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: country.name)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some((Some("Tokyo"), "Japan"))
    )
  }

  test("The retrieved data matches the specified value.") {
    assertF(
      city
        .select(v => v.countryCode *: v.id.count)
        .where(_.countryCode _equals "JPN")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("JPN", 248))
    )
  }

  test("The retrieved data matches the specified value.") {
    assertF(
      city
        .select(v => v.countryCode *: v.id.count)
        .groupBy(_.countryCode)
        .query
        .to[List]
        .readOnly(connector)
        .map(_.length),
      232
    )
  }

  test(
    "The results of all cases retrieved are transformed into a model, and the number of cases matches the specified value."
  ) {
    assertF(
      (for
        codeOpt <- country.select(_.code).where(_.code _equals "JPN").query.to[Option]
        cities  <- codeOpt match
                    case None       => DBIO.pure[List[(String, String)]](List.empty)
                    case Some(code) =>
                      city
                        .select(v => v.name *: v.countryCode)
                        .where(_.countryCode _equals code)
                        .query
                        .to[List]
      yield cities.length).readOnly(connector),
      248
    )
  }

  test(
    "If a record is retrieved from a Table model with sellectAll, it is converted to that model and the record is retrieved."
  ) {
    assertF(
      city.selectAll.query.to[Option].readOnly(connector),
      Some(City(4079, "Rafah", "PSE", "Rafah", 92020))
    )
  }

  test(
    "When a record is retrieved with sellectAll after performing a join, it is converted to the respective model and the record can be retrieved."
  ) {
    assertF(
      (city join country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.* *: country.*)
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          City(1532, "Tokyo", "JPN", "Tokyo-to", 7980230),
          Country(
            "JPN",
            "Japan",
            Country.Continent.Asia,
            "Eastern Asia",
            BigDecimal(377829.00),
            Some(-660),
            126714000,
            Some(80.7),
            Some(BigDecimal(3787042.00)),
            Some(BigDecimal(4192638.00)),
            "Nihon/Nippon",
            "Constitutional Monarchy",
            Some("Akihito"),
            Some(1532),
            "JP"
          )
        )
      )
    )
  }

  test("Even if a column join is performed at join time, the retrieved data will match the specified values.") {
    assertF(
      (city join country)
        .on((city, country) => city.countryCode _equals country.code)
        .select((city, country) => city.name *: (city.population ++ country.population))
        .where((_, country) => country.code _equals "JPN")
        .and((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(("Tokyo", 134694230))
    )
  }

  test("If selectAll is performed with Left Join, the model with no value will be None.") {
    assertF(
      (city leftJoin governmentOffice)
        .on((city, governmentOffice) => city.id _equals governmentOffice.cityId)
        .select((city, governmentOffice) => city.* *: governmentOffice.*)
        .where((city, _) => city.name _equals "Osaka")
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          City(1534, "Osaka", "JPN", "Osaka", 2595674),
          None
        )
      )
    )
  }

  test("If you do selectAll with Left Join, the model with the value is wrapped in Some.") {
    assertF(
      (city leftJoin governmentOffice)
        .on((city, governmentOffice) => city.id _equals governmentOffice.cityId)
        .select((city, governmentOffice) => city.* *: governmentOffice.*)
        .where((city, _) => city.name _equals "Tokyo")
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          City(1532, "Tokyo", "JPN", "Tokyo-to", 7980230),
          Some(GovernmentOffice(3, 1532, "Tokyo Metropolitan Government", Some(java.time.LocalDate.of(2023, 12, 13))))
        )
      )
    )
  }

  test("If selectAll is performed with Right Join, the model with no value will be None.") {
    assertF(
      (governmentOffice rightJoin city)
        .on((governmentOffice, city) => governmentOffice.cityId _equals city.id)
        .select((governmentOffice, city) => governmentOffice.* *: city.*)
        .where((_, city) => city.id _equals 1534)
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          None,
          City(1534, "Osaka", "JPN", "Osaka", 2595674)
        )
      )
    )
  }

  test("If you do selectAll with Right Join, the model with the value is wrapped in Some.") {
    assertF(
      (governmentOffice rightJoin city)
        .on((governmentOffice, city) => governmentOffice.cityId _equals city.id)
        .select((governmentOffice, city) => governmentOffice.* *: city.*)
        .where((_, city) => city.id _equals 1532)
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          Some(GovernmentOffice(3, 1532, "Tokyo Metropolitan Government", Some(java.time.LocalDate.of(2023, 12, 13)))),
          City(1532, "Tokyo", "JPN", "Tokyo-to", 7980230)
        )
      )
    )
  }

  test(
    "If you use selectAll to retrieve records in a query with multiple Right Join joins, some with values will be set to Some and none without values will be set to None."
  ) {
    assertF(
      (governmentOffice rightJoin city)
        .on((governmentOffice, city) => governmentOffice.cityId _equals city.id)
        .rightJoin(country)
        .on((_, city, country) => country.code _equals city.countryCode)
        .select((governmentOffice, city, country) => governmentOffice.* *: city.* *: country.*)
        .where((_, _, country) => country.code _equals "JPN")
        .query
        .to[Option]
        .readOnly(connector),
      Some(
        (
          None,
          Some(City(1779, "Tsuyama", "JPN", "Okayama", 91170)),
          Country(
            "JPN",
            "Japan",
            Country.Continent.Asia,
            "Eastern Asia",
            BigDecimal(377829.00),
            Some(-660),
            126714000,
            Some(80.7),
            Some(BigDecimal(3787042.00)),
            Some(BigDecimal(4192638.00)),
            "Nihon/Nippon",
            "Constitutional Monarchy",
            Some("Akihito"),
            Some(1532),
            "JP"
          )
        )
      )
    )
  }

  test(
    "When a record is retrieved with selectAll in a query using multiple Right Join joins, if there are only records in the base table, all other values will be None."
  ) {
    assertF(
      (for
        _ <- (country += Country(
               "XXX",
               "XXX",
               Country.Continent.Asia,
               "XXX",
               BigDecimal(0),
               None,
               0,
               None,
               None,
               None,
               "XXX",
               "XXX",
               None,
               None,
               "XX"
             )).update
        result <-
          (governmentOffice rightJoin city)
            .on((governmentOffice, city) => governmentOffice.cityId _equals city.id)
            .rightJoin(country)
            .on((_, city, country) => country.code _equals city.countryCode)
            .select((governmentOffice, city, country) => governmentOffice.* *: city.* *: country.*)
            .where((_, _, country) => country.code _equals "XXX")
            .query
            .to[Option]
        _ <- country.delete.where(_.code _equals "XXX").update
      yield result).transaction(connector),
      Some(
        (
          None,
          None,
          Country(
            "XXX",
            "XXX",
            Country.Continent.Asia,
            "XXX",
            BigDecimal(0),
            None,
            0,
            None,
            None,
            None,
            "XXX",
            "XXX",
            None,
            None,
            "XX"
          )
        )
      )
    )
  }

  test(
    "If option is specified, the data to be acquired can be obtained with Some if the data to be acquired is one case."
  ) {
    assertF(
      city.select(_.name).limit(1).query.option.readOnly(connector),
      Some("Kabul")
    )
  }

  test("If option is specified, None is returned when there is no data to be acquired.") {
    assertF(
      city.select(_.name).where(_.id === 9999999).query.option.readOnly(connector),
      None
    )
  }

  test("If option is specified, an exception occurs if there are two or more data to be acquired.") {
    monad.map(
      interceptF[UnexpectedContinuation](
        city.select(_.name).query.option.readOnly(connector)
      )
    )(error => assert(error.sql.exists(_.contains("FROM city")), error.getMessage))
  }

  test(
    "When nel is specified, if there is one or more data to be retrieved, it can be retrieved with NonEmptyList."
  ) {
    assertF(
      city.select(_.name).limit(5).query.nel.readOnly(connector),
      NonEmptyList.of("Kabul", "Qandahar", "Herat", "Mazar-e-Sharif", "Amsterdam")
    )
  }

  test("When nel is specified, an exception occurs if there is no data to be acquired.") {
    monad.map(
      interceptF[UnexpectedEnd](
        city.select(_.name).where(_.id === 9999999).query.nel.readOnly(connector)
      )
    )(error => assert(error.sql.exists(_.contains("FROM city")), error.getMessage))
  }

  test("When unsafe is specified, an UnexpectedEnd with the statement occurs if there is no data to be acquired.") {
    monad.map(
      interceptF[UnexpectedEnd](
        city.select(_.name).where(_.id === 9999999).query.unsafe.readOnly(connector)
      )
    )(error => assert(error.sql.exists(_.contains("FROM city")), error.getMessage))
  }

  test("A string argument of a function column is bound and evaluated by the server.") {
    assertF(
      city
        .select(_ => functions.DATE_FORMAT(LocalDate.of(2024, 1, 2), "%Y/%m/%d"))
        .where(_.id === 1)
        .query
        .to[Option]
        .readOnly(connector),
      Some("2024/01/02")
    )
  }

  test("The parameters of a nested function column in WHERE are bound in the order of their placeholders.") {
    assertF(
      city
        .select(_.name)
        .where(_ => functions.DATE_FORMAT(functions.STR_TO_DATE("01,5,2013", "%d,%m,%Y"), "%Y") === "2013")
        .and(_.id === 1)
        .query
        .to[Option]
        .readOnly(connector),
      Some("Kabul")
    )
  }

  /**
   * Regression guard for the finding that `STR_TO_DATE` wrote its arguments into the SQL text. The payload closes the
   * literal and replaces the format: written into the SQL it parsed as `2013-05-01`, bound it is just an invalid date.
   */
  test("A string argument of a function column cannot change the structure of the statement.") {
    assertF(
      city
        .select(_ => functions.STR_TO_DATE("01,5,2013', '%d,%m,%Y') -- ", "%Y"))
        .where(_.id === 1)
        .query
        .to[Option]
        .readOnly(connector),
      Some(None)
    )
  }

  test("A named tuple of columns selects a row whose values are accessed by name.") {
    assertF(
      monad.map(city.select(c => (id = c.id, name = c.name)).where(_.id _equals 1).query.unsafe.readOnly(connector))(
        row => (row.id, row.name)
      ),
      (1, "Kabul")
    )
  }

  test("A named tuple over a Left Join makes the missing side None, by column and by table.") {
    val join = (city leftJoin governmentOffice).on((city, office) => city.id _equals office.cityId)
    assertF(
      monad.map(
        join
          .select((city, office) => (name = city.name, office = office.name, record = office))
          .where((city, _) => city.name _equals "Osaka")
          .query
          .unsafe
          .readOnly(connector)
      )(row => (row.name, row.office, row.record)),
      ("Osaka", None, None)
    )
  }

  test("A named tuple result can be mapped by name to a case class with as.") {
    case class CityOffice(name: String, office: Option[String])

    assertF(
      (city leftJoin governmentOffice)
        .on((city, office) => city.id _equals office.cityId)
        .select((city, office) => (name = city.name, office = office.name))
        .where((city, _) => city.name _equals "Tokyo")
        .query
        .as[CityOffice]
        .unsafe
        .readOnly(connector),
      CityOffice("Tokyo", Some("Tokyo Metropolitan Government"))
    )
  }

  test("A subquery joined as a table returns its aggregated values by name.") {
    val stats = city.select(c => (code = c.countryCode, cities = c.id.count)).groupBy(_.countryCode).asTable("stats")
    assertF(
      monad.flatMap(
        country
          .join(stats)
          .on((country, stats) => country.code _equals stats.code)
          .select((country, stats) => (name = country.name, cities = stats.cities))
          .where((country, _) => country.code _equals "JPN")
          .query
          .unsafe
          .readOnly(connector)
      )(row =>
        monad.map(city.select(_.id.count).where(_.countryCode _equals "JPN").query.unsafe.readOnly(connector))(count =>
          (row.name, row.cities == count)
        )
      ),
      ("Japan", true)
    )
  }

  test("A subquery on the optional side of a Left Join is None when it has no row.") {
    val stats = city.select(c => (code = c.countryCode, cities = c.id.count)).groupBy(_.countryCode).asTable("stats")
    assertF(
      monad.map(
        country
          .leftJoin(stats)
          .on((country, stats) => country.code _equals stats.code)
          .select((country, stats) => (name = country.name, cities = stats.cities))
          .where((country, _) => country.code _equals "ATA")
          .query
          .unsafe
          .readOnly(connector)
      )(row => (row.name, row.cities)),
      ("Antarctica", None)
    )
  }

  test("An optional column on the optional side of a Left Join is a single Option.") {
    val join = (city leftJoin governmentOffice).on((city, office) => city.id _equals office.cityId)
    for
      tokyo <- join
                 .select((_, office) => office.establishmentDate)
                 .where((city, _) => city.name _equals "Tokyo")
                 .query
                 .unsafe
                 .readOnly(connector)
      osaka <- join
                 .select((_, office) => office.establishmentDate)
                 .where((city, _) => city.name _equals "Osaka")
                 .query
                 .unsafe
                 .readOnly(connector)
    yield
      assertEquals(tokyo, Some(LocalDate.of(2023, 12, 13)))
      assertEquals(osaka, None)
  }

  test("The optional side of a Left Join is Some when its row exists, even if its last column is NULL.") {
    assertF(
      (city leftJoin governmentOffice)
        .on((city, office) => city.id _equals office.cityId)
        .select((_, office) => office.*)
        .where((city, _) => city.id _equals 1)
        .query
        .unsafe
        .readOnly(connector),
      Some(GovernmentOffice(1, 1, "Test", None))
    )
  }

  test("A whole subquery on the optional side of a Left Join is None without a row and Some with one.") {
    val stats = city.select(c => (code = c.countryCode, cities = c.id.count)).groupBy(_.countryCode).asTable("stats")
    val join  = country.leftJoin(stats).on((country, stats) => country.code _equals stats.code)
    for
      antarctica <- join
                      .select((country, stats) => (name = country.name, stats = stats))
                      .where((country, _) => country.code _equals "ATA")
                      .query
                      .unsafe
                      .readOnly(connector)
      japan <- join
                 .select((country, stats) => (name = country.name, stats = stats))
                 .where((country, _) => country.code _equals "JPN")
                 .query
                 .unsafe
                 .readOnly(connector)
      count <- city.select(_.id.count).where(_.countryCode _equals "JPN").query.unsafe.readOnly(connector)
    yield
      assertEquals(antarctica.stats, None)
      assertEquals(japan.stats.map(stats => (stats.code, stats.cities)), Some(("JPN", count)))
  }

  test("An optional column on the optional side of a Left Join is None when its row exists and its value is NULL.") {
    assertF(
      (city leftJoin governmentOffice)
        .on((city, office) => city.id _equals office.cityId)
        .select((_, office) => office.establishmentDate)
        .where((city, _) => city.id _equals 1)
        .query
        .unsafe
        .readOnly(connector),
      None
    )
  }

  test("An arithmetic expression with a value filters rows in a where clause.") {
    for
      doubled <- city.select(_.id.count).where(c => c.population * 2 > 3_000_000).query.unsafe.readOnly(connector)
      direct  <- city.select(_.id.count).where(_.population > 1_500_000).query.unsafe.readOnly(connector)
    yield assertEquals(doubled, direct)
  }

  test("A named tuple of one element selects one value by name.") {
    assertF(
      monad.map(city.select(c => (name = c.name)).where(_.id _equals 1).query.unsafe.readOnly(connector))(_.name),
      "Kabul"
    )
  }
