{%
  laika.title = コネクタ
  laika.metadata.language = ja
%}

# コネクタ

この章では、ldbc独自のMySQLコネクタを使用したデータベース接続について説明します。

ScalaでMySQLデータベースへの接続を行うためにはJDBCを使用する必要があります。JDBCはJavaの標準APIであり、Scalaでも使用することができます。
JDBCはJavaで実装が行われているためScalaで使用する場合でもJVM環境でのみ動作することができます。

昨今のScalaを取り巻く環境はJSやNativeなどの環境でも動作できるようプラグインの開発が盛んに行われています。
ScalaはJavaの資産を使用できるJVMのみで動作する言語から、マルチプラットフォーム環境でも動作できるよう進化を続けています。

しかし、JDBCはJavaの標準APIでありScalaのマルチプラットフォーム環境での動作をサポートしていません。

そのため、ScalaでアプリケーションをJS, Nativeなどで動作できるように作成を行ったとしてもJDBCを使用できないため、MySQLなどのデータベースへ接続を行うことができません。

Typelevel Projectには[Skunk](https://github.com/typelevel/skunk)と呼ばれる[PostgreSQL](https://www.postgresql.org/)用のScalaライブラリが存在します。
このプロジェクトはJDBCを使用しておらず、純粋なScalaのみでPostgreSQLへの接続を実現しています。そのため、Skunkを使用すればJVM, JS, Native環境を問わずPostgreSQLへの接続を行うことができます。

ldbc コネクタはこのSkunkに影響を受けてJVM, JS, Native環境を問わずMySQLへの接続を行えるようにするために開発が行われてるプロジェクトです。

ldbcコネクタは一番低レイヤーのAPIとなります。
今後このコネクタを使用してより高レイヤーのAPIを提供する予定です。また既存の高レイヤーのAPIとの互換性を持たせることも予定しています。

使用するにはプロジェクトに以下の依存関係を設定する必要があります。

**JVM**

```scala mdoc:invisible
import cats.Monad
import cats.effect.IO
import ldbc.dsl.*
import ldbc.sql.{ PreparedStatement, Statement }

def conn: ldbc.mysql.LdbcConnection[IO] = ???
def statement: PreparedStatement[IO] = ???
```

```scala 3
libraryDependencies ++= Seq(
  "@ORGANIZATION@" %% "ldbc-mysql"       % "@VERSION@",
  "@ORGANIZATION@" %% "ldbc-cats-effect" % "@VERSION@"
)
```

**JS/Native**

```scala 3
libraryDependencies ++= Seq(
  "@ORGANIZATION@" %%% "ldbc-mysql"       % "@VERSION@",
  "@ORGANIZATION@" %%% "ldbc-cats-effect" % "@VERSION@"
)
```

**サポートバージョン**

現在のバージョンは以下のバージョンのMySQLをサポートしています。

- MySQL 5.7.x
- MySQL 8.x

メインサポートはMySQL 8.xです。MySQL 5.7.xはサブサポートとなります。そのためMySQL 5.7.xでの動作には注意が必要です。
将来的にはMySQL 5.7.xのサポートは終了する予定です。

## 接続

ldbcコネクタを使用してMySQLへの接続を行うためには、`MySQLDataSource`を使用します。

```scala mdoc:silent:nest
import cats.effect.IO
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

val datasource = MySQLDataSource
  .build[IO](
    host = "127.0.0.1",
    port = 3306,
    user = "root",
  )
```

以下は`Connection`構築時に設定できるプロパティの一覧です。

| プロパティ                     | 詳細                                                            | 必須 |
|---------------------------|---------------------------------------------------------------|----|
| `host`                    | `データベースホスト情報`                                                 | ✅  |
| `port`                    | `データベースポート情報`                                                 | ✅  |
| `user`                    | `データベースユーザー情報`                                                | ✅  |
| `password`                | `データベースパスワード情報 (default: None)`                               | ❌  |
| `database`                | `データベース名情報 (default: None)`                                   | ❌  |
| `debug`                   | `デバッグ情報を表示するかどうか  (default: false)`                           | ❌  |
| `ssl`                     | `SSLの設定 (default: SSL.None)`                                  | ❌  |
| `socketOptions`           | `TCP/UDP ソケットのソケットオプションを指定する (default: defaultSocketOptions)` | ❌  |
| `readTimeout`             | `タイムアウト時間を指定する (default: Duration.Inf)`                       | ❌  |
| `allowPublicKeyRetrieval` | `公開鍵を取得するかどうか (default: false)`                               | ❌  |
| `logHandler`              | `ログ出力設定`                                                      | ❌  |
| `before`                  | `コネクション確立後に実行する処理`                                            | ❌  |
| `after`                   | `コネクションを切断する前に実行する処理`                                         | ❌  |
| `tracer`                  | `メトリクス出力用のトレーサー設定 (default: Tracer.noop)`                     | ❌  |

`MySQLDataSource`から`Connector`を作成してデータベース操作を実行します。`Connector`は`DBIO`モナドを実際のデータベース操作に変換するインターフェースです。

```scala mdoc:silent:nest
import ldbc.mysql.*
import ldbc.catseffect.{ *, given }

// Connectorを作成
val connector = Connector.fromDataSource(datasource)

// DBIOを実行
sql"SELECT 1".query[Int].unsafe.readOnly(connector)
```

また、低レベルのConnection APIを直接使用する必要がある場合は、`ldbc.mysql.syntax.*`の`use`拡張メソッドでコネクションを取得できます：

```scala 3
import ldbc.mysql.syntax.*

datasource.use { conn =>
  // Connection APIを直接使用
}
```

### 認証

MySQLでの認証は、クライアントがMySQLサーバーへ接続するときにLoginRequestというフェーズでユーザ情報を送信します。そして、サーバー側では送られたユーザが`mysql.user`テーブルに存在するか検索を行い、どの認証プラグインを使用するかを決定します。認証プラグインが決定した後にサーバーはそのプラグインを呼び出してユーザー認証を開始し、その結果をクライアント側に送信します。このようにMySQLでは認証がプラガブル（様々なタイプのプラグインを付け外しできる）になっています。

MySQLでサポートされている認証プラグインは[公式ページ](https://dev.mysql.com/doc/refman/8.0/ja/authentication-plugins.html)に記載されています。

ldbcは現時点で以下の認証プラグインをサポートしています。

- ネイティブプラガブル認証
- SHA-256 プラガブル認証
- SHA-2 プラガブル認証のキャッシュ
- クリアテキストプラガブル認証

※ ネイティブプラガブル認証とSHA-256 プラガブル認証はMySQL 8.xから非推奨となったプラグインです。特段理由がない場合はSHA-2 プラガブル認証のキャッシュを使用することを推奨します。

@:callout(warning)
**重要なセキュリティ注意事項：**
MySQL クリアテキストプラガブル認証は、パスワードを平文でサーバーに送信する認証方式です。この認証プラグインを使用する場合は、必ずSSL/TLS接続を有効にしてください。SSL/TLS接続なしでの使用は、パスワードがネットワーク上で平文として送信されるため、セキュリティ上非常に危険です。

この認証プラグインは主にAWS IAM認証やその他の外部認証システムとの統合で使用されます。SSL/TLS接続の設定方法については、[チュートリアルのSSL設定セクション](/ja/tutorial/Connection.md#ssl設定を使用したコネクション)を参照してください。
@:@

ldbcのアプリケーションコード上で認証プラグインを意識する必要はありません。ユーザーはMySQLのデータベース上で使用したい認証プラグインで作成されたユーザーを作成し、ldbcのアプリケーションコード上ではそのユーザーを使用してMySQLへの接続を試みるだけで問題ありません。
ldbcが内部で認証プラグインを判断し、適切な認証プラグインを使用してMySQLへの接続を行います。

## 実行

以降の処理では以下テーブルを使用しているものとします。

```sql
CREATE TABLE users (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(255) NOT NULL,
  age INT NULL
);
```

以降の例では、MySQL 固有の`LdbcConnection`（`Statement`/`PreparedStatement`の生成メソッドを提供）を`ldbc.mysql.Connection`ファクトリで取得し、`use`で利用します。

```scala mdoc:silent:nest
import cats.effect.IO
import ldbc.mysql.Connection
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }
import ldbc.telemetry.Tracer

given Tracer[IO] = Tracer.noop[IO]

val connection = Connection[IO]("127.0.0.1", 3306, "ldbc", password = Some("password"), ssl = SSL.Trusted)
```

### Statement

`Statement`は動的なパラメーターを使用しないSQLを実行するためのAPIです。

※ `Statement`は動的なパラメーターを使用しないため、使い方によってはSQLインジェクションのリスクがあります。そのため、動的なパラメーターを使用する場合は`PreparedStatement`を使用することを推奨します。

`Connection`の`createStatement`メソッドを使用して`Statement`を構築します。

#### 読み取りクエリ

読み取り専用のSQLを実行する場合は`executeQuery`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値は`ResultSet`に格納されて戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    result <- statement.executeQuery("SELECT * FROM users")
  yield result // ResultSetを使用した処理
}
```

#### 書き込みクエリ

書き込みを行うSQLを実行する場合は`executeUpdate`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値は影響を受けた行数が戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    result <- statement.executeUpdate("INSERT INTO users (name, age) VALUES ('Alice', 20)")
  yield result
}
```

#### AUTO_INCREMENTの値を取得

`Statement`を使用してクエリ実行後にAUTO_INCREMENTの値を取得する場合は`getGeneratedKeys`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値はAUTO_INCREMENTに生成された値が戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    _ <- statement.executeUpdate("INSERT INTO users (name, age) VALUES ('Alice', 20)", Statement.RETURN_GENERATED_KEYS)
    generatedKeys <- statement.getGeneratedKeys()
  yield generatedKeys
}
```

#### 値と識別子のクォート

SQL文を文字列として組み立てる場合に、値や識別子を安全にクォートするためのメソッドです。JDBC 4.3で標準化されたAPIに対応しており、`Statement`と`PreparedStatement`の両方で利用できます。

| メソッド | 用途 |
|-----------------------------------------------|-----------------------------------|
| `enquoteLiteral(value)` | `文字列をシングルクォートで囲んだリテラルにする` |
| `enquoteIdentifier(identifier, alwaysQuote)`  | `識別子をクォートする` |
| `enquoteNCharLiteral(value)` | `Nプレフィックス付きの各国文字リテラルにする` |
| `isSimpleIdentifier(identifier)` | `クォートなしで使える単純な識別子か判定する` |

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    literal   <- statement.enquoteLiteral("G'Day")              // 'G''Day'
    quoted    <- statement.enquoteIdentifier("my table", false) // `my table`
    nchar     <- statement.enquoteNCharLiteral("Hello")         // N'Hello'
    isSimple  <- statement.isSimpleIdentifier("user_name")      // true
  yield isSimple
}
```

`isSimpleIdentifier`はMySQLの規則に従い、`[0-9a-zA-Z$_]`と`U+0080`以上の拡張文字のみで構成され、数字のみではなく、64文字以内で、予約語でないものを単純な識別子と判定します。

`ANSI_QUOTES` sql_modeが有効な場合、識別子のクォート文字はバッククォートではなく`"`になります。

※ これらのメソッドはSQL文を文字列として組み立てる場合の補助です。動的な値を扱う場合は、`PreparedStatement`のパラメーターを使用してください。

@:callout(warning)
`enquoteIdentifier`は値が識別子の外に抜け出すことを防ぎますが、どのテーブルやカラムを参照するかは制限しません。信頼できない入力を渡さず、アプリケーション側でユーザー入力を固定の許可リストの識別子に対応付けてください。
@:@

### Client/Server PreparedStatement

ldbcでは`PreparedStatement`を`Client PreparedStatement`と`Server PreparedStatement`に分けて提供しています。

`Client PreparedStatement`は動的なパラメーターを使用してアプリケーション上でSQLの構築を行い、MySQLサーバーに送信を行うためのAPIです。
そのためMySQLサーバーへのクエリ送信方法は`Statement`と同じになります。

このAPIはJDBCの`PreparedStatement`に相当します。

より安全なMySQLサーバー内でクエリを構築するための`PreparedStatement`は`Server PreparedStatement`で提供されますので、そちらを使用してください。

`Server PreparedStatement`は実行を行うクエリをMySQLサーバー内で事前に準備を行い、アプリケーション上でパラメーターを設定して実行を行うためのAPIです。

`Server PreparedStatement`では実行するクエリの送信とパラメーターの送信が分けて行われるため、クエリの再利用が可能となります。

`Server PreparedStatement`を使用する場合事前にクエリをMySQLサーバーで準備します。格納するためにMySQLサーバーはメモリを使用しますが、クエリの再利用が可能となるため、パフォーマンスの向上が期待できます。

しかし、事前準備されたクエリは解放されるまでメモリを使用し続けるため、メモリリークのリスクがあります。

`Server PreparedStatement`を使用する場合は`close`メソッドを使用して適切にクエリの解放を行う必要があります。

#### Client PreparedStatement

`Connection`の`clientPreparedStatement`メソッドを使用して`Client PreparedStatement`を構築します。

```scala 3
connection.use { conn =>
  for 
    statement <- conn.clientPreparedStatement("SELECT * FROM users WHERE id = ?")
    ...
  yield ...
}
```

#### Server PreparedStatement

`Connection`の`serverPreparedStatement`メソッドを使用して`Server PreparedStatement`を構築します。

```scala 3
connection.use { conn =>
  for 
    statement <- conn.serverPreparedStatement("SELECT * FROM users WHERE id = ?")
    ...
  yield ...
}
```

#### 読み取りクエリ

読み取り専用のSQLを実行する場合は`executeQuery`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値は`ResultSet`に格納されて戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for 
    statement <- conn.clientPreparedStatement("SELECT * FROM users WHERE id = ?") // or conn.serverPreparedStatement("SELECT * FROM users WHERE id = ?")
    _ <- statement.setLong(1, 1)
    result <- statement.executeQuery()
  yield result // ResultSetを使用した処理
}
```

動的なパラメーターを使用する場合は`setXXX`メソッドを使用してパラメーターを設定します。
`setXXX`メソッドは`Option`型を使用することもできます。`None`が渡された場合パラメーターにはNULLがセットされます。

`setXXX`メソッドはパラメーターのインデックスとパラメーターの値を指定します。

```scala mdoc:compile-only
statement.setLong(1, 1)
```

現在のバージョンでは以下のメソッドがサポートされています。

| メソッド            | 型                                     | 備考                                |
|-----------------|---------------------------------------|-----------------------------------|
| `setNull`       |                                       | パラメーターにNULLをセットします                |
| `setBoolean`    | `Boolean/Option[Boolean]`             |                                   |
| `setByte`       | `Byte/Option[Byte]`                   |                                   |
| `setShort`      | `Short/Option[Short]`                 |                                   |
| `setInt`        | `Int/Option[Int]`                     |                                   |
| `setLong`       | `Long/Option[Long]`                   |                                   |
| `setBigInt`     | `BigInt/Option[BigInt]`               |                                   |
| `setFloat`      | `Float/Option[Float]`                 |                                   |
| `setDouble`     | `Double/Option[Double]`               |                                   |
| `setBigDecimal` | `BigDecimal/Option[BigDecimal]`       |                                   |
| `setString`     | `String/Option[String]`               |                                   |
| `setBytes`      | `Array[Byte]/Option[Array[Byte]]`     |                                   |
| `setDate`       | `LocalDate/Option[LocalDate]`         | `java.sql`ではなく`java.time`を直接扱います。 |
| `setTime`       | `LocalTime/Option[LocalTime]`         | `java.sql`ではなく`java.time`を直接扱います。 |
| `setTimestamp`  | `LocalDateTime/Option[LocalDateTime]` | `java.sql`ではなく`java.time`を直接扱います。 |
| `setYear`       | `Year/Option[Year]`                   | `java.sql`ではなく`java.time`を直接扱います。 |

#### 書き込みクエリ

書き込みを行うSQLを実行する場合は`executeUpdate`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値は影響を受けた行数が戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for 
    statement <- conn.clientPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)") // or conn.serverPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)")
    _ <- statement.setString(1, "Alice")
    _ <- statement.setInt(2, 20)
    result <- statement.executeUpdate()
  yield result
}

```

