package dev.sumin.skeleton.common

/**
 * **쓰기가 있는 GET** 의 표시 — `skeleton.persistence-jdbc.isolation.read-only-get=true` 면 GET/HEAD 는 읽기 전용 트랜잭션 안에서 도는데,
 * 이 표시가 붙은 핸들러(또는 컨트롤러)는 빠진다. 꺼져 있으면 아무 효과가 없다.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class WithoutReadOnlyGet
