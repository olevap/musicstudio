package it.musicmatch.mobile;
import java.io.*;import java.util.*;
public class Smoke {
 static void check(boolean b){if(!b)throw new AssertionError();}
 static int count(byte[] b,String id){int c=0;byte[] k=id.getBytes();for(int i=0;i+4<=b.length;i++){boolean m=true;for(int j=0;j<4;j++)if(b[i+j]!=k[j]){m=false;break;}if(m)c++;}return c;}
 static boolean contains16(byte[] b,String s){byte[] k=s.getBytes(java.nio.charset.StandardCharsets.UTF_16LE);byte[] k2=s.getBytes(java.nio.charset.StandardCharsets.UTF_16BE);for(byte[] kk:new byte[][]{k,k2})for(int i=0;i+kk.length<=b.length;i++){boolean m=true;for(int j=0;j<kk.length;j++)if(b[i+j]!=kk[j]){m=false;break;}if(m)return true;}return false;}
 public static void main(String[] args)throws Exception{
 check(SmartText.similarity("Céline Dion","celinedion")==1);check(SmartText.similarity("LucioBattisti","Lucio Battisti")==1);check(SmartText.similarity("Bohemain","Bohemian")>.8);check(SmartText.similarity("", "x")==0);check(SmartText.similarity("a","b")==0);
 byte[] audio={1,2,3,4,5};ByteArrayOutputStream out=new ByteArrayOutputStream();Id3.update(new ByteArrayInputStream(audio),out,Collections.singletonMap("TIT2","Perché"),null,null);byte[] tagged=out.toByteArray();check(Arrays.equals(audio,Arrays.copyOfRange(tagged,tagged.length-audio.length,tagged.length)));out.reset();Id3.update(new ByteArrayInputStream(tagged),out,Collections.singletonMap("TIT2","Nuovo"),null,null);byte[] updated=out.toByteArray();check(Arrays.equals(audio,Arrays.copyOfRange(updated,updated.length-audio.length,updated.length)));Map<String,String> rg=new HashMap<>();rg.put("TXXX:REPLAYGAIN_TRACK_GAIN","-3.20 dB");rg.put("TXXX:REPLAYGAIN_ALBUM_GAIN","-2.10 dB");out.reset();Id3.update(new ByteArrayInputStream(updated),out,rg,null,null);byte[] r1=out.toByteArray();rg.put("TXXX:REPLAYGAIN_TRACK_GAIN","-4.00 dB");out.reset();Id3.update(new ByteArrayInputStream(r1),out,rg,null,null);byte[] r2=out.toByteArray();
 check(count(r2,"TXXX")==2);check(count(r2,"TIT2")==1);check(Arrays.equals(audio,Arrays.copyOfRange(r2,r2.length-audio.length,r2.length)));check(new String(r2,java.nio.charset.StandardCharsets.UTF_16BE).contains("4.00")||contains16(r2,"-4.00 dB"));check(!contains16(r2,"-3.20 dB"));
 System.out.println("12 verifiche superate");
 }
}
