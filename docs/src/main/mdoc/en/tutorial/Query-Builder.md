{%
  laika.title = Query Builder
  laika.metadata.language = en
%}

# Query Builder

We've learned how to add custom types to ldbc in the [Custom Data Type](/en/tutorial/Custom-Data-Type.md) section. In this page, we'll explain how to build queries in a type-safe way without writing SQL directly.

The Query Builder is a feature that allows you to construct database queries in a more type-safe manner than SQL string interpolation. This helps detect more errors at compile time and prevents mistakes related to query structure.

In this chapter, we'll explain methods for building type-safe queries.

## Prerequisites

You need to set up the following dependency in your project:

```scala mdoc:invisible
import cats.effect.IO
import ldbc.mysql.MySQLDataSource
import ldbc.catseffect.{ *, given }

val datasource = MySQLDataSource.build[IO]("127.0.0.1", 13306, "ldbc").setPassword("password").setDatabase("world")
import java.time.LocalDateTime
import cats.data.NonEmptyList
```

```scala
//> using dep "@ORGANIZATION@::ldbc-query-builder:@VERSION@"
```

## Basic Usage

In ldbc, we use case classes to represent tables and build queries. Let's start with a simple table definition:

```scala mdoc:silent:nest
import ldbc.dsl.codec.Codec
import ldbc.query.builder.mysql.*

// Table definition
case class User(id: Int, name: String, email: String) derives Table
object User:
  given Codec[User] = Codec.derived[User]
```

The `Table` trait is automatically derived using the `derives` keyword. This allows the class properties to be treated as database columns.

`ldbc.query.builder.mysql` builds queries for MySQL 8.0.19 or later. For MariaDB, or for MySQL before 8.0.19, import `ldbc.query.builder.mariadb.*` instead. The queries of a table are built for the database of the entry point that created it, including joins and subqueries.

To execute queries against the defined table, use `TableQuery`:

```scala mdoc:silent:nest
// Build query against the table
val query = TableQuery[User]
  .select(user => user.id *: user.name *: user.email)
  .where(_.email === "alice@example.com")
```

In the code above:
- `TableQuery[User]` - Creates a query for the `User` table
- `select(...)` - Specifies which columns to retrieve
- `*:` - An operator for combining multiple columns
- `where(...)` - Specifies the query condition

## Customizing Table Definitions

### Changing Column Names

If a property name differs from the database column name, you can specify it using the `@Column` annotation:

```scala mdoc:silent:nest
case class User(
  id: Int,
  @Column("full_name") name: String, // name property maps to full_name column
  email: String
) derives Table
object User:
  given Codec[User] = Codec.derived[User]
```

### Changing Table Names

By default, the class name is used as the table name, but you can explicitly specify a table name using `Table.derived`:

```scala mdoc:silent:nest
case class User(id: Int, name: String, email: String)
object User:
  given Codec[User] = Codec.derived[User]
  given Table[User] = Table.derived("users") // Specify "users" as the table name
```

## Basic Query Operations

### SELECT

#### Basic SELECT

To retrieve specific columns only:

```scala mdoc:silent:nest
val select = TableQuery[User].select(_.id)
// SELECT id FROM user
```

To retrieve multiple columns, use the `*:` operator:

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => user.id *: user.name)
// SELECT id, name FROM user
```

To give each column a name, return a named tuple. The names become the column aliases and the names of the result:

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => (id = user.id, name = user.name))
// SELECT id AS `id`, name AS `name` FROM user
// Select[?, (id: Int, name: String)]
```

A named tuple result can be mapped to a case class with `as`. The names and types of the fields must match those of the named tuple, so selecting two columns of the same type in the wrong order does not compile:

```scala mdoc:silent:nest
case class UserName(id: Int, name: String)

val query = TableQuery[User].select(user => (id = user.id, name = user.name)).query.as[UserName]
// Query[UserName]
```

