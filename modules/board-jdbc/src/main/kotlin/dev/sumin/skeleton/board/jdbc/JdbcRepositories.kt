package dev.sumin.skeleton.board.jdbc

import dev.sumin.skeleton.board.ApprovalMode
import dev.sumin.skeleton.board.Board
import dev.sumin.skeleton.board.BoardChange
import dev.sumin.skeleton.board.BoardAuthors
import dev.sumin.skeleton.board.BoardErasureRepository
import dev.sumin.skeleton.board.BoardRepository
import dev.sumin.skeleton.board.BoardSettings
import dev.sumin.skeleton.board.Comment
import dev.sumin.skeleton.board.CommentRepository
import dev.sumin.skeleton.board.CommentRootQuery
import dev.sumin.skeleton.board.CommentSort
import dev.sumin.skeleton.board.CommentStatus
import dev.sumin.skeleton.board.GuestWrite
import dev.sumin.skeleton.board.ModeratedBy
import dev.sumin.skeleton.board.NewComment
import dev.sumin.skeleton.board.NewPost
import dev.sumin.skeleton.board.PageResult
import dev.sumin.skeleton.board.Post
import dev.sumin.skeleton.board.PostChange
import dev.sumin.skeleton.board.PostListItem
import dev.sumin.skeleton.board.PostQuery
import dev.sumin.skeleton.board.PostRepository
import dev.sumin.skeleton.board.PostSort
import dev.sumin.skeleton.board.PostStatus
import dev.sumin.skeleton.board.ReactionMode
import dev.sumin.skeleton.board.ReactionRepository
import dev.sumin.skeleton.board.ReactionTarget
import dev.sumin.skeleton.board.RevisionTarget
import dev.sumin.skeleton.board.postOwnerMayModerate
import dev.sumin.skeleton.common.author.AuthorAdoptionListener
import dev.sumin.skeleton.persistence.jdbc.SqlDialect
import java.sql.ResultSet
import java.time.Instant
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.support.GeneratedKeyHolder
import org.springframework.transaction.support.TransactionTemplate

/** post() 가 읽는 칸 — 칸을 적어야 PgBouncer 뒤 칸 추가 마이그레이션에 준비 문장이 깨지지 않는다 (NoSelectStarRulesTest) */
private const val POST_COLUMNS =
    "id, board_code, author_id, author_ref, guest_name, comment_approval, moderated_by, title, body, status, pinned, " +
        "view_count, comment_count, reaction_count, created_at, updated_at"

/** comment() 가 읽는 칸 */
private const val COMMENT_COLUMNS =
    "id, post_id, parent_id, root_id, depth, author_id, author_ref, guest_name, moderated_by, published_at, body, status, reaction_count, created_at, updated_at"

/*
 * 동시성 규칙 (docs/modules/board.md "카운터와 반응 규칙"):
 *  - 카운터(comment_count · reaction_count · view_count)는 항상 `set x = x + :delta` 원자적 UPDATE 이고, 바꾸는 행과 같은 트랜잭션이다.
 *  - 승인 대기(PENDING) 댓글은 카운터에 넣지 않는다 — 삽입은 +0 으로 글 행을 잠그고, 승인(setStatus)이 +1 한다.
 *  - 행을 잠그는 순서는 글 → 댓글 하나뿐이다. 반응은 대상 행(글 또는 댓글) 하나만 잠근다. 그래서 교착이 없다.
 *  - 댓글 삽입은 삽입 전에 글의 카운터를 올린다 (InnoDB 는 FK 검사가 부모 행에 공유 락을 걸어, 삽입 뒤에 UPDATE 하면 락 업그레이드 교착이 난다).
 */

internal fun ResultSet.instant(dialect: SqlDialect, column: String): Instant = dialect.readInstant(this, column)!!

internal fun long(rs: ResultSet, column: String): Long = rs.getLong(column)

class JdbcBoardRepository(private val jdbc: NamedParameterJdbcTemplate, private val dialect: SqlDialect) : BoardRepository {
    override fun findAll(): List<Board> =
        jdbc.query("$SELECT order by b.code", emptyMap<String, Any>()) { rs, _ -> rs.board() }

    override fun find(code: String): Board? =
        jdbc.query("$SELECT where b.code = :code", mapOf("code" to code)) { rs, _ -> rs.board() }.firstOrNull()

    override fun create(code: String, name: String, description: String?, now: Instant): Boolean = create(code, name, description, now, BoardSettings())

