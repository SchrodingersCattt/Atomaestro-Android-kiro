package dev.mattervis.android

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewTransformSnapshotTest {
    private fun rotationOf(v: ViewTransform): FloatArray = FloatArray(9).also { v.copyRotation(it) }

    @Test
    fun rotationAndZoomRoundTrip() {
        val a = ViewTransform()
        a.rotateScreen(0.4f, -0.2f)
        a.scaleBy(2f)
        val snap = a.takeSnapshot()

        val b = ViewTransform()
        assertTrue(b.restoreSnapshot(snap))
        assertArrayEquals(rotationOf(a), rotationOf(b), 1e-4f)
        assertEquals(a.zoom, b.zoom, 1e-6f)
    }

    @Test
    fun snapshotIsACopy() {
        val a = ViewTransform()
        a.scaleBy(2f)
        val snap = a.takeSnapshot()
        val zoomAtCapture = snap.zoom
        a.rotateScreen(1f, 1f)
        a.fit()
        assertEquals(zoomAtCapture, snap.zoom, 0f)
        val mutated = snap.rotation()
        mutated[0] = 99f
        assertTrue(snap.rotation()[0] != 99f)
    }

    @Test
    fun resetStillGoesHomeAfterRestore() {
        val fresh = ViewTransform()
        val a = ViewTransform()
        a.rotateScreen(0.8f, 0.3f)
        a.scaleBy(3f)
        val b = ViewTransform()
        assertTrue(b.restoreSnapshot(a.takeSnapshot()))
        b.reset()
        assertArrayEquals(rotationOf(fresh), rotationOf(b), 1e-5f)
        assertEquals(1f, b.zoom, 0f)
    }

    @Test
    fun invalidSnapshotsAreRejectedAndStateIsKept() {
        val v = ViewTransform()
        v.rotateScreen(0.3f, 0.1f)
        v.scaleBy(2f)
        val rotBefore = rotationOf(v)
        val zoomBefore = v.zoom

        val nanMatrix = ViewTransform.Snapshot(FloatArray(9) { Float.NaN }, 1f)
        val zeroMatrix = ViewTransform.Snapshot(FloatArray(9), 1f)
        val nanZoom = ViewTransform.Snapshot(rotBefore, Float.NaN)
        val hugeZoom = ViewTransform.Snapshot(rotBefore, 1000f)
        val shortMatrix = ViewTransform.Snapshot(FloatArray(4) { 1f }, 1f)

        assertFalse(v.restoreSnapshot(nanMatrix))
        assertFalse(v.restoreSnapshot(zeroMatrix))
        assertFalse(v.restoreSnapshot(ViewTransform.Snapshot(FloatArray(9) { 0.6f }, 1f)))
        assertFalse(v.restoreSnapshot(nanZoom))
        assertFalse(v.restoreSnapshot(hugeZoom))
        assertFalse(v.restoreSnapshot(shortMatrix))

        assertArrayEquals(rotBefore, rotationOf(v), 0f)
        assertEquals(zoomBefore, v.zoom, 0f)
    }
}
