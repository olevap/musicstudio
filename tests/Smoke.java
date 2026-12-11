package it.musicmatch.mobile;
import java.io.*;import java.util.*;
public class Smoke {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] args)throws Exception{
 check(SmartText.similarity("Céline Dion","celinedion")==1);check(SmartText.similarity("LucioBattisti","Lucio Battisti")==1);check(SmartText.similarity("Bohemain","Bohemian")>.8);check(SmartText.similarity("", "x")==0);check(SmartText.similarity("a","b")==0);
 byte[] audio={1,2,3,4,5};ByteArrayOutputStream out=new ByteArrayOutputStream();Id3.update(new ByteArrayInputStream(audio),out,Collections.singletonMap("TIT2","Perché"),null,null);byte[] tagged=out.toByteArray();check(Arrays.equals(audio,Arrays.copyOfRange(tagged,tagged.length-audio.length,tagged.length)));out.reset();Id3.update(new ByteArrayInputStream(tagged),out,Collections.singletonMap("TIT2","Nuovo"),null,null);byte[] updated=out.toByteArray();check(Arrays.equals(audio,Arrays.copyOfRange(updated,updated.length-audio.length,updated.length)));System.out.println("7 verifiche superate");
 }
}