    /** 같은 코드가 동시에 들어와도 유니크 키가 한 쪽만 통과시킨다 — 졌으면 false */
    override fun create(code: String, name: String, description: String?, now: Instant, settings: BoardSettings): Boolean =
        try {
            jdbc.update(
                """
                insert into boards (code, name, description, created_at, guest_write, post_approval, comment_approval, owner_moderates_comments)
                values (:code, :name, :description, :now, :guestWrite, :postApproval, :commentApproval, :ownerModerates)
                """.trimIndent(),
                MapSqlParameterSource().addValue("code", code).addValue("name", name).addValue("description", description)
                    .addValue("now", dialect.instantParam(now)).addValue("guestWrite", settings.guestWrite.name)
                    .addValue("postApproval", settings.postApproval.name).addValue("commentApproval", settings.commentApproval.name)
                    .addValue("ownerModerates", settings.ownerModeratesComments),
            )
            true
        } catch (e: DuplicateKeyException) {
            false
        }

    override fun update(code: String, change: BoardChange): Board? {
        val sets = mutableListOf<String>()
        val params = MapSqlParameterSource().addValue("code", code)
        change.name?.let { sets += "name = :name"; params.addValue("name", it) }
        change.description?.let { sets += "description = :description"; params.addValue("description", it.ifEmpty { null }) }
        change.settings?.let {
            sets += listOf("guest_write = :guestWrite", "post_approval = :postApproval", "comment_approval = :commentApproval", "owner_moderates_comments = :ownerModerates")
            params.addValue("guestWrite", it.guestWrite.name).addValue("postApproval", it.postApproval.name)
                .addValue("commentApproval", it.commentApproval.name).addValue("ownerModerates", it.ownerModeratesComments)
        }
        if (sets.isNotEmpty() && jdbc.update("update boards set ${sets.joinToString()} where code = :code", params) == 0) return null
        return find(code)
    }

    private fun ResultSet.board() =
        Board(
            getString("code"), getString("name"), getString("description"), long(this, "post_count"), instant(dialect, "created_at"),
            BoardSettings(
                guestWrite = GuestWrite.valueOf(getString("guest_write")),
                postApproval = ApprovalMode.valueOf(getString("post_approval")),
                commentApproval = ApprovalMode.valueOf(getString("comment_approval")),
                ownerModeratesComments = getBoolean("owner_moderates_comments"),
            ),
        )

    private companion object {
        const val SELECT = """
            select b.code, b.name, b.description, b.created_at, b.guest_write, b.post_approval, b.comment_approval, b.owner_moderates_comments, coalesce(c.cnt, 0) as post_count
            from boards b
            left join (select board_code, count(*) as cnt from board_posts where status = 'PUBLISHED' group by board_code) c
                on c.board_code = b.code
        """
    }
}

