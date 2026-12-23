package com.alkaidlab.sunshine.service

import org.junit.Assert.assertEquals
import org.junit.Test

class VirtualAudioUidPolicyTest {
    @Test fun onlyOwnedVirtualDisplayUidsAreRouted() {
        val tasks = listOf(VirtualAudioUidPolicy.Task(0,setOf(10300)),VirtualAudioUidPolicy.Task(29,setOf(10400,10401)),VirtualAudioUidPolicy.Task(30,setOf(10500)))
        assertEquals(setOf(10400,10401), VirtualAudioUidPolicy.select(tasks,29,emptySet()))
    }
    @Test fun sharedUidAndSystemAudioStayLocal() {
        val tasks = listOf(VirtualAudioUidPolicy.Task(0,setOf(10300,10400)),VirtualAudioUidPolicy.Task(29,setOf(10400,10401,1000,2000,10402)))
        assertEquals(setOf(10401),VirtualAudioUidPolicy.select(tasks,29,setOf(10402)))
    }
    @Test fun emptyOrPhysicalDisplayNeverMatchesEverything() {
        assertEquals(emptySet<Int>(),VirtualAudioUidPolicy.select(emptyList(),29,emptySet()))
        assertEquals(emptySet<Int>(),VirtualAudioUidPolicy.select(listOf(VirtualAudioUidPolicy.Task(0,setOf(10200))),0,emptySet()))
    }
}
