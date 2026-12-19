package com.blelay.protocol

import com.blelay.Fixtures
import org.junit.Assert.*
import org.junit.Test

class ScanProofTest {
    private val ad = ScanSample(Fixtures.mac(10), 1, "Test", byteArrayOf(2, 1, 6), -52, 17, 1, 0, 255, 127, 0)
    private val receipt = ScanProof.Receipt(5, ad, 4500000000, 4500800000)
    private val within = 4500500000L
    private val proof = ScanProof()

    @Test fun receiptCanBeatObserverOrArriveLater() {
        assertNull(proof.report(receipt))
        val first = proof.observed(ad, within)!!
        assertEquals(5, first.number)
        assertEquals(within, first.time)
        assertNull(proof.observed(ad, within))
        assertEquals(first, proof.report(receipt))
    }
    @Test fun sameMacAndBytesOutsideWindowNeverCount() {
        for (time in listOf(receipt.start-1, receipt.start, receipt.end, receipt.end+1)) {
            assertNull(proof.observed(ad, time))
        }
        assertNull(proof.report(receipt))
    }
    @Test fun rawValueRssiAndAddressMustAllMatch() {
        assertNull(proof.report(receipt))
        assertNull(proof.observed(ad.copy(mac=Fixtures.mac(11)),within))
        assertNull(proof.observed(ad.copy(rssi=-51),within))
        assertNull(proof.observed(ad.copy(raw=byteArrayOf(2, 1, 4)),within))
        assertEquals(5, proof.observed(ad.copy(raw=ad.raw.clone()),within)?.number)
    }
    @Test fun invalidTimesAreRejected() {
        assertNull(proof.observed(ad, within))
        assertNull(proof.report(receipt.copy(end = receipt.start + 250000001)))
        assertNull(proof.report(receipt.copy(start = 0)))
        assertNull(proof.report(receipt.copy(end = receipt.start - 1)))
        assertNull(proof.report(receipt.copy(number = 0)))
    }
    @Test fun clearsOutstandingObservationsAndLimitsPendingEvidence() {
        assertNull(proof.report(receipt))
        proof.clear()
        assertNull(proof.observed(ad, within))
        proof.clear()
        repeat(34) { n ->
            assertNull(proof.report(receipt.copy(number=n+1, start=receipt.start + n*1000000L, end=receipt.end + n*1000000L)))
        }
        assertNull(proof.observed(ad,within))
    }
}
