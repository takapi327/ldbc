/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.schema

import cats.data.NonEmptyList

case class Test(p1: Long, p2: String, p3: Option[String])
case class JoinTest(p1: Long, p2: String, p3: Option[String])
case class JoinTest2(p1: Long, p2: String, p3: Option[String])

class TestTable extends Table[Test]("test"):
  def p1: Column[Long]           = column[Long]("p1")
  def p2: Column[String]         = column[String]("p2")
  def p3: Column[Option[String]] = column[Option[String]]("p3")

  override def * : Column[Test] = (p1 *: p2 *: p3).to[Test]

class JoinTestTable extends Table[JoinTest]("join_test"):
  def p1: Column[Long]           = column[Long]("p1")
  def p2: Column[String]         = column[String]("p2")
  def p3: Column[Option[String]] = column[Option[String]]("p3")

  override def * : Column[JoinTest] = (p1 *: p2 *: p3).to[JoinTest]

class JoinTest2Table extends Table[JoinTest2]("join_test2"):
  def p1: Column[Long]           = column[Long]("p1")
  def p2: Column[String]         = column[String]("p2")
  def p3: Column[Option[String]] = column[Option[String]]("p3")

  override def * : Column[JoinTest2] = (p1 *: p2 *: p3).to[JoinTest2]

