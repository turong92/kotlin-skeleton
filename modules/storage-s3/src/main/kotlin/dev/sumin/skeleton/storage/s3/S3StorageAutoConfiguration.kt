package dev.sumin.skeleton.storage.s3

import dev.sumin.skeleton.common.project.ProjectRegistry
import dev.sumin.skeleton.common.project.ProjectsConfigured
import dev.sumin.skeleton.common.project.ProjectsNotConfigured
import dev.sumin.skeleton.storage.KeyPrefixedPresignedStorage
import dev.sumin.skeleton.storage.PresignedStorage
import dev.sumin.skeleton.storage.ProjectRoutedStorage
import java.util.Optional
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory
import dev.sumin.skeleton.storage.StoragePublicUrlResolver
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Conditional
import org.springframework.context.annotation.Lazy
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import software.amazon.awssdk.services.s3.presigner.S3Presigner

@AutoConfiguration
@EnableConfigurationProperties(S3StorageProperties::class)
@ConditionalOnProperty(
    prefix = "skeleton.storage-s3",
    name = ["enabled"],
    havingValue = "true",
    matchIfMissing = true,
)
class S3StorageAutoConfiguration(properties: S3StorageProperties) {
    init {
        // 클라이언트 · 서명기는 첫 사용 때 만들지만 잘못된 설정은 기동 때 멈춘다(fail-fast)
        validate(properties)
    }

    // @Lazy: SDK 클라이언트 생성이 기동 시간의 큰 몫이라 첫 사용으로 미룬다. 빈으로 두므로 앱이 직접 정의해 바꾸거나 주입받는 길은 그대로다.
    @Bean
    @Lazy
    @ConditionalOnMissingBean
    fun s3Client(properties: S3StorageProperties): S3Client = newClient(properties)

    private fun newClient(properties: S3StorageProperties): S3Client {
        val builder = S3Client.builder()
            .region(Region.of(properties.region))
            .credentialsProvider(credentialsProvider(properties))
            .serviceConfiguration(s3Configuration(properties))

        properties.endpointOverride?.let { builder.endpointOverride(it) }

        return builder.build()
    }

    @Bean
    @Lazy
    @ConditionalOnMissingBean
    fun s3Presigner(properties: S3StorageProperties): S3Presigner = newPresigner(properties)

    private fun newPresigner(properties: S3StorageProperties): S3Presigner {
        val builder = S3Presigner.builder()
            .region(Region.of(properties.region))
            .credentialsProvider(credentialsProvider(properties))
            .serviceConfiguration(s3Configuration(properties))

        // presign URL 은 클라이언트(브라우저)가 여는 주소이므로 서버→S3 주소와 다를 수 있다 (presign.endpoint-override 가 우선)
        (properties.presign.endpointOverride ?: properties.endpointOverride)?.let { builder.endpointOverride(it) }

        return builder.build()
    }

    // OPAQUE 는 crypto 가 있을 때 S3OpaquePublicUrlAutoConfiguration 이 먼저 등록한다. 여기까지 왔다면 crypto 가 클래스패스에 없다.
    @Bean
    @ConditionalOnMissingBean
    fun storagePublicUrlResolver(properties: S3StorageProperties): StoragePublicUrlResolver =
        when {
            properties.publicUrl.baseUrl.isBlank() -> StoragePublicUrlResolver.NONE
            properties.publicUrl.strategy == S3StorageProperties.PublicUrlStrategy.RAW ->
                BaseUrlStoragePublicUrlResolver(properties.publicUrl.baseUrl)
            properties.publicUrl.strategy == S3StorageProperties.PublicUrlStrategy.OPAQUE ->
                throw IllegalStateException(
                    "skeleton.storage-s3.public-url.strategy=OPAQUE needs the crypto module: " +
                        "add implementation(project(\":modules:crypto\")) and configure skeleton.crypto.keys.",
                )
            else -> error("Unsupported storage public URL strategy '${properties.publicUrl.strategy}'.")
        }

