{%
  laika.title = パラメータ
  laika.metadata.language = ja
%}

# パラメータ化されたクエリ

[シンプルプログラム](/ja/tutorial/Simple-Program.md)では基本的なクエリの実行方法を学びました。実際のアプリケーションでは、ユーザー入力や変数の値に基づいてクエリを実行することが多くなります。このページでは、安全にパラメータを扱う方法を学びます。

ldbcでは、SQLインジェクション攻撃を防ぐために、パラメータ化されたクエリを使用することを強く推奨しています。パラメータ化されたクエリを使うと、SQLコードとデータを分離し、より安全なデータベースアクセスが可能になります。

## パラメータの基本

ldbcでは、SQL文にパラメータを埋め込むための2つの主要な方法があります：

1. **動的パラメータ** - 通常のパラメータとして使用され、SQLインジェクション攻撃を防ぐために`PreparedStatement`によって処理される
2. **識別子のエスケープ** - テーブル名・カラム名など識別子をバッククォートで安全に埋め込む（`ident` 関数を使用）

## 動的パラメータの追加

まずは、パラメーターを持たないクエリを作成します。

```scala mdoc:invisible
import cats.effect.IO
import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.catseffect.{ *, given }

val datasource = MySQLDataSource.build[IO]("127.0.0.1", 13306, "ldbc").setPassword("password").setDatabase("world")
import java.time.*
import cats.data.NonEmptyList

val id = 1
val name = "Alice"
val email = "alice@example.com"
val active = true
def conn: ldbc.sql.Connection[IO] = ???
```

```scala mdoc:compile-only
sql"SELECT name, email FROM user".query[(String, String)].to[List]
```

次にクエリをメソッドに組み込んで、ユーザーが指定する`id`と一致するデータのみを選択するパラメーターを追加してみましょう。文字列の補間を行うのと同じように、`id`引数を`$id`としてSQL文に挿入します。

```scala mdoc:silent:nest
val id = 1

sql"SELECT name, email FROM user WHERE id = $id".query[(String, String)].to[List]
```

Connectorを使用してクエリを実行すると問題なく動作します。

```scala mdoc:silent:nest
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

// Connectorを作成
val connector = Connector.fromDataSource(datasource)

sql"SELECT name, email FROM user WHERE id = $id"
  .query[(String, String)]
  .to[List]
  .readOnly(connector)
```

ここでは何が起こっているのでしょうか？文字列リテラルをSQL文字列にドロップしているだけのように見えますが、実際には`PreparedStatement`を構築しており、`id`値は最終的に`setInt`の呼び出しによって設定されます。これにより、SQLインジェクション攻撃からアプリケーションを守ることができます。

さまざまな型のパラメータを使用できます：

```scala mdoc:silent:nest
val id: Int = 1
val name: String = "Alice"
val active: Boolean = true
val createdAt: LocalDateTime = LocalDateTime.now()

sql"INSERT INTO user (id, name, active, created_at) VALUES ($id, $name, $active, $createdAt)"
```

ldbcでは、各型に対して適切なエンコーダーが用意されており、Scala/Javaの値をSQLの値に安全に変換します。

## 複数のパラメータ

複数のパラメータも同様に使用できます。

```scala mdoc:silent:nest
val id = 1
val email = "alice@example.com"

// Connectorを使用して実行
  sql"SELECT name, email FROM user WHERE id = $id AND email > $email"
    .query[(String, String)]
    .to[List]
    .readOnly(connector)
```

## クエリーの結合

大きなクエリを構築する場合は、複数のSQLフラグメントを結合することができます。

```scala mdoc:silent:nest
val baseQuery = sql"SELECT name, email FROM user"
val whereClause = sql"WHERE id > $id"
val orderClause = sql"ORDER BY name ASC"

val query = baseQuery ++ whereClause ++ orderClause
```

## SQLヘルパー関数

ldbcは、複雑なSQL句を簡単に構築するためのヘルパー関数を多数提供しています。

### IN句の扱い

SQLでよくある課題は、一連の値をIN句で使用したい場合です。ldbcでは`in`関数を使って簡単に実装できます。

```scala mdoc:silent:nest
val ids = NonEmptyList.of(1, 2, 3)

// Connectorを使用して実行
  (sql"SELECT name, email FROM user WHERE " ++ in(sql"id", ids))
    .query[(String, String)]
    .to[List]
    .readOnly(connector)
```

これは以下のSQLに相当します：

```sql
SELECT name, email FROM user WHERE (id IN (?, ?, ?))
```

`ids`は`NonEmptyList`である必要があることに注意してください。これはIN句が空であってはならないためです。

