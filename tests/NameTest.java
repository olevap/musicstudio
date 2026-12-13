import it.musicmatch.mobile.NameFixer;
import java.io.FileInputStream;
public class NameTest {
  static int fails = 0;
  static void eq(String got, String exp) { boolean ok = got.equals(exp); System.out.println((ok ? "ok   " : "FAIL ") + exp + (ok ? "" : "  (ottenuto: " + got + ")")); if (!ok) fails++; }
  public static void main(String[] a) throws Exception {
    String d = "app/src/main/assets/nomi/";
    NameFixer f = NameFixer.load(new FileInputStream(d + "parole_it.txt"), new FileInputStream(d + "parole_en.txt"), new FileInputStream(d + "accenti.txt"));
    eq(f.fix("Laprimavolta", true, true, false), "La prima volta");
    eq(f.fix("Perche' l'hai fatto", true, true, false), "Perché l'hai fatto");
    eq(f.fix("E' la pioggia che va", true, true, false), "È la pioggia che va");
    eq(f.fix("un po' di piu", true, true, false), "un po' di più");
    eq(f.fix("Citta vuota", true, true, false), "Città vuota");
    eq(f.fix("Buonanotteallamore", true, true, false), "Buonanotte all'amore");
    eq(f.fix("iloveyou", true, true, false), "I love you");
    eq(f.fix("Takeonme", true, true, false), "Take on me");
    eq(f.fix("LucioBattisti", true, true, true), "Lucio Battisti");
    eq(f.fix("DeGregori", true, true, true), "De Gregori");
    for (String same : new String[]{"Baglioni", "Ligabue", "Albachiara", "McCartney", "iPhone", "AC/DC", "Vasco Rossi", "papa", "Dell'amore", "Yesterday", "Venditti"})
      eq(f.fix(same, true, true, false), same);
    String[][] clean = {
      {"Albachiara (Official Video)", "Albachiara"},
      {"Vasco Rossi - Albachiara [320 kbps]", "Vasco Rossi - Albachiara"},
      {"Bollicine (1983) [FLAC 24bit 96kHz]", "Bollicine (1983)"},
      {"Let It Be - Remastered 2009", "Let It Be"},
      {"Hotel California (2013 Remaster)", "Hotel California"},
      {"Thriller www.musica-free.com", "Thriller"},
      {"Nevermind MP3 320kbps", "Nevermind"},
      {"Abbey Road (Deluxe Edition)", "Abbey Road (Deluxe Edition)"},
      {"Live at Wembley CD1", "Live at Wembley CD1"},
      {"99 Luftballons", "99 Luftballons"},
      {"Video Killed the Radio Star", "Video Killed the Radio Star"},
      {"Sei un mito | Official Audio", "Sei un mito"},
      {"Gli anni [HD] (Testo)", "Gli anni"},
      {"Discografia completa", "Discografia completa"},
    };
    for (String[] c : clean) eq(NameFixer.cleanRefs(c[0]), c[1]);
    if (fails > 0) System.exit(1);
  }
}
