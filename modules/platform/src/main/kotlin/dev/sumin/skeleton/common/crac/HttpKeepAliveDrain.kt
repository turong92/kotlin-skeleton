package dev.sumin.skeleton.common.crac

import java.time.Duration

/**
 * CRaC 체크포인트는 열린 소켓이 있으면 거부한다. 예열 중 앱 코드가 JDK 의 `HttpURLConnection` 으로 나가면(메타데이터 서버 · 토큰 호출 등)
 * JDK 가 그 연결을 keep-alive 로 쥔다(`sun.net.www.http.KeepAliveCache`).
 *
 * `-Dhttp.keepAlive=false` 로 끄지 않는다: 그 속성은 JDK 가 처음 쓸 때 static 으로 읽어 스냅샷에 굳으므로 복원한 서비스도 keep-alive 없이 돌아
 * 호출마다 새 TCP · TLS 를 연다. 대신 유휴 연결을 JDK 가 스스로 닫을 때까지 기다린다 — 닫으면 정리 스레드(`Keep-Alive-Timer`)가 끝난다.
 * 스레드 이름은 JDK 내부 이름이다(Zulu 25 에서 확인). 이름이 바뀌면 기다리지 않고 true 를 돌려주고, 열린 소켓은 체크포인트가 스스로 거절한다.
 */
internal object HttpKeepAliveDrain {
    private const val TIMER_THREAD = "Keep-Alive-Timer"
    private const val POLL_MILLIS = 100L

    /** 정리 스레드가 사라지면(= 쥔 연결이 없으면) true, [limit] 안에 안 사라지면 false. 스레드가 인터럽트되면 false. */
    fun awaitIdle(limit: Duration): Boolean {
        val deadline = System.nanoTime() + limit.toNanos()
        while (timerAlive()) {
            if (System.nanoTime() >= deadline) return false
            try {
                Thread.sleep(POLL_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return true
    }

    private fun timerAlive() = Thread.getAllStackTraces().keys.any { it.name == TIMER_THREAD && it.isAlive }
}