### その他のヘルパー関数

ldbcでは他にも多くの便利な関数を提供しています：

#### VALUES句の生成

```scala mdoc:silent:nest
val users = NonEmptyList.of(
  (1, "Alice", "alice@example.com"),
  (2, "Bob", "bob@example.com")
)

(sql"INSERT INTO user (id, name, email) " ++ values(users))
```

#### WHERE句の条件

AND条件とOR条件を簡単に構築できます：

```scala mdoc:silent:nest
val activeFilter = sql"active = true"
val nameFilter = sql"name LIKE ${"A%"}"
val emailFilter = sql"email IS NOT NULL"

// WHERE (active = true) AND (name LIKE 'A%') AND (email IS NOT NULL)
val query1 = sql"SELECT * FROM user " ++ whereAnd(activeFilter, nameFilter, emailFilter)

// WHERE (active = true) OR (name LIKE 'A%')
val query2 = sql"SELECT * FROM user " ++ whereOr(activeFilter, nameFilter)
```

#### SET句の生成

UPDATE文のSET句を簡単に生成できます：

```scala mdoc:silent:nest
val name = "New Name"
val email = "new@example.com"

val updateValues = set(
  sql"name = $name",
  sql"email = $email",
  sql"updated_at = NOW()"
)

sql"UPDATE user " ++ updateValues ++ sql" WHERE id = 1"
```

#### ORDER BY句の生成

```scala mdoc:silent:nest
val query = sql"SELECT * FROM user " ++ orderBy(sql"name ASC", sql"created_at DESC")
```

### オプションの条件

条件がオプションの場合（存在しない可能性がある場合）は、`Opt`サフィックスが付いた関数を使用できます：

```scala
val nameOpt: Option[String] = Some("Alice")
val emailOpt: Option[String] = None

val nameFilter = nameOpt.map(name => sql"name = $name")
val emailFilter = emailOpt.map(email => sql"email = $email")

// nameFilterはSome(...)、emailFilterはNoneなので、WHERE句には「name = ?」のみが含まれます
val query = sql"SELECT * FROM user " ++ whereAndOpt(nameFilter, emailFilter)
```

## 識別子のエスケープ

カラム名やテーブル名など、SQL文の構造的な部分をパラメータ化したい場合があります。このような場合、`ident` 関数を使用します。

動的パラメータ（通常の`$value`）は`PreparedStatement`によって処理され、クエリ文字列では`?`に置き換えられますが、`ident` は識別子をバッククォートで囲んでSQL文に直接埋め込みます。NUL文字の除去も行うため、識別子を安全に扱えます。

```scala mdoc:silent:nest
val column = "name"
val table = "user"

// 動的パラメータとして扱うと「SELECT ? FROM user」となってしまう
// sql"SELECT $column FROM user".query[String].to[List]

// ident を使うと「SELECT `name` FROM `user`」となる
sql"SELECT ${ident(column)} FROM ${ident(table)}".query[String].to[List]
```

`ident` の一般的な使用例：

```scala mdoc:silent:nest
// 動的なカラム選択
val sortColumn = "created_at"

sql"SELECT * FROM user ORDER BY ${ident(sortColumn)} DESC"

// 動的なテーブル選択
val schema = "public"
val table = "user"

sql"SELECT * FROM ${ident(schema)}.${ident(table)}"
```

@:callout(warning)
**信頼できない入力を `ident` に渡さないでください。**
`ident` はバッククォートをエスケープするため、値が識別子の外に抜け出してSQL文の構造を変えることはできません。しかし、*どの*識別子を参照するかは制限しません。ユーザー入力を `ident` に渡すと、そのユーザーはデータベースユーザーがアクセスできる任意のテーブルやカラムを選べてしまいます。

`ident` は信頼できる値（定数・設定値など）に対してのみ使用してください。識別子をユーザー入力に応じて変える必要がある場合は、入力をそのまま渡さず、アプリケーション側で固定の許可リストの識別子に対応付けてください。後述の`isSimpleIdentifier`は値が識別子として妥当な形式かを判定するだけで、認可のチェックではありません。
@:@

## パラメータのエスケープとsql_mode

動的パラメータは`PreparedStatement`が処理するため、通常はエスケープを意識する必要はありません。ただし、ldbcコネクターのクライアントサイド`PreparedStatement`（`useServerPrepStmts = false`、既定）はクエリをクライアント側で組み立てるため、エスケープ方法がサーバーの`sql_mode`に依存します。

ldbcはセッションの`sql_mode`を追跡し、以下のように文字列リテラルをエスケープします。

