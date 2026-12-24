package dev.sumin.skeleton.persistence.testing

import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import dev.sumin.skeleton.persistence.mysql.MySqlSqlDialect
import javax.sql.DataSource
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.jdbc.datasource.DriverManagerDataSource

/** 스프링 없이 저장소를 바로 부르는 DB 시험용: JVM 하나에 데이터베이스 하나 (컨테이너는 [SharedMySql]). db-postgresql 에 같은 이름의 짝이 있다. */
object DbTestDatabase {
    const val vendor = "mysql"
    val dialect: SqlDialect = MySqlSqlDialect()
    private val database: JdbcConnectionDetails by lazy { SharedMySql.newDatabase() }
    fun dataSource(): DataSource = DriverManagerDataSource(
        database.jdbcUrl + "?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&preserveInstants=false",
        database.username!!,
        database.password!!,
    )
}
