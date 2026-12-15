/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HxAgentsTest {
    private val trainer = "@trainer:op3060.tail0a84e3.ts.net"
    private val self = "@testui:op3060.tail0a84e3.ts.net"

    @Test
    fun `two member room exposes the other member`() {
        assertThat(HxAgents.otherMemberUserId(listOf(self, trainer), self)).isEqualTo(trainer)
        assertThat(HxAgents.otherMemberUserId(listOf(self), self)).isNull()
        assertThat(HxAgents.otherMemberUserId(listOf(self, trainer, "@other:example.org"), self)).isNull()
    }

    @Test
    fun `hardcoded agent list remains a fallback`() {
        val cto = "@cto:op3060.tail0a84e3.ts.net"
        assertThat(HxAgents.detectAgentUserId(listOf(self, cto), self)).isEqualTo(cto)
        assertThat(HxAgents.detectAgentUserId(listOf(self, trainer), self)).isNull()
    }

    @Test
    fun `profile field marker is recognised by presence`() {
        assertThat(HxAgents.hasAgentProfileField("""{"io.harris.agent":{"v":1,"profile":"trainer"}}""")).isTrue()
        assertThat(HxAgents.hasAgentProfileField("""{"io.harris.agent": null}""")).isFalse()
        assertThat(HxAgents.hasAgentProfileField(null)).isFalse()
        assertThat(HxAgents.hasAgentProfileField("")).isFalse()
    }

    @Test
    fun `negative cache is fresh only within its ttl`() {
        val now = 10_000_000_000L
        val ttl = HxAgents.NEGATIVE_CACHE_TTL_MS
        assertThat(HxAgents.isCacheFresh(agentUserId = null, checkedAt = now - 1, now = now)).isTrue()
        assertThat(HxAgents.isCacheFresh(agentUserId = null, checkedAt = now - ttl + 1, now = now)).isTrue()
        assertThat(HxAgents.isCacheFresh(agentUserId = null, checkedAt = now - ttl, now = now)).isFalse()
        assertThat(HxAgents.isCacheFresh(agentUserId = null, checkedAt = null, now = now)).isFalse()
        assertThat(HxAgents.isCacheFresh(agentUserId = trainer, checkedAt = 1L, now = now)).isTrue()
    }
}