A plain tuple works too, and returns a plain tuple:

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => (user.id, user.name))
// SELECT id, name FROM user
// Select[?, (Int, String)]
```

To retrieve all columns:

```scala mdoc:silent:nest
val select = TableQuery[User].selectAll
// SELECT id, name, email FROM user
```

#### Aggregate Functions

How to use aggregate functions (e.g., count):

```scala mdoc:silent:nest
val select = TableQuery[User].select(_.id.count)
// SELECT COUNT(id) FROM user
```

### WHERE Conditions

To add conditions to a query, use the `where` method:

```scala mdoc:silent:nest
val where = TableQuery[User].selectAll.where(_.email === "alice@example.com")
// SELECT id, name, email FROM user WHERE email = ?
```

List of comparison operators available in the `where` method:

| Operator                                 | SQL Statement                           | Description                                      |
|----------------------------------------|---------------------------------------|--------------------------------------------------|
| `===`                                  | `column = ?`                          | Equal to                                        |
| `>=`                                   | `column >= ?`                         | Greater than or equal to                        |
| `>`                                    | `column > ?`                          | Greater than                                    |
| `<=`                                   | `column <= ?`                         | Less than or equal to                           |
| `<`                                    | `column < ?`                          | Less than                                       |
| `<>`                                   | `column <> ?`                         | Not equal to                                    |
| `!==`                                  | `column != ?`                         | Not equal to (alternative syntax)               |
| `IS ("TRUE"/"FALSE"/"UNKNOWN"/"NULL")` | `column IS {TRUE/FALSE/UNKNOWN/NULL}` | Check if equals specified value                 |
| `<=>`                                  | `column <=> ?`                        | NULL-safe equal operator (can compare with NULL) |
| `IN (value, value, ...)`               | `column IN (?, ?, ...)`               | Check if matches any of the specified values    |
| `BETWEEN (start, end)`                 | `column BETWEEN ? AND ?`              | Check if within specified range                 |
| `LIKE (value)`                         | `column LIKE ?`                       | Pattern matching                                |
| `LIKE_ESCAPE (like, escape)`           | `column LIKE ? ESCAPE ?`              | Pattern matching with escape character          |
| `REGEXP (value)`                       | `column REGEXP ?`                     | Regular expression                              |
| `<<` (value)                           | `column << ?`                         | Bit left shift                                  |
| `>>` (value)                           | `column >> ?`                         | Bit right shift                                 |
| `DIV (cond, result)`                   | `column DIV ? = ?`                    | Integer division                                |
| `MOD (cond, result)`                   | `column MOD ? = ?`                    | Modulo                                          |
| `^ (value)`                            | `column ^ ?`                          | Bit XOR                                         |
| `~ (value)`                            | `~column = ?`                         | Bit NOT                                         |

Example of combining conditions:

```scala mdoc:silent:nest
val complexWhere = TableQuery[User]
  .selectAll
  .where(user => user.email === "alice@example.com" && user.id > 5)
// SELECT id, name, email FROM user WHERE email = ? AND id > ?
```

### GROUP BY and HAVING

To group data, use the `groupBy` method:

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id.count *: user.name)
  .groupBy(_.name)
// SELECT COUNT(id), name FROM user GROUP BY name
```

You can use `having` to set conditions on grouped data:

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id.count *: user.name)
  .groupBy(_.name)
  .having(_.id.count > 1)
// SELECT COUNT(id), name FROM user GROUP BY name HAVING COUNT(id) > ?
```

### ORDER BY

To specify result order, use the `orderBy` method:

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.asc)
// SELECT id, name FROM user ORDER BY id ASC
```

To specify ascending or descending order:

```scala mdoc:silent:nest
// Ascending order
val selectAsc = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.asc)
// SELECT id, name FROM user ORDER BY id ASC

// Descending order
val selectDesc = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.desc)
// SELECT id, name FROM user ORDER BY id DESC

// Sorting by multiple columns
val selectMultiple = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(user => user.name.asc *: user.id.desc)
// SELECT id, name FROM user ORDER BY name ASC, id DESC
```