#### AUTO_INCREMENTの値を取得

クエリ実行後にAUTO_INCREMENTの値を取得する場合は`getGeneratedKeys`メソッドを使用します。

クエリを実行した結果MySQLサーバーから返される値はAUTO_INCREMENTに生成された値が戻り値として返却されます。

```scala mdoc:compile-only
connection.use { conn =>
  for 
    statement <- conn.clientPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS) // or conn.serverPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)", Statement.RETURN_GENERATED_KEYS)
    _ <- statement.setString(1, "Alice")
    _ <- statement.setInt(2, 20)
    _ <- statement.executeUpdate()
    getGeneratedKeys <- statement.getGeneratedKeys()
  yield getGeneratedKeys
}
```

### ResultSet

`ResultSet`はクエリ実行後にMySQLサーバーから返された値を格納するためのAPIです。

SQLを実行して取得したレコードを`ResultSet`から取得するにはJDBCと同じように`next`メソッドと`getXXX`メソッドを使用して取得する方法と、ldbc独自の`decode`メソッドを使用する方法があります。

#### next/getXXX

`next`メソッドは次のレコードが存在する場合は`true`を返却し、次のレコードが存在しない場合は`false`を返却します。

`getXXX`メソッドはレコードから値を取得するためのAPIです。

`getXXX`メソッドは取得するカラムのインデックスを指定する方法とカラム名を指定する方法があります。

