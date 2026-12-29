package org.aerovision.ledtest

import org.aerovision.hub.SmiWaveform

import org.junit.Assert.*
import org.junit.Test

class LedLogicTest {
    @Test fun oneFrameDelayedKernelReceivesBlackoutBeforeCloseAndErrorsPropagate() {
        var buffered=SmiWaveform.encode(IntArray(5){0xff0000})
        var displayed=buffered
        val black=SmiWaveform.encode(IntArray(5))
        deliverSmiFrame(black){next -> displayed=buffered;buffered=next.copyOf()}
        assertArrayEquals(black,displayed)
        val colors=SmiWaveform.encode(intArrayOf(0xff0000,0x00ff00,0x0000ff,0xffffff,0xff8000))
        deliverSmiFrame(colors){next -> displayed=buffered;buffered=next.copyOf()}
        assertArrayEquals(colors,displayed)
        assertThrows(java.io.IOException::class.java){deliverSmiFrame(black){throw java.io.IOException("synthetic DMA failure")}}
    }
    @Test fun fiveIndependentRolesBlinkOnlySearchingAndSessionOffRecordingPauseSavedLatch() {
        val inputs = LedInputs(mapOf(Role.GLASSES to Link.CONNECTED, Role.ATLAS to Link.SEARCHING,
            Role.HR to Link.DISCONNECTED, Role.WIFI to Link.CONNECTED))
        assertArrayEquals(intArrayOf(0x00ff00,0xff8000,0xff0000,0x00ff00,0), inputs.rgb(0,255))
        assertArrayEquals(intArrayOf(0x00ff00,0,0xff0000,0x00ff00,0), inputs.rgb(500,255))
        assertEquals(0x00ff00,inputs.copy(session=Session.RECORDING).rgb(0,255)[4])
        assertEquals(0xff8000,inputs.copy(session=Session.PAUSED).rgb(0,255)[4])
        val saved=inputs.copy(session=Session.SAVED)
        assertEquals(0xff0000,saved.rgb(0,255)[4]);assertEquals(0xff0000,saved.rgb(999999,255)[4])
    }
    @Test fun brightnessOrderAndBlinkTimingAreIndependent() {
        assertEquals(0x804000,scale(0xff8000,128)); assertEquals(0,scale(0xffffff,0))
        val inputs=LedInputs(mapOf(Role.WIFI to Link.SEARCHING),Session.PAUSED)
        assertEquals(0,inputs.rgb(200,255,200)[3]);assertEquals(0xff8000,inputs.rgb(400,255,200)[3])
        assertArrayEquals(inputs.rgb(0).reversedArray(),inputs.rgb(0,order=Role.entries.reversed()))
        assertThrows(IllegalArgumentException::class.java){inputs.rgb(0,order=List(5){Role.WIFI})}
    }
    @Test fun connectedWifiStaysOrangeUntilUploadBufferIsKnownEmpty() {
        val connected=LedInputs(Role.entries.filter{it!=Role.SESSION}.associateWith{Link.CONNECTED})
        assertEquals(0x00ff00,connected.rgb(0,255)[3])
        for(pending in listOf(2L,null)) {
            val frame=connected.copy(pendingUploads=pending).rgb(0,255)
            assertEquals(0xff8000,frame[3])
            assertEquals(listOf(0x00ff00,0x00ff00,0x00ff00),frame.take(3))
        }
        assertEquals(0xff0000,connected.copy(links=mapOf(Role.WIFI to Link.DISCONNECTED),pendingUploads=2).rgb(0,255)[3])
    }
    @Test fun waveformHasCorrectWireOrderBitDurationsResetAndOnlyGpio18DataMask() {
        val frame = SmiWaveform.encode(intArrayOf(0xff0000,0,0,0,0))
        val reset=2500
        assertEquals(5960,frame.size);assertTrue(frame.take(reset).all{it==0.toShort()})
        assertTrue(frame.takeLast(reset).all{it==0.toShort()})
        assertTrue(frame.all{it==0.toShort()||it==1024.toShort()})
        assertEquals(2,frame.sliceArray(reset until reset+8).count{it!=0.toShort()}) // GRB: first green bit is zero.
        assertEquals(5,frame.sliceArray(reset+64 until reset+72).count{it!=0.toShort()}) // Red's first bit.
        assertTrue(frame.size*2>128);assertEquals(0,frame.size*2%4) // Kernel DMA threshold and alignment.
        assertThrows(IllegalArgumentException::class.java){SmiWaveform.encode(IntArray(4))}
    }
}
