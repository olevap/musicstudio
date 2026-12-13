package it.musicmatch.mobile;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Riordina le cartelle degli album: prima l'artista, poi l'album.
 * - brani della libreria (MediaStore): si cambia la cartella di ogni file → Musica/Artista/Album (Anno)/
 * - cartelle scelte col gestore file: la cartella dell'album si rinomina e si sposta sotto la cartella dell'artista
 */
public final class FolderOrganizer {

    private static final Set<String> AUDIO_ROOTS = new HashSet<>(Arrays.asList(
            "Music", "Download", "Podcasts", "Audiobooks", "Recordings", "Alarms", "Notifications", "Ringtones"));

    /** Nome sicuro per una cartella (niente caratteri vietati, niente punti finali). */
    public static String safeDir(String s) {
        String d = AggressiveRenamer.safeFileName(s == null ? "" : s).replaceAll("[.\\s]+$", "").trim();
        return d.isEmpty() ? "Senza titolo" : d;
    }

    public static String albumDir(String album, String year) {
        String a = safeDir(album);
        if (year != null && year.matches("(19|20)\\d{2}") && !a.contains(year)) a += " (" + year + ")";
        return a;
    }

    /** Percorso relativo di destinazione: "Artista/Album (Anno)" oppure "Artista - Album (Anno)". */
    public static String target(String artist, String album, String year, boolean tree) {
        String ar = safeDir(artist.isEmpty() ? "Artisti vari" : artist);
        return tree ? ar + "/" + albumDir(album, year) : safeDir(ar + " - " + albumDir(album, year));
    }

    // ------------------------------------------------------------------ libreria (MediaStore)

    /** Cartella principale del brano (Music, Download…): lì dentro si crea Artista/Album. */
    public static String mediaRoot(Context c, Uri uri) {
        String rel = mediaRelPath(c, uri);
        if (rel != null) {
            String first = rel.split("/")[0];
            if (AUDIO_ROOTS.contains(first)) return first + "/";
        }
        return Environment.DIRECTORY_MUSIC + "/";
    }

    /** Cartella del brano relativa alla memoria ("Music/Rock/Album/"), o null. */
    @SuppressWarnings("deprecation")
    public static String mediaRelPath(Context c, Uri uri) {
        String col = Build.VERSION.SDK_INT >= 29 ? MediaStore.MediaColumns.RELATIVE_PATH : MediaStore.MediaColumns.DATA;
        try (Cursor cur = c.getContentResolver().query(uri, new String[]{col}, null, null, null)) {
            if (cur == null || !cur.moveToFirst() || cur.isNull(0)) return null;
            String v = cur.getString(0);
            if (Build.VERSION.SDK_INT >= 29) return v.endsWith("/") ? v : v + "/";
            String root = Environment.getExternalStorageDirectory().getAbsolutePath() + "/";
            if (!v.startsWith(root)) return null;
            String rel = v.substring(root.length());
            int slash = rel.lastIndexOf('/');
            return slash < 0 ? "" : rel.substring(0, slash + 1);
        } catch (Exception e) {
            return null;
        }
    }

