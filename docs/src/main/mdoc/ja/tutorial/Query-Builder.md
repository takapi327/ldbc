{%
  laika.title = クエリビルダー
  laika.metadata.language = ja
%}

# クエリビルダー

[カスタムデータ型](/ja/tutorial/Custom-Data-Type.md)でldbcに独自の型を追加する方法を学びました。このページでは、SQLを直接書かずに型安全にクエリを構築する方法を説明します。

クエリビルダーは、SQLの文字列補間よりもさらに型安全な方法でデータベースクエリを構築するための機能です。これにより、コンパイル時により多くのエラーを検出でき、クエリの構造に関するミスを防ぐことができます。

この章では、型安全にクエリを構築するための方法について説明します。

## 準備

プロジェクトに以下の依存関係を設定する必要があります。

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

## 基本的な使い方

ldbcでは、ケースクラスを使用してテーブルを表現し、クエリを構築します。まず、シンプルなテーブルの定義から始めましょう。

```scala mdoc:silent:nest
import ldbc.dsl.codec.Codec
import ldbc.query.builder.mysql.*

// テーブル定義
case class User(id: Int, name: String, email: String) derives Table
object User:
  given Codec[User] = Codec.derived[User]
```

`Table`トレイトは`derives`キーワードを使って自動的に導出します。これによって、クラスのプロパティがデータベースのカラムとして扱われます。

`ldbc.query.builder.mysql`は、MySQL 8.0.19以降向けのクエリを組み立てます。MariaDBや、8.0.19より前のMySQLを使う場合は、代わりに`ldbc.query.builder.mariadb.*`をimportしてください。テーブルのクエリは、JOINやサブクエリも含めて、そのテーブルを作った入口のデータベース向けに組み立てられます。

定義したテーブルに対してクエリを実行するには、`TableQuery`を使用します：

```scala mdoc:silent:nest
// テーブルに対するクエリを構築
val query = TableQuery[User]
  .select(user => user.id *: user.name *: user.email)
  .where(_.email === "alice@example.com")
```

上記のコードでは：
- `TableQuery[User]` - `User`テーブルに対するクエリを作成
- `select(...)` - 取得したいカラムを指定
- `*:` - 複数のカラムを結合するための演算子
- `where(...)` - クエリの条件を指定

## テーブル定義のカスタマイズ

### カラム名の変更

プロパティ名がデータベースのカラム名と異なる場合は、`@Column`アノテーションを使用して指定できます：

```scala mdoc:silent:nest
case class User(
  id: Int,
  @Column("full_name") name: String, // nameプロパティはfull_nameカラムにマッピング
  email: String
) derives Table
object User:
  given Codec[User] = Codec.derived[User]
```

### テーブル名の変更

デフォルトでは、クラス名がテーブル名として使われますが、`Table.derived`を使用して明示的にテーブル名を指定することもできます：

```scala mdoc:silent:nest
case class User(id: Int, name: String, email: String)
object User:
  given Codec[User] = Codec.derived[User]
  given Table[User] = Table.derived("users") // テーブル名を"users"に指定
```

## 基本的なクエリ操作

### SELECT

#### 基本的なSELECT

特定のカラムのみを取得したい場合：

```scala mdoc:silent:nest
val select = TableQuery[User].select(_.id)
// SELECT id FROM user
```

複数のカラムを取得したい場合は `*:` 演算子を使って指定します：

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => user.id *: user.name)
// SELECT id, name FROM user
```

カラムに名前を付けたい場合は、名前付きタプル（named tuple）を返します。名前は、カラムの別名と結果の項目名になります。

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => (id = user.id, name = user.name))
// SELECT id AS `id`, name AS `name` FROM user
// Select[?, (id: Int, name: String)]
```

名前付きタプルの結果は、`as` でケースクラスに変換できます。フィールドの名前と型が名前付きタプルと一致している必要があるので、同じ型の2つのカラムを逆の順番で選んだ場合は、コンパイルエラーになります。

```scala mdoc:silent:nest
case class UserName(id: Int, name: String)

val query = TableQuery[User].select(user => (id = user.id, name = user.name)).query.as[UserName]
// Query[UserName]
```

普通のタプルも使え、その場合は普通のタプルを返します。

```scala mdoc:silent:nest
val select = TableQuery[User].select(user => (user.id, user.name))
// SELECT id, name FROM user
// Select[?, (Int, String)]
```

全てのカラムを取得したい場合：