| sql_mode | エスケープ方法 |
|----------|--------------|
| 既定 | `'` → `\'`、`"` → `\"`、`\` → `\\`、制御文字 → `\0` `\b` `\n` `\r` `\Z` |
| `NO_BACKSLASH_ESCAPES` | `'` → `''`（シングルクォートの二重化） |

`NO_BACKSLASH_ESCAPES`が有効なセッションではバックスラッシュが通常の文字として扱われるため、`\'`ではクォートを無効化できません。そのためクォートの二重化に切り替えています。

この`sql_mode`は接続時に取得したあと、サーバーから受信するOK/EOFパケットごとに更新されます。接続後に`SET SESSION sql_mode = ...`を実行した場合でも、その時点以降のクエリ生成に正しく反映されます。

利用者側で必要な設定はありません。

## 識別子と値のクォート（JDBC 4.3互換API）

JDBC 4.3で標準化されたクォート用のメソッドが`Statement`および`PreparedStatement`で利用できます。`sql`補間子の外でSQL文を組み立てる場合や、JDBC標準APIとの互換性が必要な場合に使用します。

| メソッド | 用途 |
|---------|------|
| `enquoteLiteral(value)` | 文字列をシングルクォートで囲んだリテラルにする |
| `enquoteIdentifier(identifier, alwaysQuote)` | 識別子をクォートする |
| `enquoteNCharLiteral(value)` | `N`プレフィックス付きの各国文字リテラルにする |
| `isSimpleIdentifier(identifier)` | クォートなしで使える単純な識別子か判定する |

```scala mdoc:compile-only
for
  stmt <- conn.createStatement()
  a    <- stmt.enquoteLiteral("G'Day")              // 'G''Day'
  b    <- stmt.enquoteIdentifier("my table", false) // `my table`
  c    <- stmt.enquoteIdentifier("user", true)      // `user`
  d    <- stmt.enquoteNCharLiteral("Hello")         // N'Hello'
  e    <- stmt.isSimpleIdentifier("user_name")      // true
  f    <- stmt.isSimpleIdentifier("select")         // false（予約語）
yield ()
```

`isSimpleIdentifier`はMySQLの規則に従い、`[0-9a-zA-Z$_]`と`U+0080`以上の拡張文字のみで構成され、数字のみではなく、64文字以内で、予約語でないものを単純な識別子と判定します。`ANSI_QUOTES` sql_modeが有効な場合、識別子のクォート文字はバッククォートではなく`"`になります。

> **注意**: `sql`補間子の中で識別子を埋め込む場合は、引き続き`ident`を使用してください。これらのメソッドは`Statement`のインスタンスを必要とするため、主にSQL文を文字列として組み立てる場面で使います。

## 条件付きSQL断片

条件に応じてSQL断片を付加したい場合は、`when` 関数を使用します。

```scala mdoc:silent:nest
val limit: Option[Int] = Some(10)

sql"SELECT name, email FROM user" ++ when(limit.isDefined)(sql" LIMIT ${limit.get}")
```

`when(condition)(fragment)` は `condition` が `true` のときだけ `fragment` を追加します。`false` のときは空の断片になります。

複数の条件を組み合わせることもできます：

```scala mdoc:silent:nest
val nameFilter: Option[String] = Some("Alice")
val activeOnly: Boolean = true

val query =
  sql"SELECT * FROM user" ++
  when(nameFilter.isDefined)(sql" WHERE name = ${nameFilter.get}") ++
  when(activeOnly)(sql" AND active = true")
```

## ページネーション

一覧取得でよく使われる `LIMIT` / `OFFSET` を簡潔に書くには、`paginate` 関数を使用します。

```scala mdoc:compile-only
// limit と offset を両方指定
sql"SELECT name, email FROM user " ++ paginate(limit = 20, offset = 40)
// → SELECT name, email FROM user LIMIT ? OFFSET ?

// limit のみ指定
sql"SELECT name, email FROM user " ++ paginate(limit = 20)
// → SELECT name, email FROM user LIMIT ?
```

ページ番号からオフセットを計算する場合の例：

```scala mdoc:silent:nest
val pageSize = 20
val page     = 3  // 1始まり

sql"SELECT name, email FROM user ORDER BY id " ++ paginate(limit = pageSize, offset = (page - 1) * pageSize)
```

> **注意**: `limit` または `offset` に負の値を渡すと `IllegalArgumentException` がスローされます。

## 次のステップ

これでパラメータ化されたクエリの使い方を理解できました。パラメータを扱えるようになると、より複雑で実用的なデータベースクエリを構築できるようになります。

次は[データ選択](/ja/tutorial/Selecting-Data.md)に進み、データをさまざまな形式で取得する方法を学びましょう。
