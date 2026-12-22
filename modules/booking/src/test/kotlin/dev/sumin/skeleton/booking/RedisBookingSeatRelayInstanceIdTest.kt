package dev.sumin.skeleton.booking

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertNotEquals
import org.mockito.ArgumentCaptor
import org.mockito.Mockito
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.listener.RedisMessageListenerContainer

/**
 * 인스턴스 id 는 자기가 보낸 메시지를 버리는 열쇠다. CRaC 체크포인트에 굳으면 복원한 인스턴스들이 서로의 자리 사건을 자기 것으로 알고 버린다.
 * 체크포인트 때 스프링이 멈췄다 복원 뒤 다시 시작하는 곳이 `start()` 다.
 */
class RedisBookingSeatRelayInstanceIdTest {
    @Test
    fun `a restart publishes under a new instance id`() {
        val redis = Mockito.mock(StringRedisTemplate::class.java)
        val relay = RedisBookingSeatRelay(redis, Mockito.mock(RedisMessageListenerContainer::class.java), "seats", retryEvery = Duration.ofMillis(10))
        val change = SeatChange("s1", SeatState.OPEN, null, 1)

        relay.start()
        relay.publish("p1", listOf(change))
        relay.stop()
        relay.start()
        relay.publish("p1", listOf(change))

        val messages = ArgumentCaptor.forClass(Any::class.java)
        Mockito.verify(redis, Mockito.timeout(2000).times(2)).convertAndSend(Mockito.eq("seats") ?: "seats", messages.capture() ?: "")
        relay.destroy()
        val (first, second) = messages.allValues.map { RedisBookingSeatRelay.decode(it as String).origin }
        assertNotEquals(first, second)
    }
}
