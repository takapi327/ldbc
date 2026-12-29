GRANT ALL PRIVILEGES ON *.* TO ldbc;
CREATE USER 'ldbc_mysql_native_user'@'%' IDENTIFIED WITH mysql_native_password BY 'ldbc_mysql_native_password';
GRANT ALL PRIVILEGES ON *.* TO ldbc_mysql_native_user;
CREATE USER 'ldbc_sha256_user'@'%' IDENTIFIED WITH sha256_password BY 'ldbc_sha256_password';
GRANT ALL PRIVILEGES ON *.* TO ldbc_sha256_user;

-- Never logged in successfully, so caching_sha2_password always asks it for full authentication
CREATE USER 'ldbc_cold_sha2_user'@'%' IDENTIFIED WITH caching_sha2_password BY 'ldbc_cold_sha2_password';

-- Create user requesting SSL connection
CREATE USER 'ldbc_ssl_user'@'%' IDENTIFIED BY 'securepassword' REQUIRE SSL;
GRANT ALL PRIVILEGES ON *.* TO 'ldbc_ssl_user'@'%';

-- Create user requiring a client certificate signed by the CA in database/ssl
CREATE USER 'ldbc_x509_user'@'%' IDENTIFIED BY 'x509password' REQUIRE X509;
GRANT ALL PRIVILEGES ON *.* TO 'ldbc_x509_user'@'%';