### LIMIT and OFFSET

Use the `limit` method to limit the number of rows and the `offset` method to specify the number of rows to skip:

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id *: user.name)
  .limit(10)    // Get a maximum of 10 rows
  .offset(5)    // Skip the first 5 rows
// SELECT id, name FROM user LIMIT ? OFFSET ?
```

## Table Joins

There are several ways to join multiple tables. First, let's show example table definitions:

```scala mdoc:silent:nest
// Table definitions
case class User(id: Int, name: String, email: String) derives Table
object User:
  given Codec[User] = Codec.derived[User]
case class Product(id: Int, name: String, price: BigDecimal) derives Table
object Product:
  given Codec[Product] = Codec.derived[Product]
case class Order(
  id:        Int,
  userId:    Int,
  productId: Int,
  orderDate: LocalDateTime,
  quantity:  Int
) derives Table
object Order:
  given Codec[Order] = Codec.derived[Order]

// Generate TableQuery
val userTable    = TableQuery[User]
val productTable = TableQuery[Product]
val orderTable   = TableQuery[Order]
```

### Inner Join

Retrieves only the matching rows from both tables:

```scala mdoc:silent:nest
val join = userTable
  .join(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => user.name *: order.quantity)
// SELECT user.`name`, order.`quantity` FROM user JOIN order ON user.id = order.user_id
```

### Left Join

Retrieves all rows from the left table and matching rows from the right table. If no match, the right columns will be NULL:

```scala mdoc:silent:nest
val leftJoin = userTable
  .leftJoin(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => user.name *: order.quantity)
// SELECT user.`name`, order.`quantity` FROM user LEFT JOIN order ON user.id = order.user_id

// The return type is (String, Option[Int])
// since data from the order table might be NULL
```

With a named tuple, the columns of the right table are optional in the same way, and a whole table becomes an optional model:

```scala mdoc:silent:nest
val leftJoin = userTable
  .leftJoin(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => (name = user.name, quantity = order.quantity, order = order))
// The return type is (name: String, quantity: Option[Int], order: Option[Order])
```

### Right Join

Retrieves all rows from the right table and matching rows from the left table. If no match, the left columns will be NULL:

```scala mdoc:silent:nest
val rightJoin = orderTable
  .rightJoin(userTable)
  .on((order, user) => order.userId === user.id)
  .select((order, user) => order.quantity *: user.name)
// SELECT order.`quantity`, user.`name` FROM order RIGHT JOIN user ON order.user_id = user.id

// The return type is (Option[Int], String)
// since data from the order table might be NULL
```

### Joining Multiple Tables

It's possible to join three or more tables:

```scala mdoc:silent:nest
val multiJoin = productTable
  .join(orderTable).on((product, order) => product.id === order.productId)
  .rightJoin(userTable).on((_, order, user) => order.userId === user.id)
  .select((product, order, user) => product.name *: order.quantity *: user.name)
// SELECT 
//   product.`name`, 
//   order.`quantity`,
//   user.`name`
// FROM product
// JOIN order ON product.id = order.product_id
// RIGHT JOIN user ON order.user_id = user.id

// The return type is (Option[String], Option[Int], String)
// because rightJoin is used, data from product and order tables might be NULL
```

### Joining a Subquery

A query that selects a named tuple can be used as a table with `asTable`. Its columns are the names of the named tuple, so the subquery is joined, filtered and selected like any other table:

```scala mdoc:silent:nest
val orderCounts = orderTable
  .select(order => (userId = order.userId, orders = order.id.count))
  .groupBy(_.userId)
  .asTable("order_counts")

val usersWithOrders = userTable
  .join(orderCounts)
  .on((user, counts) => user.id === counts.userId)
  .select((user, counts) => (name = user.name, orders = counts.orders))