```scala mdoc:silent:nest
val select = TableQuery[User].selectAll
// SELECT id, name, email FROM user
```

#### 集計関数

集計関数（例：count）を使用する方法：

```scala mdoc:silent:nest
val select = TableQuery[User].select(_.id.count)
// SELECT COUNT(id) FROM user
```

### WHERE条件

クエリに条件を追加するには`where`メソッドを使用します：

```scala mdoc:silent:nest
val where = TableQuery[User].selectAll.where(_.email === "alice@example.com")
// SELECT id, name, email FROM user WHERE email = ?
```

`where`メソッドで使用できる比較演算子の一覧：

| 演算子                                    | SQLステートメント                            | 説明                       |
|----------------------------------------|---------------------------------------|--------------------------|
| `===`                                  | `column = ?`                          | 等しい                      |
| `>=`                                   | `column >= ?`                         | 以上                       |
| `>`                                    | `column > ?`                          | より大きい                    |
| `<=`                                   | `column <= ?`                         | 以下                       |
| `<`                                    | `column < ?`                          | より小さい                    |
| `<>`                                   | `column <> ?`                         | 等しくない                    |
| `!==`                                  | `column != ?`                         | 等しくない（別の書き方）             |
| `IS ("TRUE"/"FALSE"/"UNKNOWN"/"NULL")` | `column IS {TRUE/FALSE/UNKNOWN/NULL}` | 指定した値かどうか                |
| `<=>`                                  | `column <=> ?`                        | NULL安全等価演算子（NULLとの比較が可能） |
| `IN (value, value, ...)`               | `column IN (?, ?, ...)`               | 指定した値のいずれかに一致するか         |
| `BETWEEN (start, end)`                 | `column BETWEEN ? AND ?`              | 指定した範囲内にあるか              |
| `LIKE (value)`                         | `column LIKE ?`                       | パターンマッチング                |
| `LIKE_ESCAPE (like, escape)`           | `column LIKE ? ESCAPE ?`              | エスケープ文字を指定したパターンマッチング    |
| `REGEXP (value)`                       | `column REGEXP ?`                     | 正規表現                     |
| `<<` (value)                           | `column << ?`                         | ビット左シフト                  |
| `>>` (value)                           | `column >> ?`                         | ビット右シフト                  |
| `DIV (cond, result)`                   | `column DIV ? = ?`                    | 整数除算                     |
| `MOD (cond, result)`                   | `column MOD ? = ?`                    | 剰余                       |
| `^ (value)`                            | `column ^ ?`                          | ビットXOR                   |
| `~ (value)`                            | `~column = ?`                         | ビットNOT                   |

条件を組み合わせる例：

```scala mdoc:silent:nest
val complexWhere = TableQuery[User]
  .selectAll
  .where(user => user.email === "alice@example.com" && user.id > 5)
// SELECT id, name, email FROM user WHERE email = ? AND id > ?
```

### GROUP BY と HAVING

データをグループ化するには`groupBy`メソッドを使用します：

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id.count *: user.name)
  .groupBy(_.name)
// SELECT COUNT(id), name FROM user GROUP BY name
```

`having`を使用してグループ化されたデータに条件を設定できます：

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id.count *: user.name)
  .groupBy(_.name)
  .having(_.id.count > 1)
// SELECT COUNT(id), name FROM user GROUP BY name HAVING COUNT(id) > ?
```

### ORDER BY

結果の並び順を指定するには`orderBy`メソッドを使用します：

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.asc)
// SELECT id, name FROM user ORDER BY id ASC
```

昇順・降順を指定する場合：

```scala mdoc:silent:nest
// 昇順の場合
val selectAsc = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.asc)
// SELECT id, name FROM user ORDER BY id ASC

// 降順の場合
val selectDesc = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(_.id.desc)
// SELECT id, name FROM user ORDER BY id DESC

// 複数カラムで並べ替え
val selectMultiple = TableQuery[User]
  .select(user => user.id *: user.name)
  .orderBy(user => user.name.asc *: user.id.desc)
// SELECT id, name FROM user ORDER BY name ASC, id DESC
```

### LIMIT と OFFSET

結果の行数を制限するには`limit`メソッドを、スキップする行数を指定するには`offset`メソッドを使用します：

```scala mdoc:silent:nest
val select = TableQuery[User]
  .select(user => user.id *: user.name)
  .limit(10)    // 最大10行を取得
  .offset(5)    // 最初の5行をスキップ