```scala mdoc:compile-only
import ldbc.mysql.syntax.*  // whileM拡張メソッドを有効化

connection.use { conn =>
  for 
    statement <- conn.clientPreparedStatement("SELECT `id`, `name`, `age` FROM users WHERE id = ?")
    _ <- statement.setLong(1, 1)
    resultSet <- statement.executeQuery()
    users <- resultSet.whileM[List, (Long, String, Int)] {
      for
        id   <- resultSet.getLong(1)
        name <- resultSet.getString("name")
        age  <- resultSet.getInt(3)
      yield (id, name, age)
    }
  yield users
}
```

## トランザクション

`Connection`を使用してトランザクションを実行するためには`setAutoCommit`メソッドと`commit`メソッド、`rollback`メソッドを組み合わせて使用します。

まず、`setAutoCommit`メソッドを使用してトランザクションの自動コミットを無効にします。

```scala mdoc:compile-only
conn.setAutoCommit(false)
```

何かしらの処理を行った後に`commit`メソッドを使用してトランザクションをコミットします。

```scala mdoc:compile-only
for
  statement <- conn.clientPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)")
  _ <- statement.setString(1, "Alice")
  _ <- statement.setInt(2, 20)
  _ <- conn.setAutoCommit(false)
  result <- statement.executeUpdate()
  _ <- conn.commit()
yield result
```
もしくは、`rollback`メソッドを使用してトランザクションをロールバックします。

