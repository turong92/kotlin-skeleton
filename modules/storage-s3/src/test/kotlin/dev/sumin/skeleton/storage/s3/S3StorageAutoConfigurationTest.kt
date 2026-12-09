package dev.sumin.skeleton.storage.s3

import dev.sumin.skeleton.crypto.AesGcmKey
import dev.sumin.skeleton.crypto.AesGcmTextEncryptor
import dev.sumin.skeleton.crypto.OpaqueUrlTokenCodec
import dev.sumin.skeleton.common.project.ProjectAutoConfiguration
import dev.sumin.skeleton.common.project.ProjectContext
import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.storage.ObjectKey
import dev.sumin.skeleton.storage.PresignedDownloadRequest
import kotlin.test.assertFailsWith
import dev.sumin.skeleton.storage.PresignedStorage
import dev.sumin.skeleton.storage.StoragePublicUrlResolver
import java.net.URI
import java.time.Duration
import java.util.Base64
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest

class S3StorageAutoConfigurationTest {
    private val contextRunner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(S3StorageAutoConfiguration::class.java, S3OpaquePublicUrlAutoConfiguration::class.java))

    @Test
    fun `does not create s3 beans when disabled`() {
        contextRunner
            .withPropertyValues("skeleton.storage-s3.enabled=false")
            .run { context ->
                assertTrue(context.getBeansOfType(S3Client::class.java).isEmpty())
                assertTrue(context.getBeansOfType(S3Presigner::class.java).isEmpty())
                assertTrue(context.getBeansOfType(PresignedStorage::class.java).isEmpty())
            }
    }

    @Test
    fun `creates s3 client presigner and storage service when bucket is configured`() {
        contextRunner
            .withPropertyValues(
                "skeleton.storage-s3.bucket=app-uploads",
                "skeleton.storage-s3.region=us-east-1",
                "skeleton.storage-s3.public-url.base-url=https://cdn.example.com/uploads",
            )
            .run { context ->
                assertThat(context).hasSingleBean(S3StorageProperties::class.java)
                assertThat(context).hasSingleBean(S3Client::class.java)
                assertThat(context).hasSingleBean(S3Presigner::class.java)
                assertThat(context).hasSingleBean(PresignedStorage::class.java)
                assertThat(context).hasSingleBean(StoragePublicUrlResolver::class.java)

                val resolver = context.getBean(StoragePublicUrlResolver::class.java)
                assertEquals(
                    URI.create("https://cdn.example.com/uploads/images/cat.png"),
                    resolver.publicUrl(ObjectKey("images/cat.png")),
                )
            }
    }

    @Test
    fun `creates opaque public url resolver when strategy is opaque`() {
        val codec = opaqueTokenCodec()

        contextRunner
            .withBean(OpaqueUrlTokenCodec::class.java, Supplier { codec })
            .withPropertyValues(
                "skeleton.storage-s3.bucket=app-uploads",
                "skeleton.storage-s3.region=us-east-1",
                "skeleton.storage-s3.public-url.base-url=https://cdn.example.com",
                "skeleton.storage-s3.public-url.strategy=opaque",
                "skeleton.storage-s3.public-url.token-path-prefix=/c",
            )
            .run { context ->
                val resolver = context.getBean(StoragePublicUrlResolver::class.java)
                val url = assertNotNull(resolver.publicUrl(ObjectKey("images/cat.png")))

                assertTrue(url.toString().startsWith("https://cdn.example.com/c/"))
                assertTrue(url.path.removePrefix("/c/").none { it == '/' || it == '+' || it == '=' })

                val payload = codec.decode(url.path.removePrefix("/c/"), expectedPurpose = "storage-public-url")
                assertEquals("images/cat.png", payload.value)
                assertEquals("s3", payload.metadata["provider"])
            }
    }

    @Test
    fun `does not create storage service without bucket`() {
        contextRunner
            .withPropertyValues("skeleton.storage-s3.region=us-east-1")
            .run { context ->
                assertThat(context).hasSingleBean(S3Client::class.java)
                assertThat(context).hasSingleBean(S3Presigner::class.java)
                assertTrue(context.getBeansOfType(PresignedStorage::class.java).isEmpty())
            }
    }

    @Test
    fun `backs off custom public url resolver`() {
        val resolver = StoragePublicUrlResolver { URI.create("https://assets.example.test/${it.value}") }

        contextRunner
            .withBean(StoragePublicUrlResolver::class.java, Supplier { resolver })
            .withPropertyValues(
                "skeleton.storage-s3.bucket=app-uploads",
                "skeleton.storage-s3.public-url.base-url=https://cdn.example.com/uploads",
            )
            .run { context ->
                assertThat(context.getBean(StoragePublicUrlResolver::class.java)).isSameAs(resolver)
                assertNull(context.getBean(S3StorageProperties::class.java).endpointOverride)
            }
    }

    private fun opaqueTokenCodec(): OpaqueUrlTokenCodec =
        OpaqueUrlTokenCodec(
            AesGcmTextEncryptor(
                primaryKeyId = "local",
                keys = mapOf("local" to AesGcmKey.fromBase64(key(1))),
            ),
        )

    private fun key(seed: Int): String {
        val bytes = ByteArray(32) { index -> (seed + index).toByte() }
        return Base64.getEncoder().encodeToString(bytes)
    }

    @Test
    fun `static key pair credentials and region auto work for R2 style endpoints`() {
        contextRunner
            .withPropertyValues(
                "skeleton.storage-s3.bucket=acme",
                "skeleton.storage-s3.region=auto",
                "skeleton.storage-s3.endpoint-override=https://account.r2.cloudflarestorage.com",
                "skeleton.storage-s3.path-style-access-enabled=true",
                "skeleton.storage-s3.credentials.access-key-id=r2-key",
                "skeleton.storage-s3.credentials.secret-access-key=r2-secret",
            )
            .run { context ->
                assertThat(context).hasSingleBean(S3Client::class.java)
                val client = context.getBean(S3Client::class.java)
                assertEquals("auto", client.serviceClientConfiguration().region().id())
                val identity = client.serviceClientConfiguration().credentialsProvider().resolveIdentity().join()
                assertEquals("r2-key", identity.accessKeyId())
            }
    }

    @Test
    fun `presign urls use the presign endpoint override when set`() {
        // 로컬 compose: 서버는 http://s3:8333 으로 붙고, 브라우저에 주는 URL 은 http://localhost:8333 이어야 한다
        contextRunner
            .withPropertyValues(
                "skeleton.storage-s3.bucket=b",
                "skeleton.storage-s3.region=us-east-1",
                "skeleton.storage-s3.endpoint-override=http://s3:8333",
                "skeleton.storage-s3.presign.endpoint-override=http://localhost:8333",
                "skeleton.storage-s3.path-style-access-enabled=true",
                "skeleton.storage-s3.credentials.access-key-id=k",
                "skeleton.storage-s3.credentials.secret-access-key=s",
            )
            .run { context ->
                val url = presignGet(context.getBean(S3Presigner::class.java))
                assertEquals("localhost", url.host)
                assertEquals(8333, url.port)
                assertTrue(url.path.startsWith("/b/"), url.toString())
                assertTrue(url.query.contains("X-Amz-Signature="), url.toString())
                assertEquals(URI.create("http://s3:8333"), context.getBean(S3StorageProperties::class.java).endpointOverride)
            }
    }

    @Test
    fun `presign urls fall back to the client endpoint override when presign override is unset`() {
        contextRunner
            .withPropertyValues(
                "skeleton.storage-s3.bucket=b",
                "skeleton.storage-s3.region=us-east-1",
                "skeleton.storage-s3.endpoint-override=http://s3:8333",
                "skeleton.storage-s3.path-style-access-enabled=true",
                "skeleton.storage-s3.credentials.access-key-id=k",
                "skeleton.storage-s3.credentials.secret-access-key=s",
            )
            .run { context ->
                val url = presignGet(context.getBean(S3Presigner::class.java))
                assertEquals("s3", url.host)
                assertEquals(8333, url.port)
            }
    }

    private fun presignGet(presigner: S3Presigner): java.net.URL =
        presigner.presignGetObject(
            GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(1))
                .getObjectRequest { it.bucket("b").key("k.txt") }
                .build(),
        ).url()

    @Test
    fun `half-specified key pair fails fast`() {
        contextRunner
            .withPropertyValues("skeleton.storage-s3.bucket=b", "skeleton.storage-s3.credentials.access-key-id=only-key")
            .run { context -> assertTrue(failureMessages(context).any { "access-key-id and secret-access-key must be set together" in it }, failureMessages(context).toString()) }
    }

    @Test
    fun `half-specified key pair fails fast even without a bucket`() {
        contextRunner
            .withPropertyValues("skeleton.storage-s3.credentials.secret-access-key=only-secret")
            .run { context -> assertTrue(failureMessages(context).any { "access-key-id and secret-access-key must be set together" in it }, failureMessages(context).toString()) }
    }

    @Test
    fun `sdk client and presigner are not built at startup, only on first use`() {
        contextRunner
            .withPropertyValues(
                "skeleton.storage-s3.bucket=b",
                "skeleton.storage-s3.region=us-east-1",
                "skeleton.storage-s3.credentials.access-key-id=k",
                "skeleton.storage-s3.credentials.secret-access-key=s",
            )
            .run { context ->
                assertThat(context).hasNotFailed()
                assertFalse(context.beanFactory.containsSingleton("s3Client"), "client built at startup")
                assertFalse(context.beanFactory.containsSingleton("s3Presigner"), "presigner built at startup")

                context.getBean(PresignedStorage::class.java).presignDownload(PresignedDownloadRequest(ObjectKey("k.txt")))
                assertTrue(context.beanFactory.containsSingleton("s3Presigner"), "presigner not built on first presign")
                assertFalse(context.beanFactory.containsSingleton("s3Client"), "client built by a presign-only call")

                context.getBean(S3Client::class.java)
                assertTrue(context.beanFactory.containsSingleton("s3Client"))
            }
    }

    @Test
    fun `project mode - a half-specified key pair of one project stops the start naming it`() {
        projectRunner.withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a",
            "skeleton.projects.a.config.storage-s3.credentials.access-key-id=",
        ).run { ctx ->
            assertTrue(failureMessages(ctx).any { "'a'" in it && "access-key-id and secret-access-key" in it }, failureMessages(ctx).toString())
        }
    }

    private val projectRunner = ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(ProjectAutoConfiguration::class.java, S3StorageAutoConfiguration::class.java))
        .withPropertyValues(
            "skeleton.projects.a.hosts=a.test", "skeleton.projects.a.schema=pa",
            "skeleton.projects.b.hosts=b.test", "skeleton.projects.b.schema=pb",
            "skeleton.storage-s3.region=us-east-1",
            "skeleton.storage-s3.credentials.access-key-id=ak", "skeleton.storage-s3.credentials.secret-access-key=sk",
        )

    private fun failureMessages(ctx: org.springframework.context.ApplicationContext): List<String> =
        generateSequence<Throwable>((ctx as org.springframework.boot.test.context.assertj.AssertableApplicationContext).startupFailure) { it.cause }.mapNotNull { it.message }.toList()

    @Test
    fun `project mode - each project presigns against its own bucket`() {
        projectRunner.withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a",
            "skeleton.projects.b.config.storage-s3.bucket=bucket-b",
        ).run { ctx ->
            val storage = ctx.getBean(PresignedStorage::class.java)
            val (a, b) = ctx.getBean(ProjectRegistry::class.java).projects
            fun url(p: dev.sumin.skeleton.common.project.Project) = ProjectContext.runIn(p) { storage.presignDownload(PresignedDownloadRequest(ObjectKey("k/x.png"))).url.toString() }
            assertTrue("bucket-a" in url(a) && "bucket-b" !in url(a), url(a))
            assertTrue("bucket-b" in url(b) && "bucket-a" !in url(b), url(b))
        }
    }

    @Test
    fun `project mode - two projects in one bucket need their own key prefix, and the prefix stays out of the keys the app sees`() {
        val shared = arrayOf("skeleton.projects.a.config.storage-s3.bucket=shared", "skeleton.projects.b.config.storage-s3.bucket=shared")
        projectRunner.withPropertyValues(*shared).run { ctx ->
            assertTrue(failureMessages(ctx).any { "'a'" in it && "'b'" in it && "shared" in it && "key-prefix" in it }, failureMessages(ctx).toString())
        }
        projectRunner.withPropertyValues(*shared, "skeleton.projects.a.config.storage-s3.key-prefix=proj-a", "skeleton.projects.b.config.storage-s3.key-prefix=proj-b").run { ctx ->
            val storage = ctx.getBean(PresignedStorage::class.java)
            val (a, b) = ctx.getBean(ProjectRegistry::class.java).projects
            val presigned = ProjectContext.runIn(a) { storage.presignDownload(PresignedDownloadRequest(ObjectKey("k/x.png"))) }
            assertEquals("k/x.png", presigned.key.value)
            assertTrue("/proj-a/k/x.png" in presigned.url.toString(), presigned.url.toString())
            assertTrue("/proj-b/k/x.png" in ProjectContext.runIn(b) { storage.presignDownload(PresignedDownloadRequest(ObjectKey("k/x.png"))) }.url.toString())
        }
    }

    @Test
    fun `project mode - a project without a bucket has no storage, and says so by name`() {
        projectRunner.withPropertyValues("skeleton.projects.a.config.storage-s3.bucket=bucket-a").run { ctx ->
            val storage = ctx.getBean(PresignedStorage::class.java)
            val (_, b) = ctx.getBean(ProjectRegistry::class.java).projects
            val e = assertFailsWith<IllegalStateException> { ProjectContext.runIn(b) { storage.delete(ObjectKey("k")) } }
            assertTrue("'b'" in e.message!!, e.message)
        }
    }

    private val opaqueRunner = projectRunner
        .withConfiguration(AutoConfigurations.of(S3OpaquePublicUrlAutoConfiguration::class.java, dev.sumin.skeleton.crypto.CryptoAutoConfiguration::class.java))
        .withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a", "skeleton.projects.a.config.storage-s3.public-url.base-url=https://cdn.a.test",
            "skeleton.projects.a.config.storage-s3.public-url.strategy=OPAQUE",
            "skeleton.projects.b.config.storage-s3.bucket=bucket-b", "skeleton.projects.b.config.storage-s3.public-url.base-url=https://cdn.b.test",
            "skeleton.projects.b.config.storage-s3.public-url.strategy=OPAQUE",
        )

    private fun cryptoKey(seed: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { (seed + it).toByte() })

    @Test
    fun `project mode - the OPAQUE public url token of one project is not readable with another project's key`() {
        opaqueRunner.withPropertyValues("skeleton.projects.a.config.crypto.keys.local=${cryptoKey(1)}", "skeleton.projects.b.config.crypto.keys.local=${cryptoKey(2)}").run { ctx ->
            val storage = ctx.getBean(PresignedStorage::class.java)
            val codec = ctx.getBean(OpaqueUrlTokenCodec::class.java)
            val (a, b) = ctx.getBean(ProjectRegistry::class.java).projects
            val urlA = ProjectContext.runIn(a) { storage.publicUrl(ObjectKey("k/x.png")) }.toString()
            assertTrue(urlA.startsWith("https://cdn.a.test/c/"), urlA)
            val token = urlA.substringAfterLast('/')
            assertEquals("k/x.png", ProjectContext.runIn(a) { codec.decode(token).value })
            assertFailsWith<dev.sumin.skeleton.crypto.CryptoException> { ProjectContext.runIn(b) { codec.decode(token) } }
        }
    }

    @Test
    fun `project mode - OPAQUE for a project without crypto keys stops the start naming the project`() {
        opaqueRunner.withPropertyValues("skeleton.projects.a.config.crypto.keys.local=${cryptoKey(1)}").run { ctx ->
            assertTrue(failureMessages(ctx).any { "project 'b'" in it && "crypto" in it }, failureMessages(ctx).toString())
        }
    }

    @Test
    fun `project mode - each project's public url base is its own`() {
        projectRunner.withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a", "skeleton.projects.a.config.storage-s3.public-url.base-url=https://cdn.a.test",
            "skeleton.projects.b.config.storage-s3.bucket=bucket-b", "skeleton.projects.b.config.storage-s3.public-url.base-url=https://cdn.b.test",
        ).run { ctx ->
            val storage = ctx.getBean(PresignedStorage::class.java)
            val (a, b) = ctx.getBean(ProjectRegistry::class.java).projects
            assertEquals(URI.create("https://cdn.a.test/k/x.png"), ProjectContext.runIn(a) { storage.publicUrl(ObjectKey("k/x.png")) })
            assertEquals(URI.create("https://cdn.b.test/k/x.png"), ProjectContext.runIn(b) { storage.publicUrl(ObjectKey("k/x.png")) })
        }
    }

    @Test
    fun `project mode - sharing a bucket needs a prefix for each, and one prefix inside the other's is refused`() {
        val shared = arrayOf("skeleton.projects.a.config.storage-s3.bucket=shared", "skeleton.projects.b.config.storage-s3.bucket=shared")
        projectRunner.withPropertyValues(*shared, "skeleton.projects.a.config.storage-s3.key-prefix=team").run { ctx ->
            assertTrue(failureMessages(ctx).any { "'b'" in it && "key prefix" in it }, "B has no prefix at all: " + failureMessages(ctx))
        }
        projectRunner.withPropertyValues(*shared, "skeleton.projects.a.config.storage-s3.key-prefix=team", "skeleton.projects.b.config.storage-s3.key-prefix=team/b").run { ctx ->
            assertTrue(failureMessages(ctx).any { "key prefix" in it }, "team contains team/b: " + failureMessages(ctx))
        }
        projectRunner.withPropertyValues(*shared, "skeleton.projects.a.config.storage-s3.key-prefix=team", "skeleton.projects.b.config.storage-s3.key-prefix=team2").run { ctx ->
            assertEquals(null, ctx.startupFailure, "team and team2 do not overlap")
        }
    }

    // --- 지연 생성 · 기동 검증 ---

    private class CountingClient : java.lang.reflect.InvocationHandler {
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        val closed = java.util.concurrent.atomic.AtomicInteger()
        fun proxy(): S3Client = java.lang.reflect.Proxy.newProxyInstance(
            S3Client::class.java.classLoader, arrayOf(S3Client::class.java), this,
        ) as S3Client

        override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<out Any>?): Any? = when (method.name) {
            "close" -> { closed.incrementAndGet(); null }
            "toString" -> "CountingClient"
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "deleteObject" -> { calls += method.name; software.amazon.awssdk.services.s3.model.DeleteObjectResponse.builder().build() }
            else -> throw UnsupportedOperationException(method.name)
        }
    }

    private val sdkProps = arrayOf(
        "skeleton.storage-s3.bucket=b", "skeleton.storage-s3.region=us-east-1",
        "skeleton.storage-s3.credentials.access-key-id=k", "skeleton.storage-s3.credentials.secret-access-key=s",
    )

    @Test
    fun `an endpoint without scheme or host stops the start`() {
        contextRunner.withPropertyValues(*sdkProps, "skeleton.storage-s3.endpoint-override=s3.example.com:8333").run { ctx ->
            assertTrue(failureMessages(ctx).any { "endpoint-override" in it }, failureMessages(ctx).toString())
        }
        contextRunner.withPropertyValues(*sdkProps, "skeleton.storage-s3.presign.endpoint-override=localhost:8333").run { ctx ->
            assertTrue(failureMessages(ctx).any { "presign.endpoint-override" in it }, failureMessages(ctx).toString())
        }
        projectRunner.withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a", "skeleton.projects.a.config.storage-s3.endpoint-override=minio:9000",
        ).run { ctx ->
            assertTrue(failureMessages(ctx).any { "'a'" in it && "endpoint-override" in it }, failureMessages(ctx).toString())
        }
    }

    @Test
    fun `two S3Client beans without a primary stop the start, not the first call`() {
        val one = CountingClient().proxy()
        val two = CountingClient().proxy()
        contextRunner.withBean("c1", S3Client::class.java, Supplier { one }).withBean("c2", S3Client::class.java, Supplier { two })
            .withPropertyValues(*sdkProps)
            .run { ctx -> assertThat(ctx).hasFailed() }
    }

    @Test
    fun `the storage uses the S3Client the app defined, and closing the context closes what was built only`() {
        val counting = CountingClient()
        val client = counting.proxy()
        contextRunner.withBean(S3Client::class.java, Supplier { client }).withPropertyValues(*sdkProps).run { ctx ->
            ctx.getBean(PresignedStorage::class.java).delete(ObjectKey("k.txt"))
            assertEquals(listOf("deleteObject"), counting.calls)
            assertFalse(ctx.beanFactory.containsSingleton("s3Presigner"), "unused default presigner was built")
            ctx.close()
            assertEquals(1, counting.closed.get())
        }
    }

    @Test
    fun `project mode - no client or presigner is built at startup, only the one used is built, and closing builds nothing`() {
        projectRunner.withPropertyValues(
            "skeleton.projects.a.config.storage-s3.bucket=bucket-a",
            "skeleton.projects.b.config.storage-s3.bucket=bucket-b",
        ).run { ctx ->
            val all = ctx.getBean(ProjectS3Resources::class.java).resources.map { it as LazyResource<*> }
            assertEquals(4, all.size)
            assertTrue(all.none { it.isCreated() }, "built at startup")

            val storage = ctx.getBean(PresignedStorage::class.java)
            val (a, _) = ctx.getBean(ProjectRegistry::class.java).projects
            ProjectContext.runIn(a) { storage.presignDownload(PresignedDownloadRequest(ObjectKey("k/x.png"))) }
            assertEquals(1, all.count { it.isCreated() }, "only a's presigner should exist")

            ctx.close()
            assertEquals(1, all.count { it.isCreated() }, "closing built something")
        }
    }
}