// SELECT id, name FROM user LIMIT ? OFFSET ?
```

## テーブル結合（JOIN）

複数のテーブルを結合するには、以下のような方法があります。まず、テーブル定義の例を示します：

```scala mdoc:silent:nest
// テーブル定義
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

// TableQueryの生成
val userTable    = TableQuery[User]
val productTable = TableQuery[Product]
val orderTable   = TableQuery[Order]
```

### 内部結合（INNER JOIN）

二つのテーブルの一致する行のみを取得します：

```scala mdoc:silent:nest
val join = userTable
  .join(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => user.name *: order.quantity)
// SELECT user.`name`, order.`quantity` FROM user JOIN order ON user.id = order.user_id
```

### 左外部結合（LEFT JOIN）

左側のテーブルのすべての行と、右側のテーブルの一致する行を取得します。一致する行がない場合、右側のカラムはNULLになります：

```scala mdoc:silent:nest
val leftJoin = userTable
  .leftJoin(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => user.name *: order.quantity)
// SELECT user.`name`, order.`quantity` FROM user LEFT JOIN order ON user.id = order.user_id

// 返り値の型は (String, Option[Int]) になる
// orderテーブルからのデータがNULLになる可能性があるため
```

名前付きタプルでも、右側のテーブルのカラムは同じように `Option` になり、テーブル全体は `Option` のモデルになります。

```scala mdoc:silent:nest
val leftJoin = userTable
  .leftJoin(orderTable)
  .on((user, order) => user.id === order.userId)
  .select((user, order) => (name = user.name, quantity = order.quantity, order = order))
// 返り値の型は (name: String, quantity: Option[Int], order: Option[Order]) になる
```

### 右外部結合（RIGHT JOIN）

右側のテーブルのすべての行と、左側のテーブルの一致する行を取得します。一致する行がない場合、左側のカラムはNULLになります：

```scala mdoc:silent:nest
val rightJoin = orderTable
  .rightJoin(userTable)
  .on((order, user) => order.userId === user.id)
  .select((order, user) => order.quantity *: user.name)
// SELECT order.`quantity`, user.`name` FROM order RIGHT JOIN user ON order.user_id = user.id

// 返り値の型は (Option[Int], String) になる
// orderテーブルからのデータがNULLになる可能性があるため
```

### 複数テーブルの結合

3つ以上のテーブルを結合することも可能です：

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

// 返り値の型は (Option[String], Option[Int], String) になる
// rightJoinを使用しているため、product, orderテーブルからのデータがNULLになる可能性がある
```

### サブクエリの結合

名前付きタプルを選ぶクエリは、`asTable` でテーブルとして使えます。カラムは名前付きタプルの名前になるので、サブクエリも、ほかのテーブルと同じように結合・絞り込み・選択できます。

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
// 返り値の型は (name: String, orders: Int) になる
```

名前付きタプルの各要素は、1 つのカラムである必要があります。左外部結合の右側では、サブクエリのカラムは `Option` になります。

## INSERT文

新しいレコードを挿入するには、いくつかの方法があります：

### `insert`メソッドを使用

値のタプルを直接指定します：

```scala mdoc:silent:nest
val insert = TableQuery[User].insert((1, "Alice", "alice@example.com"))
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?)

// 複数のレコードを一度に挿入
val multiInsert = TableQuery[User].insert(
  (1, "Alice", "alice@example.com"),
  (2, "Bob", "bob@example.com")
)
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?), (?, ?, ?)
```

タプルの要素は、テーブルの`*`射影で定義したカラムの順序に対応します。モデルのフィールド順とカラム順が異なるテーブルでも、値は`*`射影の順序に従って正しくバインドされます。

> **注意**: 0.7.x以前は、タプルの要素がモデルのフィールド順のままバインドされていたため、`*`射影の順序と異なる場合に値が意図しないカラムへ挿入される可能性がありました。0.8.0で修正されています。該当するテーブルがある場合、アップグレード後にテストで確認してください。

### `insertInto`メソッドを使用

特定のカラムにのみ値を挿入する場合に便利です（例えばAUTO INCREMENTを使用している場合など）：

```scala mdoc:silent:nest
val insert = TableQuery[User]
  .insertInto(user => user.name *: user.email)
  .values(("Alice", "alice@example.com"))
// INSERT INTO user (`name`, `email`) VALUES(?, ?)