// SELECT user.`name` AS `name`, order_counts.`orders` AS `orders` FROM user
//   JOIN (SELECT order.`user_id` AS `userId`, COUNT(order.`id`) AS `orders` FROM order GROUP BY `user_id`) AS order_counts
//   ON user.`id` = order_counts.`userId`
// The return type is (name: String, orders: Int)
```

Each element of the named tuple must be a single column. On the optional side of a left join, the columns of the subquery are optional.

## INSERT Statement

There are several methods to insert new records:

### Using the `insert` Method

Directly specify a tuple of values:

```scala mdoc:silent:nest
val insert = TableQuery[User].insert((1, "Alice", "alice@example.com"))
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?)

// Insert multiple records at once
val multiInsert = TableQuery[User].insert(
  (1, "Alice", "alice@example.com"),
  (2, "Bob", "bob@example.com")
)
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?), (?, ?, ?)
```

The elements of the tuple correspond to the column order defined by the table's `*` projection. Even when the field order of the model differs from the column order, values are bound according to the `*` projection.

> **Note**: in 0.7.x and earlier the tuple elements were bound in the field order of the model, so values could be inserted into the wrong columns when that order differed from the `*` projection. This was fixed in 0.8.0. If you have such a table, verify it with your tests after upgrading.

### Using the `insertInto` Method

Useful when you want to insert values only into specific columns (e.g., when using AUTO INCREMENT):

```scala mdoc:silent:nest
val insert = TableQuery[User]
  .insertInto(user => user.name *: user.email)
  .values(("Alice", "alice@example.com"))
// INSERT INTO user (`name`, `email`) VALUES(?, ?)

// Insert multiple records at once
val multiInsert = TableQuery[User]
  .insertInto(user => user.name *: user.email)
  .values(
    ("Alice", "alice@example.com"),
    ("Bob", "bob@example.com")
  )
// INSERT INTO user (`name`, `email`) VALUES(?, ?), (?, ?)
```

With a named tuple of columns, the values are given as a named tuple and matched to the columns by name. Values whose names are in a different order do not compile, so two columns of the same type cannot be swapped by mistake:

```scala mdoc:silent:nest
val insert = TableQuery[User]
  .insertInto(user => (name = user.name, email = user.email))
  .values((name = "Alice", email = "alice@example.com"))
// INSERT INTO user (`name`, `email`) VALUES(?, ?)
```

### Using Model Objects (with `+=` and `++=` Operators)

```scala mdoc:silent:nest
// Insert one record
val insert = TableQuery[User] += User(1, "Alice", "alice@example.com")
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?)

// Insert multiple records
val multiInsert = TableQuery[User] ++= NonEmptyList.of(
  User(1, "Alice", "alice@example.com"),
  User(2, "Bob", "bob@example.com")
)
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?), (?, ?, ?)
```

### INSERT Using SELECT Results

You can also insert results from a SELECT query into another table:

```scala mdoc:silent:nest
val insertSelect = TableQuery[User]
  .insertInto(user => user.id *: user.name *: user.email)
  .select(
    TableQuery[User]
      .select(user => user.id *: user.name *: user.email)
      .where(_.id > 10)
  )
// INSERT INTO user (`id`, `name`, `email`) 
// SELECT id, name, email FROM user WHERE id > ?
```

### ON DUPLICATE KEY UPDATE

Using the ON DUPLICATE KEY UPDATE clause to update existing rows when a unique or primary key is duplicated. Passing columns updates them with the values of the row that was going to be inserted:

```scala mdoc:silent:nest
val upsert = TableQuery[User]
  .insert((9, "Alice", "alice@example.com"))
  .onDuplicateKeyUpdate(v => v.name *: v.email)