    @Bean
    @ConditionalOnMissingBean(PresignedStorage::class)
    @ConditionalOnProperty(prefix = "skeleton.storage-s3", name = ["bucket"])
    @Conditional(ProjectsNotConfigured::class)
    fun s3PresignedStorageService(
        properties: S3StorageProperties,
        s3Client: ObjectProvider<S3Client>,
        s3Presigner: ObjectProvider<S3Presigner>,
        storagePublicUrlResolver: StoragePublicUrlResolver,
        beanFactory: ConfigurableListableBeanFactory,
    ): PresignedStorage {
        // 빈을 만들지 않고 후보만 센다 — 배선 오류(@Primary 없는 둘)가 첫 호출이 아니라 기동 때 드러나게
        requireOneCandidate(beanFactory, S3Client::class.java)
        requireOneCandidate(beanFactory, S3Presigner::class.java)
        return withKeyPrefix(
            S3PresignedStorageService(
                bucket = properties.bucket,
                clientSource = { s3Client.getObject() },
                presignerSource = { s3Presigner.getObject() },
                uploadPresignDuration = properties.presign.upload,
                downloadPresignDuration = properties.presign.download,
                multipartPartPresignDuration = properties.presign.multipartPart,
                publicUrlResolver = storagePublicUrlResolver,
            ),
            properties,
        )
    }

    private fun requireOneCandidate(beanFactory: ConfigurableListableBeanFactory, type: Class<*>) {
        val names = beanFactory.getBeanNamesForType(type, true, false)
        check(names.size <= 1 || names.count { beanFactory.getBeanDefinition(it).isPrimary } == 1) {
            "Expected one ${type.simpleName} bean (or one @Primary) but found ${names.joinToString()}."
        }
    }

    /** 프로젝트 모드에서 프로젝트마다 만든 S3 클라이언트 · 서명기를 앱이 끝날 때 닫는다 */
    @Bean
    @Conditional(ProjectsConfigured::class)
    @ConditionalOnMissingBean
    fun projectS3Resources(): ProjectS3Resources = ProjectS3Resources()

    /**
     * 프로젝트 모드: 프로젝트마다 자기 `storage-s3.*` (공통 위에 덮어)로 S3 클라이언트 · 서명기 · 저장소를 만들고, 부를 때 지금 프로젝트의 것으로 넘긴다.
     * 버킷을 정하지 않은 프로젝트는 저장소가 없다(쓰면 그 프로젝트 이름의 예외). 같은 버킷을 둘이 쓰면 `key-prefix` 가 서로 달라야 한다(기동 실패).
     * 공개 URL 의 OPAQUE 는 crypto 가 클래스패스에 있을 때 프로젝트의 암호화 키(`config.crypto.keys`)로 토큰을 만든다 — 키가 없는 프로젝트는 기동 실패.
     */
    @Bean
    @Conditional(ProjectsConfigured::class)
    @ConditionalOnMissingBean(PresignedStorage::class)
    fun projectS3PresignedStorage(projects: ProjectRegistry, resources: ProjectS3Resources, opaque: ObjectProvider<OpaquePublicUrlResolvers>): PresignedStorage {
        val parts = projects.scopedFrom("skeleton.storage-s3", S3StorageProperties::class.java) { project, p ->
            if (p.bucket.isBlank()) return@scopedFrom Optional.empty<PresignedStorage>()
            val opaqueUrls = p.publicUrl.strategy == S3StorageProperties.PublicUrlStrategy.OPAQUE && p.publicUrl.baseUrl.isNotBlank()
            val opaqueResolvers = if (opaqueUrls) {
                opaque.getIfAvailable() ?: error(
                    "project '${project.id}': skeleton.storage-s3.public-url.strategy=OPAQUE needs the crypto module: " +
                        "add implementation(project(\":modules:crypto\")) and configure skeleton.projects.${project.id}.config.crypto.keys.",
                )
            } else {
                null
            }
            validate(p)
            val client = LazyResource { newClient(p) }.also(resources::add)
            val presigner = LazyResource { newPresigner(p) }.also(resources::add)
            val resolver = when {
                p.publicUrl.baseUrl.isBlank() -> StoragePublicUrlResolver.NONE
                opaqueResolvers != null -> opaqueResolvers.create(project, p.publicUrl)
                else -> BaseUrlStoragePublicUrlResolver(p.publicUrl.baseUrl)
            }
            Optional.of(
                withKeyPrefix(
                    S3PresignedStorageService(p.bucket, client::get, presigner::get, p.presign.upload, p.presign.download, p.presign.multipartPart, resolver),
                    p,
                ),
            )
        }
        val active = projects.active.map { project ->
            try {
                project to projects.bind(project, "skeleton.storage-s3", S3StorageProperties::class.java)
            } catch (ex: RuntimeException) {
                throw IllegalStateException("Storage of project '${project.id}' cannot start: ${generateSequence<Throwable>(ex) { it.cause }.last().message}", ex)
            }
        }.filter { it.second.bucket.isNotBlank() }
        // 같은 버킷(과 엔드포인트)을 나눠 쓰는 프로젝트는 접두사가 있어야 하고, 서로 상대의 경로 접두사여도 안 된다(`a` 와 `a/b`)
        active.groupBy { (_, p) -> p.endpointOverride to p.bucket }.values.filter { it.size > 1 }.forEach { shared ->
            val prefixes = shared.map { (project, p) -> project.id to p.keyPrefix.trim('/') }
            prefixes.forEachIndexed { i, (id, prefix) ->
                val clash = prefix.isEmpty() || prefixes.drop(i + 1).any { (_, other) -> other.isEmpty() || "$prefix/".startsWith("$other/") || "$other/".startsWith("$prefix/") }
                check(!clash) {
                    "Projects ${prefixes.joinToString { "'${it.first}'" }} share the bucket '${shared.first().second.bucket}' but project '$id' has no key prefix of its own or one that contains another's — " +
                        "give each its own bucket or its own non-overlapping skeleton.projects.<id>.config.storage-s3.key-prefix"
                }
            }
        }
        active.forEach { (project, _) ->
            try {
                parts.of(project)
            } catch (ex: RuntimeException) {
                throw IllegalStateException("Storage of project '${project.id}' cannot start: ${generateSequence<Throwable>(ex) { it.cause }.last().message}", ex)
            }
        }
        return ProjectRoutedStorage(parts)
    }

