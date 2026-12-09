package dev.sumin.skeleton.storage.s3

/**
 * 처음 쓸 때 한 번만 만드는 자원(스레드 안전). 만들어진 것만 [close] 가 닫는다 — 안 쓴 것을 닫으려고 만들지 않는다.
 * S3 SDK 클라이언트 · 서명기를 기동 때가 아니라 첫 호출로 미뤄 콜드스타트를 줄인다.
 */
internal class LazyResource<T : AutoCloseable>(factory: () -> T) : AutoCloseable {
    private val value = lazy(LazyThreadSafetyMode.SYNCHRONIZED, factory)

    fun get(): T = value.value

    fun isCreated(): Boolean = value.isInitialized()

    override fun close() {
        if (value.isInitialized()) value.value.close()
    }
}