// MySQL:   INSERT INTO user (`id`, `name`, `email`) VALUES (?,?,?)
//          AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`, `email` = incoming.`email`
// MariaDB: INSERT INTO user (`id`, `name`, `email`) VALUES (?,?,?)
//          ON DUPLICATE KEY UPDATE `name` = VALUES(`name`), `email` = VALUES(`email`)
```

To write the assignments yourself, pass a function of the table and `incoming`. The columns of the table are those of the existing row, and `incoming(column)` is the column of the row that was going to be inserted. The assignments can also use values:

```scala mdoc:silent:nest
val upsertWithAssignments = TableQuery[User]
  .insert((9, "Alice", "alice@example.com"))
  .onDuplicateKeyUpdate((user, incoming) => (user.email := incoming(user.email), user.name := "UpdatedName"))
// MySQL:   ... AS incoming ON DUPLICATE KEY UPDATE `email` = incoming.`email`, `name` = ?
// MariaDB: ... ON DUPLICATE KEY UPDATE `email` = VALUES(`email`), `name` = ?
```

The row that was going to be inserted is written for the database of the entry point: MySQL 8.0.19 and later use a row alias (`AS incoming`), and MariaDB uses `VALUES(column)`. `INSERT ... SELECT` uses `VALUES(column)` for MySQL too, because it cannot have a row alias.

### INSERT IGNORE and REPLACE

`ignore` inserts with `INSERT IGNORE`, which skips the rows that would duplicate a unique or primary key instead of failing. `replace` and `replaceInto` take the values as `insert` and `insertInto` do, and replace the existing rows that the new rows would duplicate:

```scala mdoc:silent:nest
val insertIgnore = TableQuery[User].insert((9, "Alice", "alice@example.com")).ignore
// INSERT IGNORE INTO user (`id`, `name`, `email`) VALUES (?,?,?)

val replace = TableQuery[User].replace((9, "Alice", "alice@example.com"))
// REPLACE INTO user (`id`, `name`, `email`) VALUES (?,?,?)

val replaceInto = TableQuery[User]
  .replaceInto(user => (user.id, user.name))
  .values((9, "Alice"))
// REPLACE INTO user (`id`, `name`) VALUES (?,?)
```

## UPDATE Statement

To update existing records:

### Updating a Single Column

```scala mdoc:silent:nest
val update = TableQuery[User].update(_.name)("UpdatedName")
// UPDATE user SET name = ?
```

### Updating Multiple Columns

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(u => u.name *: u.email)(("UpdatedName", "updated-email@example.com"))
// UPDATE user SET name = ?, email = ?
```

The columns and values can also be given as named tuples, matched by name:

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(u => (name = u.name, email = u.email))((name = "UpdatedName", email = "updated-email@example.com"))
// UPDATE user SET name = ?, email = ?
```

### Updating with Expressions

To set a column to an expression, such as one of its own value, assign it with `:=`. A value is assigned in the same way, and several assignments are given as a tuple:

```scala mdoc:silent:nest
case class Product(id: Long, name: String, stock: Int) derives Table
object Product:
  given Codec[Product] = Codec.derived[Product]

val update = TableQuery[Product]
  .update(product => (product.stock := product.stock - 1, product.name := "Sold out soon"))
  .where(_.id === 1L)
// UPDATE product SET stock = stock - ?, name = ? WHERE product.id = ?
```

`+`, `-`, `*` and `/` combine a column with a value, which is bound as a parameter. They can also be used in `select` and `where`. An assignment can be added to an update with `set`:

```scala mdoc:silent:nest
val update = TableQuery[Product]
  .update(_.name)("Restocked")
  .set(product => product.stock := product.stock + 10)
// UPDATE product SET name = ?, stock = stock + ?
```

### Conditional Updates (Skip Updating Specific Columns Based on Conditions)

```scala mdoc:silent:nest
val shouldUpdate = true // or false
val update = TableQuery[User]
  .update(_.name)("UpdatedName")
  .set(_.email, "updated-email@example.com", shouldUpdate)