class JdbcPostRepository(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
    private val publicQueue: PublicQueueWriter? = null,
) : PostRepository {
    override fun insert(post: NewPost): Post {
        val id = tx.execute {
            val keys = GeneratedKeyHolder()
            jdbc.update(
                """
                insert into board_posts
                    (board_code, author_id, author_ref, guest_name, guest_secret_hash, comment_approval, title, body, status, pinned, view_count, comment_count, reaction_count, attachment_count, created_at, updated_at)
                values (:board, :author, :authorRef, :guestName, :guestHash, :commentApproval, :title, :body, :status, :pinned, 0, 0, 0, :attachmentCount, :now, :now)
                """.trimIndent(),
                MapSqlParameterSource().addValue("board", post.boardCode).addValue("author", post.authorId).addValue("authorRef", post.authorRef)
                    .addValue("guestName", post.guestName).addValue("guestHash", post.guestSecretHash).addValue("commentApproval", post.commentApproval?.name)
                    .addValue("title", post.title)
                    .addValue("body", post.body).addValue("status", post.status.name).addValue("pinned", false)
                    .addValue("attachmentCount", post.attachments.size).addValue("now", dialect.instantParam(post.now)),
                keys,
                arrayOf("id"),
            )
            val newId = keys.key!!.toLong()   // MySQL 은 키 칼럼 이름이 "GENERATED_KEY" 라 이름이 아니라 첫 키로 읽는다
            replaceAttachments(newId, post.attachments)
            publicQueue?.enqueue(RevisionTarget.POST, newId, post.now)   // 공개 여부가 걸린 쓰기 - 같은 트랜잭션에서 큐에 적는다
            newId
        }!!
        return find(id)!!
    }

    override fun find(id: Long): Post? {
        val post = jdbc.query(
            "select $POST_COLUMNS from board_posts where id = :id", mapOf("id" to id),
        ) { rs, _ -> rs.post(emptyList()) }.firstOrNull() ?: return null
        val keys = jdbc.queryForList(
            "select storage_key from board_post_attachments where post_id = :id order by sort_order", mapOf("id" to id), String::class.java,
        )
        return post.copy(attachments = keys.filterNotNull())
    }

    override fun update(id: Long, change: PostChange, now: Instant): Post? {
        val sets = mutableListOf("updated_at = :now")
        val params = MapSqlParameterSource().addValue("id", id).addValue("now", dialect.instantParam(now))
        change.title?.let { sets += "title = :title"; params.addValue("title", it) }
        change.body?.let { sets += "body = :body"; params.addValue("body", it) }
        change.status?.let { sets += "status = :status"; params.addValue("status", it.name) }
        change.pinned?.let { sets += "pinned = :pinned"; params.addValue("pinned", it) }
        change.commentApproval?.let { sets += "comment_approval = :commentApproval"; params.addValue("commentApproval", it.name) }
        change.moderatedBy?.let { sets += "moderated_by = :moderatedBy"; params.addValue("moderatedBy", it.name) }
        change.attachments?.let { sets += "attachment_count = :attachmentCount"; params.addValue("attachmentCount", it.size) }
        val updated = tx.execute {
            val guard = if (change.unlessModerated) " and status not in ('HIDDEN', 'DELETED')" else ""
            val rows = jdbc.update("update board_posts set ${sets.joinToString()} where id = :id$guard", params)
            if (rows > 0 && change.attachments != null) replaceAttachments(id, change.attachments!!)
            // 공개를 떠나는 글의 판은 같은 트랜잭션에서 버린다 (가려진 것의 판을 나중에 승인해 되살리는 길을 막는다)
            if (rows > 0 && change.status != null && change.status != PostStatus.PUBLISHED) discardRevision(jdbc, RevisionTarget.POST, id)
            // 승인 대상이 아닌 사람의 직접 수정(운영자 포함)이 이긴다 - 대기 중이던 판은 같은 트랜잭션에서 버린다 (남으면 나중에 승인해 새 내용을 덮어쓴다)
            if (rows > 0 && (change.title != null || change.body != null || change.attachments != null)) discardRevision(jdbc, RevisionTarget.POST, id)
            if (rows > 0 && (change.status != null || change.attachments != null)) publicQueue?.enqueue(RevisionTarget.POST, id, now)
            rows
        }!!
        return if (updated == 0) null else find(id)
    }

    /** 잠근 뒤 확인한다 — 글쓴이의 삭제나 운영자의 가리기와 겹쳐도 그 결정을 덮지 않는다. 신고 쪽 트랜잭션 안이면 거기에 얹힌다 */
    override fun hideByReport(id: Long, now: Instant): Post? =
        updateIf(id, PostChange(status = PostStatus.HIDDEN, moderatedBy = ModeratedBy.REPORTS), now) { status, _ -> status == PostStatus.PUBLISHED.name }

    override fun restoreFromReport(id: Long, now: Instant): Post? =
        updateIf(id, PostChange(status = PostStatus.PUBLISHED, moderatedBy = ModeratedBy.REPORTS), now) { status, by ->
            status == PostStatus.HIDDEN.name && by == ModeratedBy.REPORTS.name
        }

    private fun updateIf(id: Long, change: PostChange, now: Instant, allowed: (String, String?) -> Boolean): Post? = tx.execute {
        val ok = jdbc.query("select status, moderated_by from board_posts where id = :id for update", mapOf("id" to id)) { rs, _ -> allowed(rs.getString(1), rs.getString(2)) }
        if (ok.firstOrNull() == true) update(id, change, now) else null
    }

    override fun guestSecretHash(id: Long): String? =
        jdbc.queryForList("select guest_secret_hash from board_posts where id = :id", mapOf("id" to id), String::class.java).firstOrNull()

    override fun incrementViews(id: Long) {
        jdbc.update("update board_posts set view_count = view_count + 1 where id = :id", mapOf("id" to id))
    }

    /**
     * 차단한 작성자가 조금 있으면([SUBTRACT_MAX_AUTHORS]) 전체에서 그들의 글 수를 뺀다. `coalesce(…) not in` 으로 세면 게시판의 모든 행을 읽지만,
     * 나누면 전체 수는 목록 색인만 훑고, 뺄 수는 작성자 색인으로 찾은 행을 읽는다. 작성자 색인에는 게시판 · 상태가 없어 그 작성자가 **다른 게시판에 쓴 글의 행까지** 읽는다 —
     * 차단한 사람이 많으면 이쪽이 더 느려서 그대로 센다. 검색 · 작성자 조건이 있을 때도 이득이 없어 그대로 센다.
     */
    private fun countSql(query: PostQuery, where: String): String {
        val subtract = query.excludedAuthors.size in 1..SUBTRACT_MAX_AUTHORS && query.search == null && query.authorId == null
        if (!subtract) return "select count(*) from board_posts p where $where"
        val listed = "select count(*) from board_posts p where p.board_code = :board and p.status in (:statuses)"
        return "select ($listed) - ($listed and p.author_ref in (:excluded)) - ($listed and p.author_ref is null and p.author_id in (:excluded))"
    }

    override fun page(query: PostQuery): PageResult<PostListItem> {
        val params = MapSqlParameterSource().addValue("board", query.boardCode).addValue("statuses", query.statuses.map { it.name })
        val where = buildString {
            append("p.board_code = :board and p.status in (:statuses)")
            query.authorId?.let { append(" and p.author_id = :author"); params.addValue("author", it) }
            if (query.excludedAuthors.isNotEmpty()) {
                append(" and coalesce(p.author_ref, p.author_id) not in (:excluded)")
                params.addValue("excluded", query.excludedAuthors)
            }
            query.search?.let {
                append(" and (lower(p.title) like :q escape '!' or lower(p.body) like :q escape '!')")
                params.addValue("q", "%" + escapeLike(it.lowercase()) + "%")
            }
        }
        val order = when {
            query.reactionType != null -> {
                params.addValue("reactionType", query.reactionType)
                "(select count(*) from board_reactions r where r.target_type = 'POST' and r.target_id = p.id and r.reaction_type = :reactionType) desc, "
            }
            query.sort == PostSort.REACTIONS -> "p.reaction_count desc, "
            query.sort == PostSort.COMMENTS -> "p.comment_count desc, "
            else -> ""
        }
        val total = jdbc.queryForObject(countSql(query, where), params, Long::class.java) ?: 0L
        params.addValue("excerpt", query.excerptLength).addValue("limit", query.size).addValue("offset", query.page * query.size)
        val rows = jdbc.query(
            """
            select p.id, p.board_code, p.author_id, p.author_ref, p.guest_name, p.title, left(p.body, :excerpt) as excerpt, p.status, p.pinned, p.view_count,
                   p.comment_count, p.reaction_count, p.attachment_count, p.created_at, p.updated_at
            from board_posts p
            where $where
            order by p.pinned desc, $order p.created_at desc, p.id desc
            limit :limit offset :offset
            """.trimIndent(),
            params,
        ) { rs, _ ->
            PostListItem(
                id = rs.getLong("id"), boardCode = rs.getString("board_code"), authorId = rs.getString("author_id"), authorRef = rs.getString("author_ref"), guestName = rs.getString("guest_name"), title = rs.getString("title"),
                excerpt = rs.getString("excerpt"), status = PostStatus.valueOf(rs.getString("status")), pinned = rs.getBoolean("pinned"),
                viewCount = rs.getLong("view_count"), commentCount = rs.getLong("comment_count"), reactionCount = rs.getLong("reaction_count"),
                attachmentCount = rs.getInt("attachment_count"), createdAt = rs.instant(dialect, "created_at"), updatedAt = rs.instant(dialect, "updated_at"),
            )
        }
        return PageResult(rows, total)
    }

    private fun replaceAttachments(postId: Long, keys: List<String>) {
        jdbc.update("delete from board_post_attachments where post_id = :id", mapOf("id" to postId))
        if (keys.isNotEmpty()) {
            jdbc.batchUpdate(
                "insert into board_post_attachments (post_id, sort_order, storage_key) values (:postId, :order, :key)",
                keys.mapIndexed { i, key -> MapSqlParameterSource().addValue("postId", postId).addValue("order", i).addValue("key", key) }.toTypedArray(),
            )
        }
    }

    private fun ResultSet.post(attachments: List<String>) =
        Post(
            id = getLong("id"), boardCode = getString("board_code"), authorId = getString("author_id"), authorRef = getString("author_ref"), guestName = getString("guest_name"), commentApproval = getString("comment_approval")?.let { ApprovalMode.valueOf(it) },
            moderatedBy = getString("moderated_by")?.let { ModeratedBy.valueOf(it) }, title = getString("title"), body = getString("body"),
            status = PostStatus.valueOf(getString("status")), pinned = getBoolean("pinned"), viewCount = getLong("view_count"),
            commentCount = getLong("comment_count"), reactionCount = getLong("reaction_count"), attachments = attachments,
            createdAt = instant(dialect, "created_at"), updatedAt = instant(dialect, "updated_at"),
        )

    private companion object {
        /** 재 본 값이다 — 차단 50명은 큰 게시판에서 몇 배 빨랐고, 500명은 게시판이 여럿이면 대체로 느려졌다 */
        const val SUBTRACT_MAX_AUTHORS = 50
    }
}