// 複数のレコードを一度に挿入
val multiInsert = TableQuery[User]
  .insertInto(user => user.name *: user.email)
  .values(
    ("Alice", "alice@example.com"),
    ("Bob", "bob@example.com")
  )
// INSERT INTO user (`name`, `email`) VALUES(?, ?), (?, ?)
```

カラムを名前付きタプルで指定すると、値も名前付きタプルで渡し、名前でカラムと対応させます。名前の順番が違う値はコンパイルエラーになるので、同じ型の2つのカラムを取り違えることがありません。

```scala mdoc:silent:nest
val insert = TableQuery[User]
  .insertInto(user => (name = user.name, email = user.email))
  .values((name = "Alice", email = "alice@example.com"))
// INSERT INTO user (`name`, `email`) VALUES(?, ?)
```

### モデルオブジェクトを使用（`+=`と`++=`演算子）

```scala mdoc:silent:nest
// 1件挿入
val insert = TableQuery[User] += User(1, "Alice", "alice@example.com")
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?)

// 複数件挿入
val multiInsert = TableQuery[User] ++= NonEmptyList.of(
  User(1, "Alice", "alice@example.com"),
  User(2, "Bob", "bob@example.com")
)
// INSERT INTO user (`id`, `name`, `email`) VALUES(?, ?, ?), (?, ?, ?)
```

### SELECT結果を使用したINSERT

SELECTの結果を別のテーブルに挿入することもできます：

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

ユニークキーまたはプライマリーキーが重複した場合に既存の行を更新するON DUPLICATE KEY UPDATE句の使用。カラムを渡すと、挿入しようとした行の値でそのカラムを更新します：

```scala mdoc:silent:nest
val upsert = TableQuery[User]
  .insert((9, "Alice", "alice@example.com"))
  .onDuplicateKeyUpdate(v => v.name *: v.email)
// MySQL:   INSERT INTO user (`id`, `name`, `email`) VALUES (?,?,?)
//          AS incoming ON DUPLICATE KEY UPDATE `name` = incoming.`name`, `email` = incoming.`email`
// MariaDB: INSERT INTO user (`id`, `name`, `email`) VALUES (?,?,?)
//          ON DUPLICATE KEY UPDATE `name` = VALUES(`name`), `email` = VALUES(`email`)
```

代入を自分で書く場合は、テーブルと`incoming`を受け取る関数を渡します。テーブルのカラムは既存の行のカラムで、`incoming(カラム)`は挿入しようとした行のカラムです。代入には値も使えます：

```scala mdoc:silent:nest
val upsertWithAssignments = TableQuery[User]
  .insert((9, "Alice", "alice@example.com"))
  .onDuplicateKeyUpdate((user, incoming) => (user.email := incoming(user.email), user.name := "UpdatedName"))
// MySQL:   ... AS incoming ON DUPLICATE KEY UPDATE `email` = incoming.`email`, `name` = ?
// MariaDB: ... ON DUPLICATE KEY UPDATE `email` = VALUES(`email`), `name` = ?
```

挿入しようとした行は、入口のデータベースに合わせて書かれます。MySQL 8.0.19以降は行の別名（`AS incoming`）を、MariaDBは`VALUES(カラム)`を使います。`INSERT ... SELECT`は行の別名を持てないため、MySQLでも`VALUES(カラム)`を使います。

### INSERT IGNOREとREPLACE

`ignore`は`INSERT IGNORE`で挿入し、ユニークキーまたはプライマリーキーが重複する行を、失敗させずに飛ばします。`replace`と`replaceInto`は、`insert`と`insertInto`と同じ形で値を受け取り、新しい行と重複する既存の行を置き換えます：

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

## UPDATE文

既存のレコードを更新するには：

### 単一カラムの更新

```scala mdoc:silent:nest
val update = TableQuery[User].update(_.name)("UpdatedName")
// UPDATE user SET name = ?
```

### 複数カラムの更新

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(u => u.name *: u.email)(("UpdatedName", "updated-email@example.com"))
// UPDATE user SET name = ?, email = ?
```

カラムと値は、名前付きタプルで指定して、名前で対応させることもできます。

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(u => (name = u.name, email = u.email))((name = "UpdatedName", email = "updated-email@example.com"))
// UPDATE user SET name = ?, email = ?
```

### 式による更新

カラムを、そのカラム自身の値を使った式などで更新するには、`:=` で代入します。値も同じように代入でき、複数の代入はタプルで並べます。

```scala mdoc:silent:nest
case class Product(id: Long, name: String, stock: Int) derives Table
object Product:
  given Codec[Product] = Codec.derived[Product]

