package dev.sumin.skeleton.tagging.web

import dev.sumin.skeleton.common.ApplicationException
import dev.sumin.skeleton.common.ListResponse
import dev.sumin.skeleton.common.PlatformErrorCode
import dev.sumin.skeleton.common.Response
import dev.sumin.skeleton.common.openapi.ApiEnvelopeType
import dev.sumin.skeleton.common.openapi.ApiResponseEnvelope
import dev.sumin.skeleton.tagging.ContentTags
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class TagResponse(val code: String, val label: String)

data class TagGroupResponse(val code: String, val label: String, val tags: List<TagResponse>)

/** 고를 수 있는 태그 목록. 태그를 다는 경로는 없다 - 누가 바꿀 수 있는지는 앱만 안다 */
@RestController
@RequestMapping("/api/v1/tags")
class TagController(private val tags: ContentTags) {
    @GetMapping("/{kind}")
    @ApiResponseEnvelope(type = ApiEnvelopeType.LIST, value = TagGroupResponse::class)
    fun list(@PathVariable kind: String): ListResponse<TagGroupResponse> {
        val groups = tags.groups(kind) ?: throw ApplicationException("Unknown tag kind", PlatformErrorCode.NOT_FOUND)
        return Response.ok(groups.map { group -> TagGroupResponse(group.code, group.label, group.tags.map { TagResponse(it.code, it.label) }) })
    }
}
