package dev.sumin.skeleton.moderation

import dev.sumin.skeleton.common.erasure.AccountErasureListener
import dev.sumin.skeleton.common.erasure.ErasureRequest

/** 탈퇴 - 그 계정이 낸 신고에서 계정 id 를 끊는다. 신고 자체는 남아 쌓인 수와 숨김이 그대로다 (멱등) */
class ModerationErasure(private val store: ModerationStore) : AccountErasureListener {
    override val name = "moderation"

    override fun erase(request: ErasureRequest) = store.anonymizeReporter(request.accountId, request.tombstone)
}