val update = TableQuery[Product]
  .update(product => (product.stock := product.stock - 1, product.name := "Sold out soon"))
  .where(_.id === 1L)
// UPDATE product SET stock = stock - ?, name = ? WHERE product.id = ?
```

`+`、`-`、`*`、`/` は、カラムと値を組み合わせます。値はパラメーターとしてバインドされます。これらは `select` や `where` でも使えます。代入は、`set` で更新にあとから足すこともできます。

```scala mdoc:silent:nest
val update = TableQuery[Product]
  .update(_.name)("Restocked")
  .set(product => product.stock := product.stock + 10)
// UPDATE product SET name = ?, stock = stock + ?
```

### 条件付き更新（特定のカラムの更新を条件によってスキップ）

```scala mdoc:silent:nest
val shouldUpdate = true // または false
val update = TableQuery[User]
  .update(_.name)("UpdatedName")
  .set(_.email, "updated-email@example.com", shouldUpdate)
// shouldUpdate が true の場合: UPDATE user SET name = ?, email = ?
// shouldUpdate が false の場合: UPDATE user SET name = ?
```

### モデルオブジェクトを使用した更新

```scala mdoc:silent:nest
val update = TableQuery[User].update(User(1, "UpdatedName", "updated-email@example.com"))
// UPDATE user SET id = ?, name = ?, email = ?
```

### WHERE条件付き更新

```scala mdoc:silent:nest
val update = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
// UPDATE user SET name = ? WHERE id = ?

// AND条件の追加
val updateWithMultipleConditions = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
  .and(_.email === "alice@example.com")
// UPDATE user SET name = ? WHERE id = ? AND email = ?

// OR条件の追加
val updateWithOrCondition = TableQuery[User]
  .update(_.name)("UpdatedName")
  .where(_.id === 1)
  .or(_.id === 2)
// UPDATE user SET name = ? WHERE id = ? OR id = ?
```

## DELETE文

レコードを削除するには：

### 基本的なDELETE

```scala mdoc:silent:nest
val delete = TableQuery[User].delete
// DELETE FROM user
```

### WHERE条件付き削除

```scala mdoc:silent:nest
val delete = TableQuery[User]
  .delete
  .where(_.id === 1)
// DELETE FROM user WHERE id = ?

// AND/OR条件の追加
val deleteWithMultipleConditions = TableQuery[User]
  .delete
  .where(_.id === 1)
  .and(_.email === "alice@example.com")
// DELETE FROM user WHERE id = ? AND email = ?
```

### LIMIT付き削除

特定の数のレコードのみを削除するには：

```scala mdoc:silent:nest
val delete = TableQuery[User]
  .delete
  .where(_.id > 10)
  .limit(5)
// DELETE FROM user WHERE id > ? LIMIT ?
```

## JSONの関数

`Codec.Json`の型（[カスタムデータ型](/ja/tutorial/Custom-Data-Type.md)を参照）と、その`Option`の列には、JSONの関数が付きます。MySQLとMariaDBの両方にある関数で、パスはすべてパラメーターとして送ります。それ以外の型の列にはJSONの関数がないので、呼ぶとコンパイルエラーになります。

```scala 3
case class Settings(theme: String, size: Int)
given Codec.Json[Settings] = Codec.json[Settings](...)

case class Profile(id: Long, settings: Settings) derives Table
val profile = TableQuery[Profile]

// パスのスカラー値（文字列は引用符を外す）
profile.select(_.settings.extract[String]("$.theme"))
// SELECT JSON_UNQUOTE(JSON_EXTRACT(profile.`settings`, ?)) FROM profile

// パスのJSONの文書（型のCodecで読む）
profile.select(_.settings.extractJson[String]("$.tags"))
// SELECT JSON_EXTRACT(profile.`settings`, ?) FROM profile

// 条件
profile.select(_.id).where(_.settings.extract[Int]("$.size") > 10)
profile.select(_.id).where(_.settings.contains("\"kotlin\"", "$.tags"))   // JSON_CONTAINS(profile.`settings`, ?, ?)
profile.select(_.id).where(_.settings.containsPath("$.tags"))             // JSON_CONTAINS_PATH(profile.`settings`, 'one', ?)
profile.select(_.settings.length("$.tags"))                               // JSON_LENGTH(profile.`settings`, ?)
profile.select(_.id).where(_.settings.overlaps("""["a", "b"]""", "$.tags")) // JSON_OVERLAPS(JSON_EXTRACT(profile.`settings`, ?), ?)
profile.select(_.id).where(_.settings.memberOf("$.tags", "kotlin"))       // JSON_CONTAINS(profile.`settings`, JSON_ARRAY(?), ?)