    private fun withKeyPrefix(storage: PresignedStorage, properties: S3StorageProperties): PresignedStorage =
        if (properties.keyPrefix.isBlank()) storage else KeyPrefixedPresignedStorage(storage, properties.keyPrefix)

    private fun validate(properties: S3StorageProperties) {
        Region.of(properties.region)
        listOf("endpoint-override" to properties.endpointOverride, "presign.endpoint-override" to properties.presign.endpointOverride).forEach { (name, uri) ->
            check(uri == null || (!uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank())) {
                "skeleton.storage-s3.$name must be an absolute URL with scheme and host (e.g. https://host), got '$uri'."
            }
        }
        val c = properties.credentials
        check(c.accessKeyId.isNotBlank() == c.secretAccessKey.isNotBlank()) {
            "skeleton.storage-s3.credentials: access-key-id and secret-access-key must be set together."
        }
    }

    private fun credentialsProvider(properties: S3StorageProperties): AwsCredentialsProvider {
        val c = properties.credentials
        return when {
            c.accessKeyId.isNotBlank() && c.secretAccessKey.isNotBlank() ->
                StaticCredentialsProvider.create(AwsBasicCredentials.create(c.accessKeyId, c.secretAccessKey))
            c.profile.isNotBlank() -> ProfileCredentialsProvider.create(c.profile)
            else -> DefaultCredentialsProvider.builder().build()
        }
    }

    private fun s3Configuration(properties: S3StorageProperties): S3Configuration =
        S3Configuration.builder()
            .pathStyleAccessEnabled(properties.pathStyleAccessEnabled)
            .build()
}

/** 프로젝트마다 만든 S3 클라이언트 · 서명기 — 앱이 끝날 때 닫는다 */
class ProjectS3Resources : org.springframework.beans.factory.DisposableBean {
    private val closeables = java.util.concurrent.CopyOnWriteArrayList<AutoCloseable>()

    internal val resources: List<AutoCloseable> get() = closeables

    fun add(closeable: AutoCloseable) {
        closeables += closeable
    }

    override fun destroy() = closeables.forEach { runCatching { it.close() } }
}

/** 프로젝트 모드의 OPAQUE 공개 URL 해석기 만들기 — crypto 가 클래스패스에 있을 때만 [S3OpaquePublicUrlAutoConfiguration] 이 등록한다(crypto 타입이 이 인터페이스에 나오지 않는다) */
fun interface OpaquePublicUrlResolvers {
    fun create(project: dev.sumin.skeleton.common.project.Project, publicUrl: S3StorageProperties.PublicUrl): StoragePublicUrlResolver
}