internal fun discardRevision(jdbc: NamedParameterJdbcTemplate, target: RevisionTarget, id: Long): Int {
    val key = mapOf("t" to target.name, "id" to id)
    jdbc.update("delete from board_revision_attachments where target_type = :t and target_id = :id", key)
    return jdbc.update("delete from board_revisions where target_type = :t and target_id = :id", key)
}

/** LIKE 의 와일드카드(`%` `_`)와 이스케이프 문자(`!`)를 글자 그대로 찾게 한다 — 두 DB 에 똑같이 통하는 `escape '!'` */
internal fun escapeLike(term: String): String = term.replace("!", "!!").replace("%", "!%").replace("_", "!_")

class JdbcCommentRepository(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
    private val publicQueue: PublicQueueWriter? = null,
) : CommentRepository {
    override fun insert(comment: NewComment): Comment? {
        val id = tx.execute {
            // 글 행을 먼저 잠그며 카운터를 올린다 (잠금 순서 규칙). 글이 없으면 0 행.
            // PENDING 은 세지 않는다 (+0 으로 글 행만 잠근다 — 승인될 때 setStatus 가 +1)
            val bumped = jdbc.update(
                "update board_posts set comment_count = comment_count + :delta where id = :post",
                mapOf("post" to comment.postId, "delta" to if (comment.status == CommentStatus.PUBLISHED) 1 else 0),
            )
            if (bumped == 0) return@execute null
            val keys = GeneratedKeyHolder()
            val published = if (comment.status == CommentStatus.PUBLISHED) ", published_at" else ""
            val publishedValue = if (comment.status == CommentStatus.PUBLISHED) ", :now" else ""
            jdbc.update(
                """
                insert into board_comments (post_id, parent_id, root_id, depth, author_id, author_ref, guest_name, guest_secret_hash, body, status, attachment_count, reaction_count, created_at, updated_at$published)
                values (:post, :parent, :root, :depth, :author, :authorRef, :guestName, :guestHash, :body, :status, :attachmentCount, 0, :now, :now$publishedValue)
                """.trimIndent(),
                MapSqlParameterSource().addValue("post", comment.postId).addValue("parent", comment.parentId, java.sql.Types.BIGINT)
                    .addValue("root", comment.rootId, java.sql.Types.BIGINT).addValue("depth", comment.depth).addValue("author", comment.authorId)
                    .addValue("authorRef", comment.authorRef).addValue("guestName", comment.guestName).addValue("guestHash", comment.guestSecretHash)
                    .addValue("status", comment.status.name).addValue("attachmentCount", comment.attachments.size).addValue("body", comment.body).addValue("now", dialect.instantParam(comment.now)),
                keys,
                arrayOf("id"),
            )
            val newId = keys.key!!.toLong()
            insertAttachments(newId, comment.attachments)
            if (comment.attachments.isNotEmpty()) publicQueue?.enqueue(RevisionTarget.COMMENT, newId, comment.now)
            newId
        } ?: return null
        return find(id)
    }

    override fun attachments(ids: Collection<Long>): Map<Long, List<String>> {
        if (ids.isEmpty()) return emptyMap()
        val result = linkedMapOf<Long, MutableList<String>>()
        jdbc.query(
            "select comment_id, storage_key from board_comment_attachments where comment_id in (:ids) order by comment_id, sort_order", mapOf("ids" to ids),
        ) { rs -> result.getOrPut(rs.getLong("comment_id")) { mutableListOf() } += rs.getString("storage_key") }
        return result
    }

    /** 본문(과 첨부)을 고치고, 대기 중이던 판은 같은 트랜잭션에서 버린다 - 직접 수정이 이긴다 (남으면 나중에 승인해 새 내용을 덮어쓴다) */
    override fun updateContent(id: Long, body: String, attachments: List<String>?, now: Instant): Comment? {
        val rows = tx.execute {
            val updated = jdbc.update(
                "update board_comments set body = :body, updated_at = :now" + (if (attachments != null) ", attachment_count = :count" else "") + " where id = :id",
                MapSqlParameterSource().addValue("id", id).addValue("body", body).addValue("count", attachments?.size ?: 0).addValue("now", dialect.instantParam(now)),
            )
            if (updated > 0) {
                if (attachments != null) replaceAttachments(id, attachments)
                discardRevision(jdbc, RevisionTarget.COMMENT, id)
                if (attachments != null) publicQueue?.enqueue(RevisionTarget.COMMENT, id, now)
            }
            updated
        }!!
        return if (rows == 0) null else find(id)
    }

    private fun replaceAttachments(commentId: Long, keys: List<String>) {
        jdbc.update("delete from board_comment_attachments where comment_id = :id", mapOf("id" to commentId))
        insertAttachments(commentId, keys)
    }

    private fun insertAttachments(commentId: Long, keys: List<String>) {
        if (keys.isEmpty()) return
        jdbc.batchUpdate(
            "insert into board_comment_attachments (comment_id, sort_order, storage_key) values (:id, :order, :key)",
            keys.mapIndexed { i, key -> MapSqlParameterSource().addValue("id", commentId).addValue("order", i).addValue("key", key) }.toTypedArray(),
        )
    }

    override fun find(id: Long): Comment? =
        jdbc.query("select $COMMENT_COLUMNS from board_comments where id = :id", mapOf("id" to id)) { rs, _ -> rs.comment() }.firstOrNull()

    override fun guestSecretHash(id: Long): String? =
        jdbc.queryForList("select guest_secret_hash from board_comments where id = :id", mapOf("id" to id), String::class.java).firstOrNull()

    override fun updateBody(id: Long, body: String, now: Instant): Comment? = updateContent(id, body, null, now)

    override fun setStatus(id: Long, status: CommentStatus, now: Instant): Comment? = setStatus(id, status, now, null)

    override fun setStatus(id: Long, status: CommentStatus, now: Instant, moderatedBy: ModeratedBy?): Comment? {
        tx.execute {
            val (postId, old, oldBy) = lockState(id) ?: return@execute null
            if (moderatedBy == ModeratedBy.OWNER && !postOwnerMayModerate(CommentStatus.valueOf(old), oldBy?.let(ModeratedBy::valueOf))) return@execute null
            jdbc.update(
                // 바꾼 쪽은 상태가 실제로 바뀔 때만 쓴다 (같은 상태를 다시 보내 운영자의 표시를 덮지 못하게) - 운영자의 결정은 상태가 같아도 기록한다(주인이 가린 것을 운영자가 다시 정하면 운영자의 것) · 처음 공개되는 순간을 남긴다
                "update board_comments set status = :status, updated_at = :now" + (if (moderatedBy != null && (old != status.name || moderatedBy == ModeratedBy.MODERATOR)) ", moderated_by = :by" else "") +
                    (if (status == CommentStatus.PUBLISHED) ", published_at = coalesce(published_at, :now)" else "") + " where id = :id",
                MapSqlParameterSource().addValue("id", id).addValue("status", status.name).addValue("now", dialect.instantParam(now))
                    .addValue("by", moderatedBy?.name),
            )
            if (status != CommentStatus.PUBLISHED) discardRevision(jdbc, RevisionTarget.COMMENT, id)
            val delta = (if (status == CommentStatus.PUBLISHED) 1 else 0) - (if (old == CommentStatus.PUBLISHED.name) 1 else 0)
            if (delta != 0) jdbc.update("update board_posts set comment_count = comment_count + :delta where id = :post", mapOf("delta" to delta, "post" to postId))
            publicQueue?.enqueue(RevisionTarget.COMMENT, id, now)
            Unit
        } ?: return null
        return find(id)
    }

    /** [JdbcPostRepository.hideByReport] 와 같다 — 잠근 뒤 확인. 글 주인이 가린 댓글은 상태를 두고 운영자의 것으로만 바꾼다 */
    override fun hideByReport(id: Long, now: Instant): Comment? = tx.execute {
        val (_, status, by) = lockState(id) ?: return@execute null
        if (status == CommentStatus.HIDDEN.name && by == ModeratedBy.OWNER.name) setStatus(id, CommentStatus.HIDDEN, now, ModeratedBy.MODERATOR)
        if (status == CommentStatus.PUBLISHED.name) setStatus(id, CommentStatus.HIDDEN, now, ModeratedBy.REPORTS) else null
    }

    override fun restoreFromReport(id: Long, now: Instant): Comment? = tx.execute {
        val (_, status, by) = lockState(id) ?: return@execute null
        if (status == CommentStatus.HIDDEN.name && by == ModeratedBy.REPORTS.name) setStatus(id, CommentStatus.PUBLISHED, now, ModeratedBy.REPORTS) else null
    }

    /** 글 → 댓글 순서로 잠그고 댓글의 글 · 상태 · 바꾼 쪽을 읽는다 */
    private fun lockState(id: Long): Triple<Long, String, String?>? {
        val postId = jdbc.queryForList("select post_id from board_comments where id = :id", mapOf("id" to id), Long::class.java).firstOrNull() ?: return null
        jdbc.queryForList("select id from board_posts where id = :post for update", mapOf("post" to postId), Long::class.java)
        return jdbc.query("select status, moderated_by from board_comments where id = :id for update", mapOf("id" to id)) { rs, _ -> Triple(postId, rs.getString(1), rs.getString(2)) }.firstOrNull()
    }

    override fun rootPage(query: CommentRootQuery): PageResult<Comment> {
        val params = MapSqlParameterSource().addValue("post", query.postId).addValue("limit", query.size).addValue("offset", query.page * query.size)
        // 승인 대기는 허락된 사람에게만 — 쪽 수 · 전체 수에도 들어가지 않는다
        val visible = when {
            query.pendingFor.all -> ""
            // 한 번도 공개된 적 없는 행(대기 · 거절 · 대기 중 삭제)은 관리하는 쪽과 쓴 회원 말고는 자리조차 없다
            query.pendingFor.authorId != null -> " and (published_at is not null or author_id = :viewer)".also { params.addValue("viewer", query.pendingFor.authorId) }
            else -> " and published_at is not null"
        }
        val total = jdbc.queryForObject(
            "select count(*) from board_comments where post_id = :post and parent_id is null$visible", params, Long::class.java,
        ) ?: 0L
        val order = when (query.sort) {
            CommentSort.OLDEST -> "created_at, id"
            CommentSort.LATEST -> "created_at desc, id desc"
            CommentSort.REACTIONS -> "reaction_count desc, created_at, id"
        }
        val rows = jdbc.query(
            "select $COMMENT_COLUMNS from board_comments where post_id = :post and parent_id is null$visible order by $order limit :limit offset :offset",
            params,
        ) { rs, _ -> rs.comment() }
        return PageResult(rows, total)
    }

    override fun pendingPage(postId: Long, page: Int, size: Int): PageResult<Comment> {
        val params = mapOf("post" to postId, "limit" to size, "offset" to page * size)
        val total = jdbc.queryForObject("select count(*) from board_comments where post_id = :post and status = 'PENDING'", params, Long::class.java) ?: 0L
        val rows = jdbc.query(
            "select $COMMENT_COLUMNS from board_comments where post_id = :post and status = 'PENDING' order by created_at, id limit :limit offset :offset", params,
        ) { rs, _ -> rs.comment() }
        return PageResult(rows, total)
    }

    /** 쿼리 한 번 — 최상위 댓글들의 모든 자손 (root_id IN …) */
    override fun descendants(rootIds: Collection<Long>): List<Comment> =
        if (rootIds.isEmpty()) emptyList()
        else jdbc.query(
            "select $COMMENT_COLUMNS from board_comments where root_id in (:roots) order by created_at, id", mapOf("roots" to rootIds),
        ) { rs, _ -> rs.comment() }

    private fun ResultSet.comment(): Comment {
        val id = getLong("id")
        val parent = getLong("parent_id").takeUnless { wasNull() }
        val root = getLong("root_id").takeUnless { wasNull() }
        return Comment(
            id = id, postId = getLong("post_id"), parentId = parent, rootId = root ?: id, depth = getInt("depth"), authorId = getString("author_id"),
            authorRef = getString("author_ref"), guestName = getString("guest_name"), moderatedBy = getString("moderated_by")?.let { ModeratedBy.valueOf(it) }, everPublished = getString("published_at") != null,
            body = getString("body"), status = CommentStatus.valueOf(getString("status")), reactionCount = getLong("reaction_count"),
            createdAt = instant(dialect, "created_at"), updatedAt = instant(dialect, "updated_at"),
        )
    }
}

