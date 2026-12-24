package dev.sumin.skeleton.moderation

/**
 * 대상의 상태(가림 · 풀림)가 바뀌는 순간을 **같은 트랜잭션에서** 듣는다 - 글을 들고 있는 모듈이 자기 상태를 곧바로 맞추는 자리다.
 * 던지면 신고 · 운영자 처리도 함께 롤백된다. 밖으로 나가는 일(알림 · 외부 호출)은 여기서 하지 말고 [ModerationTasks] 의 일로 한다.
 * 자기 종류(`target.kind`)가 아니면 무시한다. 같은 상태로 여러 번 불려도 된다(멱등으로 만든다).
 */
fun interface ModerationListener {
    fun changed(target: ModerationTarget)
}
