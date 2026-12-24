package dev.sumin.skeleton.notification.jdbc

import dev.sumin.skeleton.persistence.testing.DbTestDatabase
import kotlin.test.assertContains
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate

/** 알림이 많이 쌓인 사람도 목록 한 쪽을 정렬 없이 색인 순서로 읽는다 (JdbcNotificationInboxRepository.findByRecipient 와 같은 문장) */
class NotificationInboxIndexPlanTest {
    private val jdbc = JdbcTemplate(
        DbTestDatabase.dataSource().also {
            Flyway.configure().dataSource(it).locations("classpath:db/migration/${DbTestDatabase.vendor}").load().migrate()
        },
    )

    @Test
    fun `the inbox page is read in index order`() {
        jdbc.execute(
            """insert into notification_inbox (recipient_id, event_id, topic, type, severity, payload_json, recipient_ids_json, event_created_at, read_at, created_at, updated_at)
               select 'plan-' || (n % 200), 'plan-' || n, 'notice', 'created', 'INFO', '{}', '[]', now() - n * interval '1 minute',
                      case when n % 3 = 0 then null else now() end, now(), now()
               from generate_series(1, 20000) n""",
        )
        jdbc.execute("analyze notification_inbox")

        val plan = jdbc.queryForList(
            "explain select * from notification_inbox where recipient_id = 'plan-1' order by event_created_at desc, event_id desc limit 20 offset 0",
            String::class.java,
        ).joinToString("\n")

        assertContains(plan, "idx_notification_inbox_recipient_created")
        jdbc.update("delete from notification_inbox where event_id like 'plan-%'")
    }
}