// If shouldUpdate is true: UPDATE user SET name = ?, email = ?
// If shouldUpdate is false: UPDATE user SET name = ?
```

### Update Using Model Objects

```scala mdoc:silent:nest
val update = TableQuery[User].update(User(1, "UpdatedName", "updated-email@example.com"))
// UPDATE user SET id = ?, name = ?, email = ?
```

### UPDATE with WHERE Conditions

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
// UPDATE user SET name = ? WHERE id = ?

// Adding AND condition
val updateWithMultipleConditions = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
  .and(_.email === "alice@example.com")
// UPDATE user SET name = ? WHERE id = ? AND email = ?

// Adding OR condition
val updateWithOrCondition = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
  .or(_.id === 2)
// UPDATE user SET name = ? WHERE id = ? OR id = ?
```

## DELETE Statement

To delete records:

### Basic DELETE

```scala mdoc:silent:nest
val delete = TableQuery[User].delete
// DELETE FROM user
```

### DELETE with WHERE Conditions

```scala mdoc:silent:nest
val delete = TableQuery[User]
  .delete
  .where(_.id === 1)
// DELETE FROM user WHERE id = ?

// Adding AND/OR conditions
val deleteWithMultipleConditions = TableQuery[User]
  .delete
  .where(_.id === 1)
  .and(_.email === "alice@example.com")
// DELETE FROM user WHERE id = ? AND email = ?
```

### DELETE with LIMIT

To delete only a specific number of records:

```scala mdoc:silent:nest
val delete = TableQuery[User]
  .delete
  .where(_.id > 10)
  .limit(5)
// DELETE FROM user WHERE id > ? LIMIT ?
```

## JSON Functions

A column of a type whose codec is a `Codec.Json` (see [Custom Data Types](/en/tutorial/Custom-Data-Type.md)), and an `Option` of it, has JSON functions. They are the functions that both MySQL and MariaDB have, and every path is sent as a parameter. A column of another type has no JSON functions, so calling one is a compile error.

```scala 3
case class Settings(theme: String, size: Int)
given Codec.Json[Settings] = Codec.json[Settings](...)

case class Profile(id: Long, settings: Settings) derives Table
val profile = TableQuery[Profile]

// The scalar value at a path, with the quotes of a string removed
profile.select(_.settings.extract[String]("$.theme"))
// SELECT JSON_UNQUOTE(JSON_EXTRACT(profile.`settings`, ?)) FROM profile

// The JSON document at a path, read with the codec of the type
profile.select(_.settings.extractJson[String]("$.tags"))
// SELECT JSON_EXTRACT(profile.`settings`, ?) FROM profile

// Conditions
profile.select(_.id).where(_.settings.extract[Int]("$.size") > 10)
profile.select(_.id).where(_.settings.contains("\"kotlin\"", "$.tags"))   // JSON_CONTAINS(profile.`settings`, ?, ?)
profile.select(_.id).where(_.settings.containsPath("$.tags"))             // JSON_CONTAINS_PATH(profile.`settings`, 'one', ?)
profile.select(_.settings.length("$.tags"))                               // JSON_LENGTH(profile.`settings`, ?)
profile.select(_.id).where(_.settings.overlaps("""["a", "b"]""", "$.tags")) // JSON_OVERLAPS(JSON_EXTRACT(profile.`settings`, ?), ?)
profile.select(_.id).where(_.settings.memberOf("$.tags", "kotlin"))       // JSON_CONTAINS(profile.`settings`, JSON_ARRAY(?), ?)

// Updating a part of the document
profile.update(p => p.settings := p.settings.set("$.theme", "dark").remove("$.tags"))
// UPDATE profile SET `settings` = JSON_REMOVE(JSON_SET(`settings`, ?, ?), ?)

// Putting a JSON document, written with its Codec.Json, at a path
profile.update(p => p.settings := p.settings.setJson("$.backup", Settings("light", 12)))
// UPDATE profile SET `settings` = JSON_SET(`settings`, ?, JSON_EXTRACT(?, '$'))
```