```scala mdoc:compile-only
for
  statement <- conn.clientPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)")
  _ <- statement.setString(1, "Alice")
  _ <- statement.setInt(2, 20)
  _ <- conn.setAutoCommit(false)
  result <- statement.executeUpdate()
  _ <- conn.rollback()
yield result
```

`setAutoCommit`メソッドを使用してトランザクションの自動コミットを無効にした場合、コネクションのResourceを解放する際に自動的にロールバックが行われます。

### トランザクション分離レベル

ldbcではトランザクション分離レベルの設定を行うことができます。

トランザクション分離レベルは`setTransactionIsolation`メソッドを使用して設定を行います。

MySQLでは以下のトランザクション分離レベルがサポートされています。

- READ UNCOMMITTED
- READ COMMITTED
- REPEATABLE READ
- SERIALIZABLE

MySQLのトランザクション分離レベルについては[公式ドキュメント](https://dev.mysql.com/doc/refman/8.0/ja/innodb-transaction-isolation-levels.html)を参照してください。

```scala mdoc:compile-only
import ldbc.sql.Connection

conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
```

現在設定されているトランザクション分離レベルを取得するには`getTransactionIsolation`メソッドを使用します。

```scala mdoc:compile-only
for
  isolationLevel <- conn.getTransactionIsolation()
yield isolationLevel
```

### セーブポイント

より高度なトランザクション管理のために「Savepoint機能」を使用することができます。これにより、データベース操作中に特定のポイントをマークしておくことが可能になり、何か問題が発生した場合にも、そのポイントまでデータベースの状態を巻き戻すことができます。これは、複雑なデータベース操作や、長いトランザクションの中での安全なポイント設定を必要とする場合に特に役立ちます。

**特徴：**

- 柔軟なトランザクション管理：Savepointを使って、トランザクション内の任意の場所で「チェックポイント」を作成。必要に応じてそのポイントまで状態を戻すことができます。 
- エラー回復：エラーが発生した時、全てを最初からやり直すのではなく、最後の安全なSavepointまで戻ることで、時間の節約と効率の向上が見込めます。 
- 高度な制御：複数のSavepointを設定することで、より精密なトランザクション制御が可能に。開発者はより複雑なロジックやエラーハンドリングを簡単に実装できます。

この機能を活用することで、あなたのアプリケーションはより堅牢で信頼性の高いデータベース操作を実現できるようになります。

**セーブポイントの設定**

Savepointを設定するには、`setSavepoint`メソッドを使用します。このメソッドは、Savepointの名前を指定することができます。
Savepointの名前を指定しない場合、デフォルトの名前としてUUIDで生成された値が設定されます。

`getSavepointName`メソッドを使用して、設定されたSavepointの名前を取得することができます。

※ MySQLではデフォルトで自動コミットが有効になっているため、Savepointを使用する場合は自動コミットを無効にする必要があります。そうしないと全ての処理が都度コミットされてしまうため、Savepointを使用したトランザクションのロールバックを行うことができなくなるためです。

```scala mdoc:compile-only
for
  _ <- conn.setAutoCommit(false)
  savepoint <- conn.setSavepoint("savepoint1")
yield savepoint.getSavepointName()
```

**セーブポイントのロールバック**

Savepointを使用してトランザクションの一部をロールバックするには、`rollback`メソッドにSavepointを渡すことでロールバックを行います。
Savepointを使用して部分的にロールバックをした後、トランザクション全体をコミットするとそのSavepoint以降のトランザクションはコミットされません。

```scala mdoc:compile-only
for
  _ <- conn.setAutoCommit(false)
  savepoint <- conn.setSavepoint("savepoint1")
  _ <- conn.rollback(savepoint)
  _ <- conn.commit()
yield savepoint
```

**セーブポイントのリリース**

Savepointをリリースするには、`releaseSavepoint`メソッドにSavepointを渡すことでリリースを行います。
Savepointをリリースした後、トランザクション全体をコミットするとそのSavepoint以降のトランザクションはコミットされます。

```scala mdoc:compile-only
for
  _ <- conn.setAutoCommit(false)
  savepoint <- conn.setSavepoint("savepoint1")
  _ <- conn.releaseSavepoint(savepoint)
  _ <- conn.commit()
yield savepoint
```

## ユーティリティコマンド

MySQLにはいくつかのユーティリティコマンドがあります。([参照](https://dev.mysql.com/doc/dev/mysql-server/latest/page_protocol_command_phase_utility.html))

ldbcではこれらのコマンドを使用するためのAPIを提供しています。

| コマンド                   | 用途                                   | サポート |
|------------------------|--------------------------------------|------|
| `COM_QUIT`             | `クライアントが接続を閉じることをサーバーに要求していることを伝える。` | ✅    |
| `COM_INIT_DB`          | `接続のデフォルト・スキーマを変更する`                 | ✅    |
| `COM_STATISTICS`       | `内部ステータスの文字列を可読形式で取得する。`             | ✅    |
| `COM_DEBUG`            | `サーバーの標準出力にデバッグ情報をダンプする`             | ❌    |
| `COM_PING`             | `サーバーが生きているかチェックする`                  | ✅    |
| `COM_CHANGE_USER`      | `現在の接続のユーザーを変更する`                    | ✅    |
| `COM_RESET_CONNECTION` | `セッションの状態をリセットする`                    | ✅    |
| `COM_SET_OPTION`       | `現在の接続のオプションを設定する`                   | ✅    |

これらのユーティリティコマンドは、MySQL 固有の`LdbcConnection`が提供します。`ldbc.mysql.Connection`ファクトリは`Resource[F, LdbcConnection[F]]`を返すため、以下の例ではこの`connection`を使用します（`getStatistics`/`changeUser`/`resetServerState`などは`LdbcConnection`のメソッドです）。

```scala mdoc:silent:nest
import cats.effect.IO
import ldbc.mysql.Connection
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }
import ldbc.telemetry.Tracer

given Tracer[IO] = Tracer.noop[IO]

val connection = Connection[IO]("127.0.0.1", 3306, "ldbc", password = Some("password"), ssl = SSL.Trusted)
```

### COM QUIT

`COM_QUIT`はクライアントが接続を閉じることをサーバーに要求していることを伝えるためのコマンドです。

ldbcでは`Connection`の`close`メソッドを使用して接続を閉じることができます。
`close`メソッドを使用すると接続が閉じられるため、その後の処理で接続を使用することはできません。

※ `Connection`は`Resource`を使用してリソース管理を行います。そのため`close`メソッドを使用してリソースの解放を行う必要はありません。

```scala mdoc:compile-only
connection.use { conn =>
  conn.close()
}
```

### COM INIT DB

`COM_INIT_DB`は接続のデフォルト・スキーマを変更するためのコマンドです。

ldbcでは`Connection`の`setSchema`メソッドを使用してデフォルト・スキーマを変更することができます。

```scala mdoc:compile-only
connection.use { conn =>
  conn.setSchema("test")
}
```

### COM STATISTICS

`COM_STATISTICS`は内部ステータスの文字列を可読形式で取得するためのコマンドです。

ldbcでは`Connection`の`getStatistics`メソッドを使用して内部ステータスの文字列を取得することができます。

```scala mdoc:compile-only
connection.use { conn =>
  conn.getStatistics
}
```

取得できるステータスは以下のようになります。

- `uptime` : サーバーが起動してからの時間
- `threads` : 現在接続しているクライアントの数
- `questions` : サーバーが起動してからのクエリの数
- `slowQueries` : 遅いクエリの数
- `opens` : サーバーが起動してからのテーブルのオープン数
- `flushTables` : サーバーが起動してからのテーブルのフラッシュ数
- `openTables` : 現在オープンしているテーブルの数
- `queriesPerSecondAvg` : 秒間のクエリの平均数

### COM PING

`COM_PING`はサーバーが生きているかチェックするためのコマンドです。

ldbcでは`Connection`の`isValid`メソッドを使用してサーバーが生きているかチェックすることができます。
サーバーが生きている場合は`true`を返却し、生きていない場合は`false`を返却します。

```scala mdoc:compile-only
connection.use { conn =>
  conn.isValid(5)
}
```

### COM CHANGE USER

`COM_CHANGE_USER`は現在の接続のユーザーを変更するためのコマンドです。
また、以下の接続状態をリセットします。

- ユーザー変数 
- 一時テーブル 
- プリペアド・ステートメント 
- etc...

ldbcでは`Connection`の`changeUser`メソッドを使用してユーザーを変更することができます。

```scala mdoc:compile-only
connection.use { conn =>
  conn.changeUser("root", "password")
}
```

### COM RESET CONNECTION

`COM_RESET_CONNECTION`はセッションの状態をリセットするためのコマンドです。

`COM_RESET_CONNECTION`は`COM_CHANGE_USER`をより軽量化したもので、セッションの状態をクリーンアップする機能はほぼ同じだが、次のような機能がある

- 再認証を行わない（そのために余分なクライアント/サーバ交換を行わない）。
- 接続を閉じない。

ldbcでは`Connection`の`resetServerState`メソッドを使用してセッションの状態をリセットすることができます。

```scala mdoc:compile-only
connection.use { conn =>
  conn.resetServerState
}
```

## バッチコマンド

ldbcではバッチコマンドを使用して複数のクエリを一度に実行することができます。
バッチコマンドを使用することで、複数のクエリを一度に実行することができるため、ネットワークラウンドトリップの回数を減らすことができます。

バッチコマンドを使用するには`Statement`または`PreparedStatement`の`addBatch`メソッドを使用してクエリを追加し、`executeBatch`メソッドを使用してクエリを実行します。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Alice', 20)")
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Bob', 30)")
    result <- statement.executeBatch()
  yield result
}
```

上記の例では、`Alice`と`Bob`のデータを一度に追加することができます。
実行されるクエリは以下のようになります。

```sql
INSERT INTO users (name, age) VALUES ('Alice', 20);INSERT INTO users (name, age) VALUES ('Bob', 30);
```

バッチコマンド実行後の戻り値は、実行したクエリそれぞれの影響を受けた行数の配列となります。

上記の例では、`Alice`のデータは1行追加され、`Bob`のデータも1行追加されるため、戻り値は`List(1, 1)`となります。

バッチコマンドを実行した後は、今まで`addBatch`メソッドで追加したクエリがクリアされます。

手動でクリアする場合は`clearBatch`メソッドを使用してクリアを行います。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Alice', 20)")
    _ <- statement.clearBatch()
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Bob', 30)")
    _ <- statement.executeBatch()
  yield statement
}
```

上記の例では、`Alice`のデータは追加されませんが、`Bob`のデータは追加されます。

### StatementとPreparedStatementの違い

`Statement`と`PreparedStatement`ではバッチコマンドで実行されるクエリが異なる場合があります。

`Statement`を使用してINSERT文をバッチコマンドで実行した場合、複数のクエリが一度に実行されます。
しかし、`PreparedStatement`を使用してINSERT文をバッチコマンドで実行した場合、1つのクエリが実行されます。

例えば、以下のクエリをバッチコマンドで実行した場合、`Statement`を使用しているため、複数のクエリが一度に実行されます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.createStatement()
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Alice', 20)")
    _ <- statement.addBatch("INSERT INTO users (name, age) VALUES ('Bob', 30)")
    result <- statement.executeBatch()
  yield result
}

// 実行されるクエリ
// INSERT INTO users (name, age) VALUES ('Alice', 20);INSERT INTO users (name, age) VALUES ('Bob', 30);
```

しかし、以下のクエリをバッチコマンドで実行した場合、`PreparedStatement`を使用しているため、1つのクエリが実行されます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    statement <- conn.clientPreparedStatement("INSERT INTO users (name, age) VALUES (?, ?)")
    _ <- statement.setString(1, "Alice")
    _ <- statement.setInt(2, 20)
    _ <- statement.addBatch()
    _ <- statement.setString(1, "Bob")
    _ <- statement.setInt(2, 30)
    _ <- statement.addBatch()
    result <- statement.executeBatch()
  yield result
}

// 実行されるクエリ
// INSERT INTO users (name, age) VALUES ('Alice', 20), ('Bob', 30);
```

これは、`PreparedStatement`を使用している場合、クエリのパラメーターを設定した後に`addBatch`メソッドを使用することで、1つのクエリに複数のパラメーターを設定することができるためです。

## ストアドプロシージャの実行

ldbcではストアドプロシージャを実行するためのAPIを提供しています。

ストアドプロシージャを実行するには`Connection`の`prepareCall`メソッドを使用して`CallableStatement`を構築します。

※ 使用するストアドプロシージャは[公式](https://dev.mysql.com/doc/connector-j/en/connector-j-usagenotes-statements-callable.html)ドキュメント記載のものを使用しています。

```sql
CREATE PROCEDURE demoSp(IN inputParam VARCHAR(255), INOUT inOutParam INT)
BEGIN
    DECLARE z INT;
    SET z = inOutParam + 1;
    SET inOutParam = z;

    SELECT inputParam;

    SELECT CONCAT('zyxw', inputParam);
END
```

上記のストアドプロシージャを実行する場合は以下のようになります。

```scala mdoc:compile-only
connection.use { conn =>
  for
    callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
    _ <- callableStatement.setString(1, "abcdefg")
    _ <- callableStatement.setInt(2, 1)
    hasResult <- callableStatement.execute()
    values <- Monad[IO].whileM[List, Option[String]](callableStatement.getMoreResults()) {
      for
        resultSet <- callableStatement.getResultSet().flatMap {
          case Some(rs) => IO.pure(rs)
          case None     => IO.raiseError(new Exception("No result set"))
        }
        value <- resultSet.getString(1)
      yield Option(value)
    }
  yield values // List(Some("abcdefg"), Some("zyxwabcdefg"))
}
```

出力パラメータ（ストアド・プロシージャを作成したときにOUTまたはINOUTとして指定したパラメータ）の値を取得するには、JDBCでは、CallableStatementインターフェイスのさまざまな`registerOutputParameter()`メソッドを使用して、ステートメント実行前にパラメータを指定する必要がありますが、ldbcでは`setXXX`メソッドを使用してパラメータを設定することだけクエリ実行時にパラメーターの設定も行なってくれます。

ただし、ldbcでも`registerOutputParameter()`メソッドを使用してパラメータを指定することもできます。

```scala mdoc:compile-only
connection.use { conn =>
  for
    callableStatement <- conn.prepareCall("CALL demoSp(?, ?)")
    _ <- callableStatement.setString(1, "abcdefg")
    _ <- callableStatement.setInt(2, 1)
    _ <- callableStatement.registerOutParameter(2, ldbc.sql.Types.INTEGER)
    hasResult <- callableStatement.execute()
    value <- callableStatement.getInt(2)
  yield value // 2
}
```

※ `registerOutParameter`でOutパラメータを指定する場合、同じindex値を使用して`setXXX`メソッドでパラメータを設定していない場合サーバーには`Null`で値が設定されることに注意してください。
