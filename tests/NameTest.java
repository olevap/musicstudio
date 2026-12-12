package it.musicmatch.mobile;
public class NameTest {
 static int n = 0;
 static void eq(String got, String want){ n++; if(!got.equals(want)) throw new AssertionError("got [" + got + "] want [" + want + "]"); }
 public static void main(String[] a){
  eq(NameCleaner.clean("01 - Vasco Rossi - Albachiara (Official Video) [HD].mp3", false), "Vasco Rossi - Albachiara.mp3");
  eq(NameCleaner.clean("Queen_-_Bohemian_Rhapsody_(Official_Video_Remastered)_320kbps.MP3", false), "Queen - Bohemian Rhapsody.mp3");
  eq(NameCleaner.clean("lucio battisti - emozioni (testo) www.sito.com", true), "Lucio Battisti - Emozioni");
  eq(NameCleaner.clean("AC/DC - Back In Black | Official Video.flac", true), "AC DC - Back in Black.flac");
  eq(NameCleaner.clean("03. mina - l'importante è finire.m4a", true), "Mina - L'Importante è Finire.m4a");
  eq(NameCleaner.clean("U2 – One (Live) [Lyrics]", true), "U2 - One (Live)");
  eq(NameCleaner.clean("Pink Floyd - Time (2011 Remaster)", false), "Pink Floyd - Time");
  eq(NameCleaner.clean("  ", false), "");
  eq(NameCleaner.clean("1999 - Prince", false), "1999 - Prince");
  eq(NameCleaner.clean("99 Luftballons", false), "99 Luftballons");
  eq(NameCleaner.clean("50 Cent - In Da Club", false), "50 Cent - In Da Club");
  eq(NameCleaner.clean("07 Albachiara", false), "Albachiara");
  String[] p = NameCleaner.split("Vasco Rossi - Albachiara.mp3"); eq(p[0], "Vasco Rossi"); eq(p[1], "Albachiara");
  p = NameCleaner.split("Albachiara"); eq(p[0], ""); eq(p[1], "Albachiara");
  System.out.println(n + " verifiche NameCleaner superate");
 }
}