    /** Sposta un brano della libreria nella cartella relativa indicata. true se è già lì o se lo spostamento riesce. */
    @SuppressWarnings("deprecation")
    public static boolean moveMedia(Context c, Uri uri, String relDir) {
        if (!relDir.endsWith("/")) relDir += "/";
        String cur = mediaRelPath(c, uri);
        if (relDir.equalsIgnoreCase(cur == null ? "" : cur)) return true;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, relDir);
                return c.getContentResolver().update(uri, v, null, null) > 0;
            }
            String path;
            try (Cursor q = c.getContentResolver().query(uri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
                if (q == null || !q.moveToFirst()) return false;
                path = q.getString(0);
            }
            File f = new File(path), dir = new File(Environment.getExternalStorageDirectory(), relDir);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File nf = new File(dir, f.getName());
            if (nf.exists() || !f.renameTo(nf)) return false;
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DATA, nf.getAbsolutePath());
            try { c.getContentResolver().update(uri, v, null, null); } catch (Exception ignored) {}
            android.media.MediaScannerConnection.scanFile(c, new String[]{f.getAbsolutePath(), nf.getAbsolutePath()}, null, null);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ cartelle scelte (gestore file)

    /** Esito per una cartella album del gestore file. */
    public static final class TreeResult {
        public final boolean ok;
        public final String folderId, message;
        TreeResult(boolean ok, String folderId, String message) { this.ok = ok; this.folderId = folderId; this.message = message; }
    }

    /**
     * Rinomina e sposta la cartella di un album. anyItem = un brano dell'album (per ricavare la cartella concessa).
     * Con tree = true: <cartella scelta>/Artista/Album (Anno); se lo spostamento non è supportato
     * la cartella si rinomina sul posto in "Artista - Album (Anno)".
     */
    public static TreeResult organizeTree(Context c, Uri anyItem, String albumDocId, String artist, String album, String year, boolean tree) {
        try {
            String treeDoc = DocumentsContract.getTreeDocumentId(anyItem);
            Uri treeUri = DocumentsContract.buildTreeDocumentUri(anyItem.getAuthority(), treeDoc);
            Uri folder = DocumentsContract.buildDocumentUriUsingTree(treeUri, albumDocId);
            String flat = safeDir((artist.isEmpty() ? "Artisti vari" : safeDir(artist)) + " - " + albumDir(album, year));
            boolean isRoot = albumDocId.equals(treeDoc);
            String parentId = parentOf(albumDocId);
            if (!tree || isRoot || parentId == null || Build.VERSION.SDK_INT < 24) {
                if (isRoot) return new TreeResult(false, albumDocId, "cartella principale scelta: non rinominata");
                Uri u = renameUnique(c, folder, flat);
                return u == null ? new TreeResult(false, albumDocId, "rinomina non riuscita")
                        : new TreeResult(true, DocumentsContract.getDocumentId(u), flat);
            }
            String artistName = safeDir(artist.isEmpty() ? "Artisti vari" : artist);
            String albumName = albumDir(album, year);
            Uri root = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDoc);
            String artistId = childDir(c, treeUri, treeDoc, artistName);
            if (artistId == null) {
                Uri created = DocumentsContract.createDocument(c.getContentResolver(), root, DocumentsContract.Document.MIME_TYPE_DIR, artistName);
                if (created == null) throw new Exception("cartella artista non creata");
                artistId = DocumentsContract.getDocumentId(created);
            }
            Uri renamed = albumName.equals(nameOf(albumDocId)) ? folder : renameUnique(c, folder, albumName);
            if (renamed == null) throw new Exception("rinomina non riuscita");
            String renamedId = DocumentsContract.getDocumentId(renamed);
            if (artistId.equals(parentId)) return new TreeResult(true, renamedId, artistName + "/" + albumName);
            Uri moved = DocumentsContract.moveDocument(c.getContentResolver(), renamed,
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId),
                    DocumentsContract.buildDocumentUriUsingTree(treeUri, artistId));
            if (moved == null) {
                Uri back = renameUnique(c, renamed, flat);
                return new TreeResult(back != null, back == null ? renamedId : DocumentsContract.getDocumentId(back), back == null ? "spostamento non riuscito" : flat);
            }
            deleteIfEmpty(c, treeUri, parentId, treeDoc);
            return new TreeResult(true, DocumentsContract.getDocumentId(moved), artistName + "/" + albumName);
        } catch (Exception e) {
            return new TreeResult(false, albumDocId, e.getMessage() == null ? "errore" : e.getMessage());
        }
    }

    /** Nuovo indirizzo di un file dopo lo spostamento della sua cartella (fornitori con id a percorso, come la memoria interna). */
    public static Uri childUri(Uri anyItem, String folderId, String fileName) {
        try {
            if (folderId == null || folderId.indexOf(':') < 0) return null;
            String treeDoc = DocumentsContract.getTreeDocumentId(anyItem);
            Uri treeUri = DocumentsContract.buildTreeDocumentUri(anyItem.getAuthority(), treeDoc);
            return DocumentsContract.buildDocumentUriUsingTree(treeUri, folderId + "/" + fileName);
        } catch (Exception e) {
            return null;
        }
    }

    /** "primary:Music/Rock/Album" → "primary:Music/Rock"; null se l'id non è un percorso. */
    static String parentOf(String docId) {
        int colon = docId.indexOf(':'), slash = docId.lastIndexOf('/');
        if (colon < 0) return null;
        if (slash > colon) return docId.substring(0, slash);
        return docId.length() > colon + 1 ? docId.substring(0, colon + 1) : null;
    }

    static String nameOf(String docId) {
        int slash = docId.lastIndexOf('/'), colon = docId.indexOf(':');
        return docId.substring(Math.max(slash, colon) + 1);
    }

    private static String childDir(Context c, Uri treeUri, String parentId, String name) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        try (Cursor cur = c.getContentResolver().query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            while (cur != null && cur.moveToNext()) {
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(cur.getString(2)) && name.equalsIgnoreCase(cur.getString(1))) return cur.getString(0);
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** Rinomina; se il nome è già usato prova "Nome (2)", "Nome (3)"… */
    private static Uri renameUnique(Context c, Uri doc, String name) {
        for (int i = 1; i <= 5; i++) {
            String n = i == 1 ? name : name + " (" + i + ")";
            try {
                Uri u = DocumentsContract.renameDocument(c.getContentResolver(), doc, n);
                if (u != null) return u;
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    /** Toglie la vecchia cartella (es. il vecchio artista) solo se è rimasta vuota. */
    private static void deleteIfEmpty(Context c, Uri treeUri, String dirId, String rootId) {
        if (dirId == null || dirId.equals(rootId)) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirId);
        try (Cursor cur = c.getContentResolver().query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            if (cur == null || cur.getCount() > 0) return;
        } catch (Exception e) {
            return;
        }
        try {
            DocumentsContract.deleteDocument(c.getContentResolver(), DocumentsContract.buildDocumentUriUsingTree(treeUri, dirId));
        } catch (Exception ignored) {
        }
    }

    /** Artista prevalente fra i brani (≥ 60%), altrimenti "Artisti vari". */
    public static String mainArtist(List<String> artists) {
        java.util.Map<String, Integer> n = new java.util.HashMap<>();
        java.util.Map<String, String> form = new java.util.HashMap<>();
        for (String a : artists) {
            if (a == null || a.trim().isEmpty()) continue;
            String k = SmartText.key(a);
            n.merge(k, 1, Integer::sum);
            form.putIfAbsent(k, a.trim());
        }
        String best = null;
        int max = 0;
        for (java.util.Map.Entry<String, Integer> e : n.entrySet()) if (e.getValue() > max) { max = e.getValue(); best = e.getKey(); }
        if (best == null) return "";
        return max * 10 >= artists.size() * 6 ? form.get(best) : "Artisti vari";
    }

    static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
