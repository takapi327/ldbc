{%
  laika.title = "Q: What is the difference between a Java connector and a Scala connector?"
  laika.metadata.language = en
%}

# Q: What is the difference between a Java connector and a Scala connector?

## A: While both Java connector (jdbc-connector) and Scala connector (ldbc-mysql) provide database connectivity, they differ in the following aspects:

### A: Java Connector (jdbc-connector)
The Java connector uses traditional JDBC API to connect to databases.  
- Depends on JDBC drivers (e.g., `mysql-connector-j` for MySQL) and requires low-level configuration.  
- Connection establishment, query execution, and result retrieval are implemented using traditional procedural APIs.  

```scala
import com.mysql.cj.jdbc.MysqlDataSource
import cats.effect.IO
import ldbc.dsl.DBIO

// Example of datasource configuration and JDBC connector usage
val ds = new com.mysql.cj.jdbc.MysqlDataSource()
ds.setServerName("127.0.0.1")
ds.setPortNumber(13306)
ds.setDatabaseName("world")
ds.setUser("ldbc")
ds.setPassword("password")

val connector = Connector.fromDataSource[IO](ds, ExecutionContexts.synchronous)

DBIO.pure(()).commit(connector)
```

### A: Scala Connector (ldbc-mysql)
The Scala connector manages database connections leveraging type safety and functional programming.  
- Uses Cats Effect's `Resource` and `IO` for safe connection acquisition and release.  
- Enables intuitive data manipulation when combined with DSL and query builders.  
- Additionally, ldbc-mysql works not only on JVM but also on non-JVM platforms like Scala.js and Scala Native.  
  This makes database connectivity easily achievable in cross-platform development environments.

```scala
import cats.effect.IO
import ldbc.mysql.*
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }
import ldbc.dsl.DBIO

// Example of creating a connection using ldbc-mysql (JVM, Scala.js, Scala Native compatible)
val datasource = MySQLDataSource
  .build[IO]("127.0.0.1", 3306, "ldbc")
  .setPassword("password")
  .setDatabase("ldbc")
  .setSSL(SSL.Trusted)

val connector = Connector.fromDataSource(datasource)

DBIO.pure(()).commit(connector)
```

### A: Key Differences
- **API Design Philosophy**:  
  While Java connector uses traditional procedural JDBC API as is, Scala connector is based on functional programming, achieving type-safe and declarative connection management.
- **Error Handling and Resource Management**:  
  Scala connector uses Cats Effect's `Resource` and `IO` for safe connection acquisition and release, enabling concise error handling.
- **Integration**:  
  Scala connector seamlessly integrates with ldbc DSL and query builders, providing a unified type-safe API from query definition to execution.

## References
- [Connection](/en/tutorial/Connection.md)  
- [What is ldbc?](/en/qa/What-is-ldbc.md)