class JdbcReactionRepository(
    private val jdbc: NamedParameterJdbcTemplate,
    private val tx: TransactionTemplate,
    private val dialect: SqlDialect,
) : ReactionRepository {
    /**
     * 대상 행을 잠근 채로 — 같은 대상에 대한 모든 반응 변경이 줄을 서므로 "SINGLE: 계정당 하나" 가 동시 요청에서도 깨지지 않는다
     * (잠그지 않으면 같은 계정의 LIKE · DISLIKE 가 서로의 삭제를 못 보고 둘 다 삽입된다). 유니크 키는 마지막 안전망이다.
     */
    override fun react(target: ReactionTarget, targetId: Long, accountId: String, type: String, mode: ReactionMode, now: Instant): Boolean =
        tx.execute {
            if (!lock(target, targetId)) return@execute false
            val key = MapSqlParameterSource().addValue("t", target.name).addValue("id", targetId).addValue("who", accountId).addValue("type", type)
            val removed = if (mode == ReactionMode.SINGLE) {
                jdbc.update("delete from board_reactions where target_type = :t and target_id = :id and account_id = :who and reaction_type <> :type", key)
            } else 0
            val present = (jdbc.queryForObject(
                "select count(*) from board_reactions where target_type = :t and target_id = :id and account_id = :who and reaction_type = :type",
                key, Long::class.java,
            ) ?: 0L) > 0
            val added = if (present) 0 else jdbc.update(
                "insert into board_reactions (target_type, target_id, account_id, reaction_type, created_at) values (:t, :id, :who, :type, :now)",
                key.addValue("now", dialect.instantParam(now)),
            )
            bump(target, targetId, added - removed)
            true
        } ?: false

    override fun remove(target: ReactionTarget, targetId: Long, accountId: String, type: String?): Boolean =
        tx.execute {
            if (!lock(target, targetId)) return@execute false
            val params = MapSqlParameterSource().addValue("t", target.name).addValue("id", targetId).addValue("who", accountId)
            val removed = jdbc.update(
                "delete from board_reactions where target_type = :t and target_id = :id and account_id = :who" +
                    (if (type != null) " and reaction_type = :type" else ""),
                if (type != null) params.addValue("type", type) else params,
            )
            bump(target, targetId, -removed)
            true
        } ?: false

    override fun counts(target: ReactionTarget, targetIds: Collection<Long>): Map<Long, Map<String, Long>> =
        if (targetIds.isEmpty()) emptyMap()
        else {
            val result = linkedMapOf<Long, MutableMap<String, Long>>()
            jdbc.query(
                """
                select target_id, reaction_type, count(*) as cnt from board_reactions
                where target_type = :t and target_id in (:ids) group by target_id, reaction_type
                """.trimIndent(),
                mapOf("t" to target.name, "ids" to targetIds),
            ) { rs ->
                result.getOrPut(rs.getLong("target_id")) { linkedMapOf() }[rs.getString("reaction_type")] = rs.getLong("cnt")
            }
            result
        }

    override fun mine(target: ReactionTarget, targetIds: Collection<Long>, accountId: String): Map<Long, Set<String>> =
        if (targetIds.isEmpty()) emptyMap()
        else {
            val result = linkedMapOf<Long, MutableSet<String>>()
            jdbc.query(
                "select target_id, reaction_type from board_reactions where target_type = :t and target_id in (:ids) and account_id = :who",
                mapOf("t" to target.name, "ids" to targetIds, "who" to accountId),
            ) { rs -> result.getOrPut(rs.getLong("target_id")) { linkedSetOf() } += rs.getString("reaction_type") }
            result
        }

    private fun table(target: ReactionTarget) = if (target == ReactionTarget.POST) "board_posts" else "board_comments"

    private fun lock(target: ReactionTarget, id: Long): Boolean =
        jdbc.queryForList("select id from ${table(target)} where id = :id for update", mapOf("id" to id), Long::class.java).isNotEmpty()

    private fun bump(target: ReactionTarget, id: Long, delta: Int) {
        if (delta != 0) jdbc.update("update ${table(target)} set reaction_count = reaction_count + :delta where id = :id", mapOf("delta" to delta, "id" to id))
    }
}