class TableQueryTest extends munit.FunSuite:

  private val query      = TableQuery[TestTable]
  private val joinQuery  = TableQuery[JoinTestTable]
  private val joinQuery2 = TableQuery[JoinTest2Table]

  test("The select query statement generated from Table is equal to the specified query statement.") {
    assertEquals(query.select(_.p1).statement, "SELECT test.`p1` FROM test")
    assertEquals(query.select(_.p1).where(_.p1 > 1).statement, "SELECT test.`p1` FROM test WHERE test.`p1` > ?")
    assertEquals(
      query
        .select(_.p1)
        .where(_.p1 >= 1)
        .and(_.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ? AND test.`p2` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .whereOpt(test => Some(1).map(v => test.p1 >= v))
        .and(_.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ? AND test.`p2` = ?"
    )
    val opt: Option[Int] = None
    assertEquals(
      query
        .select(_.p1)
        .whereOpt(test => opt.map(v => test.p1 orMore v))
        .and(_.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p2` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .whereOpt(Some(1))((test, value) => test.p1 orMore value)
        .and(_.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ? AND test.`p2` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .whereOpt[Int](None)((test, value) => test.p1 orMore value)
        .and(_.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p2` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(_.p1 >= 1)
        .and(_.p2 === "test", false)
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(_.p1 >= 1)
        .andOpt(Some("test"))((test, value) => test.p2 _equals value)
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ? AND test.`p2` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(_.p1 >= 1)
        .andOpt[String](None)((test, value) => test.p2 _equals value)
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` >= ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .whereOpt[Int](None)((test, value) => test.p1 orMore value)
        .andOpt[String](None)((test, value) => test.p2 _equals value)
        .statement,
      "SELECT test.`p1` FROM test"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(v => v.p1 > 1 || v.p2 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE (test.`p1` > ? OR test.`p2` = ?)"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(v => v.p1 > 1 && v.p2 === "test")
        .or(_.p3 === "test")
        .statement,
      "SELECT test.`p1` FROM test WHERE (test.`p1` > ? AND test.`p2` = ?) OR test.`p3` = ?"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(v => v.p1 > 1 && v.p2 === "test")
        .or(_.p3 === "test", false)
        .statement,
      "SELECT test.`p1` FROM test WHERE (test.`p1` > ? AND test.`p2` = ?)"
    )
    assertEquals(query.select(_.p1).groupBy(_.p1).statement, "SELECT test.`p1` FROM test GROUP BY `p1`")
    assertEquals(
      query
        .select(_.p1)
        .groupBy(_.p1)
        .having(_.p1 < 1)
        .statement,
      "SELECT test.`p1` FROM test GROUP BY `p1` HAVING test.`p1` < ?"
    )
    assertEquals(query.select(_.p1).orderBy(_.p1.desc).statement, "SELECT test.`p1` FROM test ORDER BY test.`p1` DESC")
    assertEquals(query.select(_.p1).limit(10).statement, "SELECT test.`p1` FROM test LIMIT ?")
    assertEquals(query.select(_.p1).limit(10).offset(0).statement, "SELECT test.`p1` FROM test LIMIT ? OFFSET ?")
    assertEquals(
      query
        .select(_.p1)
        .where(_.p1 === query.select(_.p1).where(_.p1 > 1))
        .statement,
      "SELECT test.`p1` FROM test WHERE test.`p1` = (SELECT test.`p1` FROM test WHERE test.`p1` > ?)"
    )
    assertEquals(
      query
        .select(_.p1)
        .where(v => (v.p1 >= query.select(_.p1).where(_.p1 > 1)) || (v.p2 === query.select(_.p2)))
        .statement,
      "SELECT test.`p1` FROM test WHERE (test.`p1` >= (SELECT test.`p1` FROM test WHERE test.`p1` > ?) OR test.`p2` = (SELECT test.`p2` FROM test))"
    )
    assertEquals(
      query
        .join(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .select((test, joinTest) => test.p2 *: joinTest.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2` FROM test JOIN join_test ON test.`p1` = join_test.`p1`"
    )
    assertEquals(
      query
        .leftJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .select((test, joinTest) => test.p2 *: joinTest.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1`"
    )
    assertEquals(
      query
        .rightJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .select((test, joinTest) => test.p2 *: joinTest.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2` FROM test RIGHT JOIN join_test ON test.`p1` = join_test.`p1`"
    )
    assertEquals(
      query
        .join(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .join(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test JOIN join_test ON test.`p1` = join_test.`p1` JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .join(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .leftJoin(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test JOIN join_test ON test.`p1` = join_test.`p1` LEFT JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .join(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .rightJoin(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test JOIN join_test ON test.`p1` = join_test.`p1` RIGHT JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .leftJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .join(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1` JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .rightJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .join(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test RIGHT JOIN join_test ON test.`p1` = join_test.`p1` JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .rightJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .leftJoin(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test RIGHT JOIN join_test ON test.`p1` = join_test.`p1` LEFT JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .leftJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .leftJoin(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1` LEFT JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(
      query
        .leftJoin(joinQuery)
        .on((test, joinTest) => test.p1 === joinTest.p1)
        .rightJoin(joinQuery2)
        .on((_, joinTest, joinTest2) => joinTest.p1 === joinTest2.p1)
        .select((test, joinTest, joinTest2) => test.p2 *: joinTest.p2 *: joinTest2.p2)
        .statement,
      "SELECT test.`p2`, join_test.`p2`, join_test2.`p2` FROM test LEFT JOIN join_test ON test.`p1` = join_test.`p1` RIGHT JOIN join_test2 ON join_test.`p1` = join_test2.`p1`"
    )
    assertEquals(query.selectAll.statement, "SELECT test.`p1`, test.`p2`, test.`p3` FROM test")
  }

  test("Tuple insert encodes values through the entity mapping.") {
    assertEquals(query.insert((1L, "p2", Some("p3"))).params.size, 3)
    assertEquals(query.insert((1L, "p2", Some("p3")), (2L, "p2", None)).params.size, 6)
  }

  test("The insert query statement generated from Table is equal to the specified query statement.") {
    assertEquals(
      query.insert((1L, "p2", Some("p3"))).statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?)"
    )
    assertEquals(
      query
        .insert((1L, "p2", Some("p3")), (2L, "p2", None))
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?)"
    )
    assertEquals(
      query
        .insertInto(v => v.p1 *: v.p2 *: v.p3)
        .values((1L, "p2", Some("p3")))
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?)"
    )
    assertEquals(
      query
        .insertInto(v => v.p1 *: v.p2 *: v.p3)
        .values(
          (1L, "p2", Some("p3")),
          (2L, "p2", None)
        )
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?)"
    )
    assertEquals(
      (query += Test(1L, "p2", Some("p3"))).statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?)"
    )
    assertEquals(
      (query
        .++=(
          NonEmptyList.of(
            Test(1L, "p2", Some("p3")),
            Test(2L, "p2", None)
          )
        ))
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?)"
    )
    assertEquals(
      query
        .insert((1L, "p2", Some("p3")))
        .onDuplicateKeyUpdate(t => t.p1 *: t.p2 *: t.p3)
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`, `p2` = incoming.`p2`, `p3` = incoming.`p3`"
    )
    assertEquals(
      query
        .insert((1L, "p2", Some("p3")), (2L, "p2", None))
        .onDuplicateKeyUpdate(t => t.p1 *: t.p2 *: t.p3)
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`, `p2` = incoming.`p2`, `p3` = incoming.`p3`"
    )
    assertEquals(
      query
        .insert((1L, "p2", Some("p3")))
        .onDuplicateKeyUpdate(_.p1)
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`"
    )
    assertEquals(
      (query += Test(1L, "p2", Some("p3")))
        .onDuplicateKeyUpdate(_.p1)
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`"
    )
    assertEquals(
      (query += Test(1L, "p2", Some("p3")))
        .onDuplicateKeyUpdate(v => v.p1 *: v.p2 *: v.p3)
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`, `p2` = incoming.`p2`, `p3` = incoming.`p3`"
    )
    assertEquals(
      (query ++= NonEmptyList.of(
        Test(1L, "p2", Some("p3")),
        Test(2L, "p2", None)
      )).onDuplicateKeyUpdate(_.p1).statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`"
    )
    assertEquals(
      (query ++= NonEmptyList.of(
        Test(1L, "p2", Some("p3")),
        Test(2L, "p2", None)
      )).onDuplicateKeyUpdate(v => v.p1 *: v.p2 *: v.p3).statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) VALUES (?,?,?),(?,?,?) AS incoming ON DUPLICATE KEY UPDATE `p1` = incoming.`p1`, `p2` = incoming.`p2`, `p3` = incoming.`p3`"
    )
    assertEquals(
      query
        .insertInto(v => v.p1 *: v.p2 *: v.p3)
        .select(joinQuery.select(v => v.p1 *: v.p2 *: v.p3))
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) SELECT join_test.`p1`, join_test.`p2`, join_test.`p3` FROM join_test"
    )
    assertEquals(
      query
        .insertInto(v => v.p1 *: v.p2 *: v.p3)
        .select(joinQuery.select(v => v.p1 *: v.p2 *: v.p3).where(_.p1 > 1))
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) SELECT join_test.`p1`, join_test.`p2`, join_test.`p3` FROM join_test WHERE join_test.`p1` > ?"
    )
    assertEquals(
      query
        .insertInto(v => v.p1 *: v.p2 *: v.p3)
        .select(
          query
            .join(joinQuery)
            .on((t, j) => t.p1 === j.p1)
            .select((t, j) => t.p1 *: t.p2 *: j.p3)
            .where((_, j) => j.p1 > 1)
        )
        .statement,
      "INSERT INTO test (`p1`, `p2`, `p3`) SELECT test.`p1`, test.`p2`, join_test.`p3` FROM test JOIN join_test ON test.`p1` = join_test.`p1` WHERE join_test.`p1` > ?"
    )
  }

  test("The update query statement generated from Table is equal to the specified query statement.") {
    assertEquals(
      query
        .update(q => q.p1 *: q.p2 *: q.p3)(
          (1L, "p2", Some("p3"))
        )
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ?"
    )
    assertEquals(
      query
        .update(q => q.p1 *: q.p2)(
          (1L, "p2")
        )
        .where(_.p1 === 1L)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ? WHERE test.`p1` = ?"
    )
    assertEquals(
      query
        .update(Test(1L, "p2", Some("p3")))
        .where(_.p1 === 1L)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ? WHERE test.`p1` = ?"
    )
    assertEquals(
      query
        .update(Test(1L, "p2", Some("p3")))
        .whereOpt(test => Some(1L).map(v => test.p1 _equals v))
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ? WHERE test.`p1` = ?"
    )
    assertEquals(
      query
        .update(Test(1L, "p2", Some("p3")))
        .whereOpt(Some(1L))((test, value) => test.p1 === value)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ? WHERE test.`p1` = ?"
    )
    assertEquals(
      query
        .update(Test(1L, "p2", Some("p3")))
        .whereOpt[Long](None)((test, value) => test.p1 === value)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ?"
    )
    assertEquals(
      query
        .update(q => q.p1 *: q.p2 *: q.p3)(
          (1L, "p2", Some("p3"))
        )
        .where(_.p1 === 1L)
        .limit(1)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ? WHERE test.`p1` = ? LIMIT ?"
    )
    assertEquals(
      query
        .update(Test(1L, "p2", Some("p3")))
        .where(_.p1 === 1L)
        .limit(1)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ?, `p3` = ? WHERE test.`p1` = ? LIMIT ?"
    )
    assertEquals(
      query
        .update(_.p1)(1L)
        .set(_.p2, "p2", false)
        .where(_.p1 === 1L)
        .limit(1)
        .statement,
      "UPDATE test SET `p1` = ? WHERE test.`p1` = ? LIMIT ?"
    )
    assertEquals(
      query
        .update(_.p1)(1L)
        .set(_.p2, "p2", true)
        .where(_.p1 === 1L)
        .limit(1)
        .statement,
      "UPDATE test SET `p1` = ?, `p2` = ? WHERE test.`p1` = ? LIMIT ?"
    )
    assertEquals(
      query
        .update(q => q.p1 *: q.p3)(
          (1L, Some("p3"))
        )
        .set(_.p2, "p2", false)
        .where(_.p1 === 1L)
        .limit(1)
        .statement,
      "UPDATE test SET `p1` = ?, `p3` = ? WHERE test.`p1` = ? LIMIT ?"
    )
  }

  test("The delete query statement generated from Table is equal to the specified query statement.") {
    assertEquals(query.delete.statement, "DELETE FROM test")
    assertEquals(query.delete.where(_.p1 === 1L).statement, "DELETE FROM test WHERE test.`p1` = ?")
    assertEquals(
      query.delete
        .whereOpt(test => Some(1L).map(v => test.p1 _equals v))
        .statement,
      "DELETE FROM test WHERE test.`p1` = ?"
    )
    assertEquals(
      query.delete
        .whereOpt(Some(1L))((test, value) => test.p1 === value)
        .statement,
      "DELETE FROM test WHERE test.`p1` = ?"
    )
    assertEquals(query.delete.whereOpt[Long](None)((test, value) => test.p1 === value).statement, "DELETE FROM test")
    assertEquals(query.delete.limit(1).statement, "DELETE FROM test LIMIT ?")
    assertEquals(query.delete.where(_.p1 === 1L).limit(1).statement, "DELETE FROM test WHERE test.`p1` = ? LIMIT ?")
  }
