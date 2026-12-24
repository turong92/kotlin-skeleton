package dev.sumin.skeleton.board.userblock

import dev.sumin.skeleton.board.BoardAutoConfiguration
import dev.sumin.skeleton.board.BoardBlocks
import dev.sumin.skeleton.userblock.BlockedAuthors
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean

/** `user-block` 이 켜져 있으면 차단 목록을 게시판에 잇는다 */
@AutoConfiguration(before = [BoardAutoConfiguration::class], afterName = ["dev.sumin.skeleton.userblock.UserBlockAutoConfiguration"])
@ConditionalOnClass(BlockedAuthors::class)
class BoardUserBlockAutoConfiguration {
    @Bean
    @ConditionalOnBean(BlockedAuthors::class)
    @ConditionalOnMissingBean
    fun boardBlocks(blocked: BlockedAuthors): BoardBlocks = BoardBlocks { blocked.all(it) }
}
