package com.zyro.downloader;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Custom download folder through the Storage Access Framework.
 * The user picks a folder once (system picker, persisted permission);
 * finished files are copied into <chosen>/Videos, /Audio, etc.
 * Scoped storage is respected; no broad storage permission is requested.
 */
public final class SafStorage {
    private SafStorage() {}

    /** Copies src into the custom folder subfolder for kind. Returns document Uri or null. */
    public static Uri copyToCustomFolder(Context ctx, File src, String name, String mime, String kind) {
        String treeUriStr = new Prefs(ctx).customFolderUri();
        if (treeUriStr == null || treeUriStr.isEmpty()) return null;
        try {
            Uri treeUri = Uri.parse(treeUriStr);
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parentChildren = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId);

            // Find or create the kind subfolder (Videos/Audio/...).
            String sub = LinkLogic.subfolderForKind(kind);
            String subDocId = findChild(ctx, parentChildren, sub, true);
            if (subDocId == null) {
                Uri created = DocumentsContract.createDocument(ctx.getContentResolver(),
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId),
                    DocumentsContract.Document.MIME_TYPE_DIR, sub);
                if (created == null) return null;
                subDocId = DocumentsContract.getDocumentId(created);
            }
            Uri subChildren = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, subDocId);
            Set<String> taken = new HashSet<>();
            try (Cursor c = ctx.getContentResolver().query(subChildren,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null) {
                    while (c.moveToNext()) {
                        String n = c.getString(0);
                        if (n != null) taken.add(n.toLowerCase(Locale.US));
                    }
                }
            } catch (Exception ignored) { }
            String finalName = LinkLogic.uniqueName(name, taken);

            Uri doc = DocumentsContract.createDocument(ctx.getContentResolver(),
                DocumentsContract.buildDocumentUriUsingTree(treeUri, subDocId),
                mime == null || mime.isEmpty() ? "application/octet-stream" : mime, finalName);
            if (doc == null) return null;
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = ctx.getContentResolver().openOutputStream(doc)) {
                if (out == null) return null;
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            }
            return doc;
        } catch (Exception e) {
            return null;
        }
    }

    private static String findChild(Context ctx, Uri childrenUri, String name, boolean dir) {
        try (Cursor c = ctx.getContentResolver().query(childrenUri,
                new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c != null) {
                while (c.moveToNext()) {
                    String n = c.getString(1);
                    String m = c.getString(2);
                    boolean isDir = DocumentsContract.Document.MIME_TYPE_DIR.equals(m);
                    if (name.equalsIgnoreCase(n == null ? "" : n) && isDir == dir) {
                        return c.getString(0);
                    }
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    /** True when this Uri is a SAF document (custom folder), not a MediaStore item. */
    public static boolean isSafDocument(Uri uri) {
        return uri != null && uri.toString().contains("/document/")
            && !"media".equals(uri.getAuthority());
    }

    public static boolean rename(Context ctx, Uri uri, String newName) {
        try {
            Uri renamed = DocumentsContract.renameDocument(ctx.getContentResolver(), uri, newName);
            return renamed != null;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean delete(Context ctx, Uri uri) {
        try {
            return DocumentsContract.deleteDocument(ctx.getContentResolver(), uri);
        } catch (Exception e) {
            return false;
        }
    }
}
