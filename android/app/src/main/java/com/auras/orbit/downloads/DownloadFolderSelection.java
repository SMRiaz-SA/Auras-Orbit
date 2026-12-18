package com.auras.orbit.downloads;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.net.Uri;
import android.database.Cursor;
import android.os.CancellationSignal;
import android.provider.DocumentsContract;

import androidx.core.provider.DocumentsContractCompat;

/** Validates a SAF tree grant before persisting the download destination or releasing queued work. */
public final class DownloadFolderSelection {
    private static final String PREFERENCES = "orbit_downloads_shell_v1";
    private static final String FOLDER_KEY = "folder_uri";
    private static final String JOURNAL_TREE = "folder_pending_tree";
    private static final String JOURNAL_PREVIOUS = "folder_pending_previous";
    private static final String JOURNAL_FLAGS = "folder_pending_flags";
    private static final int PERMISSION_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION
            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    private DownloadFolderSelection() { }

    /** Serialize selection and recovery with reads used by new download admission. */
    public static synchronized boolean acceptSelection(Context context, Uri tree, int grantedFlags,
            PendingRequests pendingRequests) {
        if (context == null || !reconcilePending(context)) {
            reject(pendingRequests);
            return false;
        }
        return acceptSelection(tree, grantedFlags, new AndroidGrantAccess(context),
                new AndroidFolderPreference(context), pendingRequests);
    }

