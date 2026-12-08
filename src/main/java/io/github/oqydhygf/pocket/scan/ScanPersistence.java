package io.github.oqydhygf.pocket.scan;

/** Client-thread revisions are acknowledged only by a successful commit of that snapshot. */
public final class ScanPersistence {
    public enum Status {
        SAVED,
        UNSAVED,
        SAVING,
        FAILED
    }

    private long revision;

    /** The latest revision with more than scan progress in it. */
    private long editRevision;

    private long submitted;
    private long committed;
    private ScanStore.SaveHandle handle;
    private String reportedFailure;
    private boolean requested;

    /** Something besides scan progress changed; it is saved at the next autosave. */
    public void changed() {
        revision++;
        editRevision = revision;
    }

    /**
     * A running scan found blocks or checked chunks. Progress alone waits for the slower progress
     * autosave, since every save rewrites the whole scan library and an interrupted scan resumes
     * its unchecked chunks.
     */
    public void progressed() {
        revision++;
    }

    public boolean dirty() {
        poll();
        return revision > committed;
    }

    public boolean needsSave() {
        return revision > submitted;
    }

    public Status status() {
        poll();
        if (handle != null && handle.status() == ScanStore.SaveStatus.FAILED) return Status.FAILED;
        if (revision <= committed) return Status.SAVED;
        if (needsSave() && !requested) return Status.UNSAVED;
        return Status.SAVING;
    }

    public String failure() {
        return status() == Status.FAILED ? handle.failure() : null;
    }

    public void requestSave() {
        requested = true;
    }

    public boolean wantsSave(boolean autosave, boolean progressAutosave) {
        if (!needsSave()) return false;
        if (requested) return true;
        return editRevision > submitted ? autosave : progressAutosave;
    }

    public void save(ScanStore store, String world, ScanSnapshot snapshot) {
        if (!needsSave()) return;
        handle = store.save(world, snapshot);
        submitted = revision;
        requested = false;
    }

    private void poll() {
        if (handle != null && handle.status() == ScanStore.SaveStatus.COMMITTED) {
            committed = submitted;
            reportedFailure = null;
        }
    }

    /** A warning is displayed once per failure, with subsequent retries handled by the store. */
    public String newFailure() {
        poll();
        if (handle == null || handle.failure() == null || handle.failure().equals(reportedFailure))
            return null;
        reportedFailure = handle.failure();
        return reportedFailure;
    }
}