/**
 * 계정 삭제: 글 · 댓글의 작성자와 반응의 계정을 [tombstone] 으로 바꾼다. 행은 남고(대화 맥락) 카운터는 그대로다 — 반응은 (대상, 계정, 종류) 가 키인데
 * 톰스톤은 계정마다 하나라 같은 대상에서 겹치지 않는다. 이미 바뀐 행은 조건에 걸리지 않으므로 다시 불러도 안전하다.
 */
class JdbcBoardErasureRepository(private val jdbc: NamedParameterJdbcTemplate) : BoardErasureRepository {
    override fun anonymizeAuthor(accountId: String, tombstone: String): Int {
        val p = mapOf("a" to accountId, "t" to tombstone)
        return jdbc.update("update board_posts set author_id = :t where author_id = :a", p) +
            jdbc.update("update board_comments set author_id = :t where author_id = :a", p) +
            jdbc.update("update board_reactions set account_id = :t where account_id = :a", p)
    }
}

/**
 * 넘겨받기: `author_ref` 가 비어 있는 옛 행(공개 작성자 id = 계정 id)을 계정의 첫 프로필 id 로 옮긴다. 톰스톤(`deleted:`) 행은 대상이 아니고,
 * 이미 값이 있는 행은 조건에 걸리지 않으므로 다시 불러도 같다. 탈퇴 고리([JdbcBoardErasureRepository])는 `author_ref` 를 건드리지 않는다.
 */