- `extract` is `NULL` when the path is missing, so read a path that may be missing as an `Option`, such as `extract[Option[String]]`.
- `set` adds the value when the path is missing, and `replace` only changes an existing value. Both take a scalar value: `String`, `Int`, `Long`, `Double`, `BigDecimal` or `Boolean`.
- `setJson` and `replaceJson` take a value of a type with a `Codec.Json`, and store it as a JSON document, not as a string, through `JSON_EXTRACT(?, '$')`, which MySQL and MariaDB both accept.
- `contains` and `overlaps` take the candidate as a JSON text, so a string is written with its quotes, as `"\"kotlin\""`.
- `memberOf` checks whether a scalar value is an element of an array, as `MEMBER OF` of MySQL. MariaDB has no `MEMBER OF`, so it is written as `JSON_CONTAINS(column, JSON_ARRAY(?), path)`, which means the same on both. The value is given without quotes, and its type counts: `memberOf("$.ids", 2)` matches the number 2 but not the string `"2"`.
- A `String` column that holds JSON gets the same functions with `asJson`: `profile.select(_.raw.asJson.extract[String]("$.a"))`.

## Advanced Query Examples

### Subqueries

Example using a subquery:

```scala mdoc:silent:nest
val subQuery = TableQuery[Order]
  .select(order => order.userId)
  .where(_.quantity > 10)

val mainQuery = TableQuery[User]
  .select(user => user.name)
  .where(_.id IN subQuery)
// SELECT name FROM user WHERE id IN (SELECT user_id FROM order WHERE quantity > ?)
```

### Complex Joins and Conditions

```scala mdoc:silent:nest
val complexQuery = userTable
  .join(orderTable).on((user, order) => user.id === order.userId)
  .join(productTable).on((_, order, product) => order.productId === product.id)
  .select((user, order, product) => user.name *: product.name *: order.quantity)
  .where { case ((user, order, product)) => 
    (user.name LIKE "A%") && (product.price > BigDecimal(100)) 
  }
  .orderBy { case ((_, _, product)) => product.price.desc }
  .limit(10)
// SELECT 
//   user.`name`, 
//   product.`name`, 
//   order.`quantity` 
// FROM user 
// JOIN order ON user.id = order.user_id 
// JOIN product ON order.product_id = product.id 
// WHERE user.name LIKE ? AND product.price > ? 
// ORDER BY product.price DESC 
// LIMIT ?
```

### Queries with Conditional Branching

When you want to change the query based on runtime conditions:

```scala mdoc:silent:nest
val nameOption: Option[String] = Some("Alice") // or None
val minIdOption: Option[Int] = Some(5) // or None

val query = TableQuery[User]
  .selectAll
  .whereOpt(user => nameOption.map(name => user.name === name))
  .andOpt(user => minIdOption.map(minId => user.id >= minId))
// If both nameOption and minIdOption are Some:
// SELECT id, name, email FROM user WHERE name = ? AND id >= ?
// If nameOption is None and minIdOption is Some:
// SELECT id, name, email FROM user WHERE id >= ?
// If both are None:
// SELECT id, name, email FROM user
```

## Executing Queries

Execute the constructed queries as follows:

```scala mdoc:silent:nest
import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

// Create Connector
val connector = Connector.fromDataSource(datasource)

(for
  // Execute a SELECT query
  users <- TableQuery[User].selectAll.where(_.id > 5).query.to[List]  // Get results as a List
  // Get a single result
  user <- TableQuery[User].selectAll.where(_.id === 1).query.to[Option]
  // Execute an update query
  _ <- TableQuery[User].update(_.name)("NewName").where(_.id === 1).update
yield ???).transaction(connector)
```

## Next Steps

Now you know how to build type-safe queries using the Query Builder. This approach allows you to detect more errors at compile time than writing SQL directly, enabling you to write safer code.

Next, proceed to [Schema](/en/tutorial/Schema.md) to learn how to define database schemas using Scala code.
