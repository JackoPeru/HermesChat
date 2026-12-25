package com.hermes.chat.link

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkApprovalMergeTest {
    @Test
    fun `stale local approvals are dropped when the gateway no longer lists them`() {
        val existing = listOf(LinkApproval("ap-old", "terminal", "h", 10.0, 1000L))
        val pending = listOf(LinkRepository.LinkApprovalDto("ap-new", "files_write", "h2", 99.0))
        val merged = mergePendingApprovals(existing, pending, nowMs = 5000L)
        assertEquals(listOf("ap-new"), merged.map { it.id })
        assertEquals(5000L, merged.single().receivedAtMs)
        assertEquals("files_write", merged.single().op)
    }

    @Test
    fun `known approvals keep their received timestamp and order`() {
        val existing = listOf(
            LinkApproval("ap-b", "terminal", "hb", 20.0, 2000L),
            LinkApproval("ap-a", "input", "ha", 30.0, 1000L),
        )
        val pending = listOf(
            LinkRepository.LinkApprovalDto("ap-b", "terminal", "hb", 20.0),
            LinkRepository.LinkApprovalDto("ap-a", "input", "ha", 30.0),
        )
        val merged = mergePendingApprovals(existing, pending, nowMs = 9000L)
        assertEquals(listOf("ap-a", "ap-b"), merged.map { it.id })
        assertEquals(listOf(1000L, 2000L), merged.map { it.receivedAtMs })
    }

    @Test
    fun `empty pending clears the list`() {
        val existing = listOf(LinkApproval("ap-old", "terminal", "h", 10.0, 1000L))
        assertEquals(emptyList<LinkApproval>(), mergePendingApprovals(existing, emptyList(), 5000L))
    }
}