class JdbcBoardAuthorAdoption(private val jdbc: NamedParameterJdbcTemplate) : AuthorAdoptionListener {
    override val name: String = "board"

    override fun pendingAccounts(limit: Int, after: String?): List<String> =
        jdbc.queryForList(
            """
            select author_id from (
                select author_id from board_posts where author_ref is null and author_id > :after and author_id not like :tombstone escape '!' and author_id not like :guest escape '!'
                union
                select author_id from board_comments where author_ref is null and author_id > :after and author_id not like :tombstone escape '!' and author_id not like :guest escape '!'
            ) pending
            order by author_id
            limit :limit
            """.trimIndent(),
            mapOf("tombstone" to escapeLike(BoardAuthors.DELETED_PREFIX) + "%", "guest" to escapeLike(BoardAuthors.GUEST_PREFIX) + "%", "limit" to limit, "after" to (after ?: "")),
            String::class.java,
        ).filterNotNull()

    override fun adopt(accountId: String, authorId: String): Int {
        val p = mapOf("a" to accountId, "ref" to authorId)
        return jdbc.update("update board_posts set author_ref = :ref where author_id = :a and author_ref is null", p) +
            jdbc.update("update board_comments set author_ref = :ref where author_id = :a and author_ref is null", p)
    }
}
