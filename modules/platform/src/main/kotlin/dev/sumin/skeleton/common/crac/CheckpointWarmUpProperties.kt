package dev.sumin.skeleton.common.crac

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * CRaC 체크포인트 직전 예열(기본 꺼짐 — 아무것도 선언하지 않으면 아무 일도 하지 않는다). `org.crac` 이 클래스패스에 있을 때만(`-Pcrac` 빌드) 쓰인다.
 */
@ConfigurationProperties("skeleton.crac.warm-up")
data class CheckpointWarmUpProperties(
    /** 체크포인트 직전에 MockMvc 로 방문할 공개 GET 경로(쿼리 포함 가능). 읽기 전용이고 로그인이 필요 없는 경로만 — 예열로 채워진 상태는 이미지에 굳어 모든 인스턴스가 물려받는다 */
    val paths: List<String> = emptyList(),
    /** 경로 목록을 도는 횟수 */
    val rounds: Int = 3,
    /** 소켓 없이 메모리에서 TLS 핸드셰이크를 한 번 해 JSSE 클래스를 올려 둔다 — 복원 뒤 첫 아웃바운드 HTTPS 가 빨라진다 */
    val tlsHandshake: Boolean = false,
) {
    val enabled: Boolean get() = paths.isNotEmpty() || tlsHandshake
}
