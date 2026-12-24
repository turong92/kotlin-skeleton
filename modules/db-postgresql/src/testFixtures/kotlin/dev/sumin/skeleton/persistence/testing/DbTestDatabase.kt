package dev.sumin.skeleton.persistence.testing

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.postgresql.PostgresSqlDialect
import javax.sql.DataSource
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.jdbc.datasource.DriverManagerDataSource

/** 스프링 없이 저장소를 바로 부르는 DB 시험용: JVM 하나에 데이터베이스 하나 (컨테이너는 [SharedPostgres]). db-mysql 에 같은 이름의 짝이 있다. */
object DbTestDatabase {
    const val vendor = "postgresql"
    val dialect: SqlDialect = PostgresSqlDialect()
    private val database: JdbcConnectionDetails by lazy { SharedPostgres.newDatabase() }
    fun dataSource(): DataSource = DriverManagerDataSource(database.jdbcUrl, database.username!!, database.password!!)
}