// 文書の一部の更新
profile.update(p => p.settings := p.settings.set("$.theme", "dark").remove("$.tags"))
// UPDATE profile SET `settings` = JSON_REMOVE(JSON_SET(`settings`, ?, ?), ?)

// Codec.JsonでJSONにした文書をパスに入れる
profile.update(p => p.settings := p.settings.setJson("$.backup", Settings("light", 12)))
// UPDATE profile SET `settings` = JSON_SET(`settings`, ?, JSON_EXTRACT(?, '$'))
```

- `extract`は、パスがないと`NULL`になります。ないかもしれないパスは、`extract[Option[String]]`のように`Option`で読んでください。
- `set`はパスがなければ値を足し、`replace`は既存の値だけを変えます。どちらもスカラー値（`String`、`Int`、`Long`、`Double`、`BigDecimal`、`Boolean`）を受け取ります。
- `setJson`と`replaceJson`は`Codec.Json`の型の値を受け取り、`JSON_EXTRACT(?, '$')`を通して、文字列ではなくJSONの文書として保存します。MySQLとMariaDBの両方で使える書き方です。
- `contains`と`overlaps`は候補をJSONのテキストとして受け取るので、文字列は`"\"kotlin\""`のように引用符を付けて書きます。
- `memberOf`は、スカラー値が配列の要素かどうかを調べます（MySQLの`MEMBER OF`と同じ）。MariaDBには`MEMBER OF`がないため、両方で同じ意味になる`JSON_CONTAINS(列, JSON_ARRAY(?), パス)`として書きます。値は引用符なしで渡し、型も区別します。`memberOf("$.ids", 2)`は数値の2には一致しますが、文字列の`"2"`には一致しません。
- JSONを入れた`String`の列は、`asJson`で同じ関数を使えます：`profile.select(_.raw.asJson.extract[String]("$.a"))`。

## 高度なクエリ例

### サブクエリ

サブクエリを使用した例：

```scala mdoc:silent:nest
val subQuery = TableQuery[Order]
  .select(order => order.userId)
  .where(_.quantity > 10)

val mainQuery = TableQuery[User]
  .select(user => user.name)
  .where(_.id IN subQuery)
// SELECT name FROM user WHERE id IN (SELECT user_id FROM order WHERE quantity > ?)
```

### 複雑な結合と条件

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

### 条件分岐を含むクエリ

実行時の条件によってクエリを変えたい場合：

```scala mdoc:silent:nest
val nameOption: Option[String] = Some("Alice") // または None
val minIdOption: Option[Int] = Some(5) // または None

val query = TableQuery[User]
  .selectAll
  .whereOpt(user => nameOption.map(name => user.name === name))
  .andOpt(user => minIdOption.map(minId => user.id >= minId))
// nameOption と minIdOption が Some の場合:
// SELECT id, name, email FROM user WHERE name = ? AND id >= ?
// nameOption が None で minIdOption が Some の場合:
// SELECT id, name, email FROM user WHERE id >= ?
// 両方が None の場合:
// SELECT id, name, email FROM user
```

## クエリの実行

構築したクエリは次のように実行します：

```scala mdoc:silent:nest
import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

// Connectorを作成
val connector = Connector.fromDataSource(datasource)

(for
  // SELECTクエリの実行
  users <- TableQuery[User].selectAll.where(_.id > 5).query.to[List]  // Listとして結果を取得
  // 単一の結果を取得
  user <- TableQuery[User].selectAll.where(_.id === 1).query.to[Option]
  // 更新系クエリの実行
  _ <- TableQuery[User].update(_.name)("NewName").where(_.id === 1).update
yield ???).transaction(connector)
```

## 次のステップ

これでクエリビルダーを使って型安全にクエリを構築する方法がわかりました。この方法を使うと、SQLを直接書くよりも多くのエラーをコンパイル時に検出でき、より安全なコードを書くことができます。

次は[スキーマ](/ja/tutorial/Schema.md)に進み、Scalaコードでデータベーススキーマを定義する方法を学びましょう。
