package it.musicmatch.mobile;

public class Smoke {
    static void check(boolean b) {
        if (!b) throw new AssertionError("Verifica fallita");
    }

    public static void main(String[] args) {
        check(SmartText.similarity("Céline Dion", "celinedion") == 1.0);
        check(SmartText.similarity("LucioBattisti", "Lucio Battisti") == 1.0);
        System.out.println("Verifiche MusicStudio 2.6.3 superate");
    }
}