    /** Query provider capabilities off the main thread, without creating a probe file. */
    public static boolean probeWritableFolder(Context context, Uri tree, CancellationSignal cancellation) {
        if (context == null || tree == null || !DocumentsContractCompat.isTreeUri(tree)) return false;
        try {
            Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            String[] projection = {DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_FLAGS};
            try (Cursor cursor = context.getContentResolver().query(root, projection, null, null, null, cancellation)) {
                if (cursor == null || !cursor.moveToFirst() || cursor.isNull(0) || cursor.isNull(1)) return false;
                return supportsCreate(cursor.getString(0), cursor.getLong(1));
            }
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    static boolean supportsCreate(String mime, long flags) {
        return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)
                && (flags & DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0;
    }

    /** A pending rejected selection is never usable by the download admission path. */
    public static synchronized String selectedFolder(Context context) {
        if (context == null || !reconcilePending(context)) return null;
        try { return new AndroidFolderPreference(context).read(); }
        catch (RuntimeException unavailable) { return null; }
    }

    /** Replay only our exact unfinished selection; never revoke arbitrary persisted grants. */
    public static synchronized boolean reconcilePending(Context context) {
        if (context == null) return false;
        try {
            AndroidFolderPreference folder = new AndroidFolderPreference(context);
            if (!folder.preferences.contains(JOURNAL_TREE)) return true;
            String target = folder.preferences.getString(JOURNAL_TREE, null);
            if (target == null) return false;
            Uri tree = Uri.parse(target);
            if (!DocumentsContractCompat.isTreeUri(tree)) return false;
            String previous = folder.preferences.getString(JOURNAL_PREVIOUS, null);
            int before = folder.preferences.getInt(JOURNAL_FLAGS, -1);
            if (before < 0 || (before & ~PERMISSION_FLAGS) != 0) return false;
            folder.remember(target, previous, before);
            if (!folder.restore(previous)) return false;
            return releaseNewPermissions(new AndroidGrantAccess(context), tree, before, previous)
                    && folder.finishRollback();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Package-private dependency seam for AndroidTest; no production UI exposes these ports. */
    static boolean acceptSelection(Uri tree, int grantedFlags, GrantAccess grantAccess,
            FolderPreference folderPreference, PendingRequests pendingRequests) {
        boolean accepted = false;
        boolean journalStarted = false;
        boolean attemptedTake = false;
        boolean attemptedCommit = false;
        String previousFolder = null;
        int flagsBeforeTake = 0;
        if (pendingRequests == null) return false;
        try {
            if (tree != null && DocumentsContractCompat.isTreeUri(tree)
                    && grantAccess != null && folderPreference != null) {
                previousFolder = folderPreference.read();
                boolean alreadyWritable = grantAccess.hasPersistedWrite(tree);
                flagsBeforeTake = grantAccess.persistedFlags(tree) & PERMISSION_FLAGS;
                int persistableFlags = grantedFlags & PERMISSION_FLAGS;
                // Write-ahead record precedes both the permission and preference mutation.
                journalStarted = folderPreference.begin(tree.toString(), previousFolder, flagsBeforeTake);
                if (journalStarted) {
                    if (!alreadyWritable && persistableFlags != 0) {
                        attemptedTake = true;
                        try { grantAccess.takePersistable(tree, persistableFlags); }
                        catch (RuntimeException ignored) {
                            // A failed call may still have persisted a subset of the grant.
                        }
                    }
                    if (grantAccess.hasPersistedWrite(tree)) {
                        attemptedCommit = true;
                        accepted = folderPreference.commit(tree.toString());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // Do not dispatch if any prerequisite or the durable commit failed.
        } finally {
            if (!accepted && journalStarted) {
                boolean restored = !attemptedCommit || restoreFolder(folderPreference, previousFolder);
                boolean released = !attemptedTake || (restored
                        && releaseNewPermissions(grantAccess, tree, flagsBeforeTake, previousFolder));
                if (restored && released) {
                    try { folderPreference.finishRollback(); }
                    catch (RuntimeException ignored) { /* Leave recovery pending. */ }
                }
            }
        }

        if (accepted) {
            pendingRequests.accepted(tree);
            return true;
        }
        reject(pendingRequests);
        return false;
    }

    private static boolean restoreFolder(FolderPreference folderPreference, String previousFolder) {
        try { return folderPreference.restore(previousFolder); }
        catch (RuntimeException ignored) { return false; }
    }

    private static boolean releaseNewPermissions(GrantAccess grantAccess, Uri tree,
            int flagsBeforeTake, String previousFolder) {
        try {
            int newlyPersistedFlags = (grantAccess.persistedFlags(tree) & PERMISSION_FLAGS)
                    & ~flagsBeforeTake;
            if (newlyPersistedFlags == 0) return true;
            // Preserve the previously selected folder and grants needed by durable download rows.
            if (tree.toString().equals(previousFolder) || grantAccess.isRequiredByDownload(tree)) return true;
            grantAccess.releasePersistable(tree, newlyPersistedFlags);
            return (grantAccess.persistedFlags(tree) & newlyPersistedFlags) == 0;
        } catch (RuntimeException ignored) {
            return false; // Leave the exact journal intact for a subsequent safe retry.
        }
    }

    private static void reject(PendingRequests pendingRequests) {
        if (pendingRequests == null) return;
        try { pendingRequests.clear(); }
        finally { pendingRequests.rejected(); }
    }

    interface GrantAccess {
        void takePersistable(Uri tree, int flags);
        boolean hasPersistedWrite(Uri tree);
        int persistedFlags(Uri tree);
        void releasePersistable(Uri tree, int flags);
        default boolean isRequiredByDownload(Uri tree) { return false; }
    }

    interface FolderPreference {
        String read();
        boolean commit(String treeUri);
        boolean restore(String previousFolder);
        default boolean begin(String tree, String previous, int flags) { return true; }
        default boolean finishRollback() { return true; }
    }

    public interface PendingRequests {
        void clear();
        void accepted(Uri tree);
        void rejected();
    }

    private static final class AndroidGrantAccess implements GrantAccess {
        private final ContentResolver resolver;
        private final Context context;
        AndroidGrantAccess(Context context) {
            this.context = context.getApplicationContext();
            resolver = context.getContentResolver();
        }

        @Override public boolean isRequiredByDownload(Uri tree) {
            try (DownloadQueueStore store = new DownloadQueueStore(context)) {
                return store.referencesFolder(tree.toString());
            }
        }

        @Override public void takePersistable(Uri tree, int flags) {
            resolver.takePersistableUriPermission(tree, flags);
        }

        @Override public boolean hasPersistedWrite(Uri tree) {
            return (persistedFlags(tree) & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0;
        }

        @Override public int persistedFlags(Uri tree) {
            int flags = 0;
            for (UriPermission permission : resolver.getPersistedUriPermissions()) {
                if (!tree.equals(permission.getUri())) continue;
                if (permission.isReadPermission()) flags |= Intent.FLAG_GRANT_READ_URI_PERMISSION;
                if (permission.isWritePermission()) flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
            }
            return flags;
        }

        @Override public void releasePersistable(Uri tree, int flags) {
            resolver.releasePersistableUriPermission(tree, flags);
        }
    }

    private static final class AndroidFolderPreference implements FolderPreference {
        private final SharedPreferences preferences;
        private String pendingTree;
        private String pendingPrevious;
        private int pendingFlags;
        AndroidFolderPreference(Context context) {
            preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        }

        void remember(String tree, String previous, int flags) {
            pendingTree = tree;
            pendingPrevious = previous;
            pendingFlags = flags;
        }

        private SharedPreferences.Editor journal(SharedPreferences.Editor editor) {
            editor.putString(JOURNAL_TREE, pendingTree).putInt(JOURNAL_FLAGS, pendingFlags);
            if (pendingPrevious == null) editor.remove(JOURNAL_PREVIOUS);
            else editor.putString(JOURNAL_PREVIOUS, pendingPrevious);
            return editor;
        }

        private SharedPreferences.Editor clearJournal(SharedPreferences.Editor editor) {
            return editor.remove(JOURNAL_TREE).remove(JOURNAL_PREVIOUS).remove(JOURNAL_FLAGS);
        }

        @Override public boolean begin(String tree, String previous, int flags) {
            remember(tree, previous, flags);
            return journal(preferences.edit()).commit();
        }

        @Override public String read() { return preferences.getString(FOLDER_KEY, null); }
        @Override public boolean commit(String treeUri) {
            // The accepted folder and completion of its journal are one durable commit.
            return clearJournal(preferences.edit().putString(FOLDER_KEY, treeUri)).commit();
        }

        @Override public boolean restore(String previousFolder) {
            // A failed commit may have mutated the in-memory map. Recreate the journal first.
            SharedPreferences.Editor editor = journal(preferences.edit());
            if (previousFolder == null) editor.remove(FOLDER_KEY);
            else editor.putString(FOLDER_KEY, previousFolder);
            return editor.commit();
        }

        @Override public boolean finishRollback() {
            if (clearJournal(preferences.edit()).commit()) return true;
            // Keep recovery visible to subsequent readers even after a failed disk write.
            journal(preferences.edit()).apply();
            return false;
        }
    }
}
