package app.kite.probe.domain.repository

import app.kite.probe.domain.model.CameraAlignment

/** Keeps the manual camera alignment on the device (D168). */
interface AlignmentStore {
    /** What was last saved; the starting dots, off, when nothing was. */
    fun load(): CameraAlignment

    fun save(alignment: CameraAlignment)

    /**
     * The dots of an edit not yet saved, kept so that a car unit losing its power does not lose
     * them (D175); null when there are none.
     */
    fun draft(): CameraAlignment?

    fun keepDraft(alignment: CameraAlignment?)
}
