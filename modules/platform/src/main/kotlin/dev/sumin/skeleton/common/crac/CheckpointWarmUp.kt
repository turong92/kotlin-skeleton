package dev.sumin.skeleton.common.crac

import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLParameters
import javax.net.ssl.TrustManagerFactory
import org.slf4j.LoggerFactory
import org.springframework.context.ApplicationContext
import org.springframework.util.ClassUtils
import org.springframework.web.context.WebApplicationContext

/**
 * CRaC 체크포인트 직전 예열 — 체크포인트 전에 한 번도 안 돈 코드 경로는 복원 뒤 첫 호출이 느리다(클래스 로딩 · 정적 초기화 · 인터프리터 실행).
 * 그 경로를 체크포인트 전에 한 번 돌려 둔다(이 스켈레톤으로 만든 다른 앱의 실측: 콜드 첫 요청 1.45s → 0.7s 대). 읽기만 한다 — 굳은 이미지는 모든 인스턴스가 물려받는다.
 *
 * - 공개 GET: 앱 자신의 필터 체인 · MVC · Jackson · DB 를 MockMvc 로 돈다(웹 서버는 이때 아직 열리지 않았고, 열린 소켓은 체크포인트를 막는다). spring-test 가 없으면 이 단계만 건너뛴다.
 * - TLS: 소켓 없이 메모리에서 두 엔진이 핸드셰이크를 끝까지 해 JSSE 의 암호 · 인증서 클래스를 올린다.
 * - 끝으로 예열이 JDK keep-alive 로 연 연결이 닫힐 때까지 기다린다([HttpKeepAliveDrain]).
 *
 * 단계 하나가 Exception 으로 실패하면 체크포인트는 막지 않는다 — 첫 요청이 느릴 뿐 틀리지 않는다. 클래스 초기화 실패 · 메모리 부족(Error)은 삼키지 않고 체크포인트 빌드를 실패시킨다.
 *
 * 규칙: 예열이 도는 경로에 메모리 캐시 · 비밀을 읽는 lazy 를 두지 않는다 — 예열 중 채워진 것은 이미지에 굳는다. `/health` 는 넣지 않는다: 체크포인트 때 readiness 가 아직 REFUSING_TRAFFIC 이라 503 이다.
 */
object CheckpointWarmUp {
    private val log = LoggerFactory.getLogger(CheckpointWarmUp::class.java)

    /** 선언한 것이 없으면 아무 일도 하지 않는다 */
    fun beforeCheckpoint(context: ApplicationContext, properties: CheckpointWarmUpProperties, drainLimit: Duration = Duration.ofSeconds(60)) {
        if (!properties.enabled) return
        if (properties.tlsHandshake) step("tls") { check(tlsHandshake()) { "the in-memory TLS handshake did not finish" } }
        if (properties.paths.isNotEmpty()) {
            if (context is WebApplicationContext && ClassUtils.isPresent("org.springframework.test.web.servlet.MockMvc", context.classLoader)) {
                step("mvc") {
                    MockMvcVisits.run(context, properties.paths, properties.rounds).filter { it.status != 200 }.forEach { log.warn("checkpoint warm-up: {} answered {}", it.path, it.status) }
                }
            } else {
                log.warn("checkpoint warm-up: mvc skipped (spring-test is not on the runtime classpath — build with -Pcrac)")
            }
        }
        if (!HttpKeepAliveDrain.awaitIdle(drainLimit)) {
            log.warn("checkpoint: keep-alive connections are still open after {}s; the checkpoint will refuse them", drainLimit.seconds)
        }
    }

    /** 소켓 없이 메모리에서 TLS 핸드셰이크를 끝까지 한다. 쓰고 버리는 키를 keytool 로 만들어 서버 쪽에 쓴다. 끝나면 true */
    internal fun tlsHandshake(): Boolean {
        val dir = Files.createTempDirectory("tls-warm-up").toFile()
        try {
            val password = "warm-up".toCharArray()
            val store = File(dir, "key.p12")
            val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
            val made = ProcessBuilder(
                keytool, "-genkeypair", "-alias", "warm", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=localhost", "-ext", "san=dns:localhost",
                "-validity", "1", "-storetype", "PKCS12", "-keystore", store.path, "-storepass", String(password),
            ).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            if (!made.waitFor(60, TimeUnit.SECONDS)) made.destroyForcibly().waitFor()
            check(!made.isAlive && made.exitValue() == 0) { "keytool did not make the throwaway key" }
            val keys = KeyStore.getInstance("PKCS12").apply { store.inputStream().use { load(it, password) } }
            val keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, password) }.keyManagers
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }.trustManagers
            SSLContext.getDefault()
            val server = SSLContext.getInstance("TLS").apply { init(keyManagers, null, null) }.createSSLEngine().apply { useClientMode = false }
            val client = SSLContext.getInstance("TLS").apply { init(null, trust, null) }.createSSLEngine("localhost", 443).apply {
                useClientMode = true
                sslParameters = SSLParameters().also { it.endpointIdentificationAlgorithm = "HTTPS" }
            }
            return handshake(client, server)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun handshake(client: SSLEngine, server: SSLEngine): Boolean {
        val app = ByteBuffer.allocate(1 shl 15)
        val toServer = ByteBuffer.allocate(1 shl 16)
        val toClient = ByteBuffer.allocate(1 shl 16)
        val finished = BooleanArray(2)
        client.beginHandshake()
        server.beginHandshake()
        repeat(200) {
            finished[0] = step(client, app, wrapOut = toServer, unwrapIn = toClient) || finished[0]
            finished[1] = step(server, app, wrapOut = toClient, unwrapIn = toServer) || finished[1]
            if (finished[0] && finished[1]) return true
        }
        return false
    }

    /** 한 걸음. 이 걸음에서 핸드셰이크가 끝났으면 true */
    private fun step(engine: SSLEngine, app: ByteBuffer, wrapOut: ByteBuffer, unwrapIn: ByteBuffer): Boolean {
        val result: SSLEngineResult? = when (engine.handshakeStatus) {
            SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                while (true) (engine.delegatedTask ?: break).run()
                null
            }
            SSLEngineResult.HandshakeStatus.NEED_WRAP -> engine.wrap(ByteBuffer.allocate(0), wrapOut)
            SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                unwrapIn.flip()
                try {
                    engine.unwrap(unwrapIn, app.also { it.clear() })
                } finally {
                    unwrapIn.compact()
                }
            }
            else -> null
        }
        return result?.handshakeStatus == SSLEngineResult.HandshakeStatus.FINISHED
    }

    private fun step(name: String, block: () -> Unit) {
        val start = System.nanoTime()
        try {
            block()
            log.info("checkpoint warm-up {}: {}ms", name, (System.nanoTime() - start) / 1_000_000)
        } catch (ex: Exception) {
            rethrowFatal(ex)   // 원인 사슬에 LinkageError · VirtualMachineError 가 있으면 삼키지 않는다 — 초기화에 실패한 클래스가 이미지에 굳으면 복원한 모든 인스턴스가 NoClassDefFoundError 를 낸다
            log.warn("checkpoint warm-up {} failed, the first request pays for it", name, ex)
        }
    }
}

/** 원인 사슬(예: DispatcherServlet 이 핸들러의 Throwable 을 ServletException 으로 감싼 것)에서 초기화 실패 · 메모리 부족을 찾아 다시 던진다 */
internal fun rethrowFatal(thrown: Throwable?) {
    generateSequence(thrown) { it.cause?.takeIf { cause -> cause !== it } }.take(20).forEach { if (it is LinkageError || it is VirtualMachineError) throw it }
}
